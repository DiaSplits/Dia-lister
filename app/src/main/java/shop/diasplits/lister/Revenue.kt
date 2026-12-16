package shop.diasplits.lister

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One sale's money, as the platform reports it. Amounts in cents; -1 = not shown. */
data class MoneySale(
    val title: String,
    val date: String,      // yyyy-MM-dd if known
    val priceCents: Long,
    val feeCents: Long,
    val netCents: Long,
    val status: String,    // pending / available / paid_out / cancelled
    val availableOn: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("title", title).put("date", date).put("price", priceCents).put("fee", feeCents)
        .put("net", netCents).put("status", status).put("availableOn", availableOn)
    companion object {
        fun fromJson(o: JSONObject) = MoneySale(o.optString("title"), o.optString("date"), o.optLong("price", -1), o.optLong("fee", -1),
            o.optLong("net", -1), o.optString("status"), o.optString("availableOn"))
    }
}

/** What a platform says you have coming / waiting / paid. */
data class PlatformMoney(
    val source: String,     // "Mercari", "Depop", "Vinted", "Website", "Card reader"
    val pendingCents: Long, // on its way (buyer hasn't received / rated yet, or Stripe pending)
    val availableCents: Long, // in your balance, ready to withdraw
    val sales: List<MoneySale>,
    val updatedAt: Long,
    val note: String = "",  // problem reading it, if any
) {
    fun toJson(): JSONObject = JSONObject().put("source", source).put("pending", pendingCents).put("available", availableCents)
        .put("sales", JSONArray().apply { sales.forEach { put(it.toJson()) } }).put("updatedAt", updatedAt).put("note", note)
    companion object {
        fun fromJson(o: JSONObject) = PlatformMoney(
            o.optString("source"), o.optLong("pending", -1), o.optLong("available", -1),
            o.optJSONArray("sales")?.let { a -> (0 until a.length()).map { MoneySale.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
            o.optLong("updatedAt"), o.optString("note"),
        )
    }
}

/**
 * Your online money, read from your real accounts:
 * Stripe (website + card reader) through its API, and Mercari / Depop / Vinted by reading your
 * balance and sales pages with your logins (the AI pulls the numbers off the page).
 */
object Revenue {
    private val _data = MutableStateFlow<List<PlatformMoney>>(emptyList())
    val data: StateFlow<List<PlatformMoney>> = _data
    private var file: File? = null

    fun load(ctx: Context): List<PlatformMoney> {
        if (file == null) {
            file = File(ctx.filesDir, "revenue.json")
            _data.value = runCatching {
                val a = JSONArray(file!!.readText()); (0 until a.length()).map { PlatformMoney.fromJson(a.getJSONObject(it)) }
            }.getOrDefault(emptyList())
        }
        return _data.value
    }

    private fun put(ctx: Context, m: PlatformMoney) {
        load(ctx)
        val list = _data.value.filter { it.source != m.source } + m
        _data.value = list.sortedBy { ORDER.indexOf(it.source).let { i -> if (i < 0) 99 else i } }
        runCatching { file!!.writeText(JSONArray().apply { _data.value.forEach { put(it.toJson()) } }.toString()) }
    }

    private val ORDER = listOf("Mercari", "Depop", "Vinted", "Stripe (website + card reader)")

    // ---------------- Stripe: exact numbers ----------------

    private fun day(sec: Long) = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(sec * 1000))

    /** Website and card-reader payments from Stripe: exact fee, net and the date each becomes available. */
    private fun stripe(ctx: Context) {
        val s = Store.get(ctx)
        if (!StripeSync.configured(s)) return
        try {
            val since = System.currentTimeMillis() / 1000 - 60L * 86_400
            val r = StripeSync.call(s, "GET", "/balance_transactions", query = mapOf(
                "limit" to "100", "created[gte]" to "$since", "type" to "charge", "expand[]" to "data.source",
            ))
            val web = mutableListOf<MoneySale>(); val pos = mutableListOf<MoneySale>()
            val arr = r.optJSONArray("data") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                val src = t.optJSONObject("source")
                val present = src?.optJSONObject("payment_method_details")?.optString("type")?.endsWith("_present") == true
                val title = (src?.optString("description")?.takeIf { it.isNotBlank() && it != "null" } ?: t.optString("description")).ifBlank { "Payment" }
                val sale = MoneySale(
                    title = title.take(80), date = day(t.optLong("created")), priceCents = t.optLong("amount"),
                    feeCents = t.optLong("fee"), netCents = t.optLong("net"),
                    status = if (t.optString("status") == "available") "available" else "pending",
                    availableOn = day(t.optLong("available_on")),
                )
                // "available" here means Stripe released it; it's then paid to your bank automatically.
                val s2 = sale.copy(title = (if (present) "💳 " else "🌐 ") + sale.title, status = if (sale.status == "available") "released" else "pending")
                if (present) pos += s2 else web += s2
            }
            // Totals come from your actual Stripe balance (what the Stripe app shows), not from adding up sales:
            // pending = incoming / future payouts, available = what's sitting in Stripe right now.
            val bal = StripeSync.call(s, "GET", "/balance")
            fun sum(k: String) = bal.optJSONArray(k)?.let { a -> (0 until a.length()).sumOf { a.getJSONObject(it).let { o -> if (o.optString("currency") == "usd") o.optLong("amount") else 0L } } } ?: 0L
            val now = System.currentTimeMillis()
            _data.value = _data.value.filter { it.source != "Website" && it.source != "Card reader" }
            put(ctx, PlatformMoney("Stripe (website + card reader)", sum("pending"), sum("available"), (pos + web).sortedByDescending { it.date }, now,
                if (web.isEmpty()) "" else ""))
        } catch (e: Exception) {
            val msg = if ((e.message ?: "").contains("permission", true) || (e.message ?: "").contains("403"))
                "Your Stripe key needs \"Balance\" read permission." else (e.message ?: "Couldn't read Stripe")
            put(ctx, PlatformMoney("Stripe (website + card reader)", -1, -1, emptyList(), System.currentTimeMillis(), msg))
            ActivityLog.add("error", "Stripe payouts: $msg")
        }
    }

    // ---------------- Marketplaces: read your own pages ----------------

    /** Waits for the page to finish filling in, then returns its visible text. */
    private const val TEXT_JS = """
        async function(){
          var wait = function(ms){ return new Promise(function(r){ setTimeout(r, ms); }); };
          var last = -1, same = 0;
          for (var i = 0; i < 20; i++) {
            var n = (document.body && document.body.innerText || '').length;
            if (n > 300 && n === last) { same++; if (same >= 2) break; } else same = 0;
            last = n; await wait(600);
          }
          var links = [].slice.call(document.querySelectorAll('a[href]')).map(function(a){ return {h: a.href, t: (a.innerText || a.getAttribute('aria-label') || '').trim().slice(0, 100)}; })
            .filter(function(x){ return x.t.length > 3; }).slice(0, 400);
          return JSON.stringify({url: location.href, text: (document.body.innerText || '').slice(0, 14000), links: links});
        }
    """

    private val PAGES = mapOf(
        // Sold-but-not-paid list, then the balance dashboard (the pages you use).
        Platform.MERCARI to listOf("https://www.mercari.com/mypage/listings/in_progress/?page=1", "https://www.mercari.com/us/selling/dashboard/"),
        // Selling hub, then the Payments / Depop Balance pages (the wallet is the only "ready" money).
        Platform.DEPOP to listOf("https://www.depop.com/sellinghub/", "https://www.depop.com/sellinghub/payments/", "https://www.depop.com/settings/balance/"),
    )

    /** Vinted's website doesn't work well on phones, so ask Vinted's own system (with your login) instead. */
    private const val VINTED_MONEY_JS = """
        async function(){
          var get = async function(u){ try { var r = await fetch(u, {credentials: 'include', headers: {'Accept': 'application/json'}}); if (!r.ok) return null; return await r.text(); } catch(e){ return null; } };
          var me = await get('/api/v2/users/current'); var uid = null;
          try { uid = JSON.parse(me).user.id; } catch(e) {}
          if (!uid) return JSON.stringify({url: location.href, text: '', err: 'not logged in'});
          var urls = ['/api/v2/wallet/balance', '/api/v2/users/' + uid + '/balance', '/api/v2/wallet/invoices/current',
                      '/api/v2/my_orders?type=sold&status=all&per_page=40', '/api/v2/my_orders?type=sold&per_page=40'];
          var out = '';
          for (var i = 0; i < urls.length; i++) { var t = await get(urls[i]); if (t && t.length > 20) out += '\n\nAPI ' + urls[i] + '\n' + t.slice(0, 7000); }
          return JSON.stringify({url: location.href, text: out});
        }
    """

    /**
     * Depop, exactly: each sale on your Sold items page that isn't paid out yet ("Ship with USPS", "Shipped",
     * just delivered), with what Depop's sale email says you'll receive. Ready = your Depop Balance only.
     */
    private suspend fun depopExact(ctx: Context): PlatformMoney? {
        val earnings = withContext(Dispatchers.IO) { InvoiceMail.depopEarnings(ctx, 45) } ?: return null
        val page = Marketplaces.depopSoldPage(ctx)
        if (page == null) ActivityLog.add("check", "Depop money: couldn't open your Sold items page")
        val text = page?.text.orEmpty()
        val used = mutableSetOf<InvoiceMail.DepopEarning>()
        val sales = mutableListOf<MoneySale>()
        var unknown = 0
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        // Each row: "Item sold to <buyer>" (the name may be on the next line), then its status and when.
        val rows = Regex("sold to\\s*\\n?\\s*@?([A-Za-z0-9_.\\-]+)", RegexOption.IGNORE_CASE).findAll(text).toList()
        for ((k, m) in rows.withIndex()) {
            val handle = m.groupValues[1].lowercase().removeSuffix("...").trimEnd('.', '…')
            if (handle.length < 2) continue
            val endAt = rows.getOrNull(k + 1)?.range?.first ?: minOf(text.length, m.range.last + 300)
            val after = text.substring(m.range.last + 1, endAt).lowercase()
            val open = when {
                Regex("refund|cancel").containsMatchIn(after) -> null
                Regex("ship with|ship by|to ship|print label|mark as shipped|awaiting shipment|not shipped").containsMatchIn(after) -> "to_ship"
                Regex("delivered").containsMatchIn(after) ->
                    // Depop adds it to your balance 2 days after delivery.
                    if (Regex("minute|hour|\\b1 day|\\b2 days|today|yesterday").containsMatchIn(after)) "pending" else null
                Regex("shipped|in transit|on its way|out for delivery").containsMatchIn(after) -> "pending"
                else -> null
            } ?: continue
            val e = earnings.firstOrNull { it !in used && it.handle.isNotBlank() && (it.handle.startsWith(handle) || handle.startsWith(it.handle)) }
            if (e == null) { unknown++; sales += MoneySale("Sold to $handle", "", -1, -1, -1, open, "no sale email found"); continue }
            used += e
            sales += MoneySale(e.title.ifBlank { "Sold to $handle" }, fmt.format(java.util.Date(e.time)), e.priceCents,
                if (e.priceCents > 0 && e.netCents > 0) e.priceCents - e.netCents else -1, e.netCents, open)
        }
        if (sales.isEmpty()) {
            // Show what the page said, so the reading can be fixed.
            ActivityLog.add("check", "Depop money: no open sales found. Page starts: " + text.replace(Regex("\\s+"), " ").take(700))
        }
        var estimated = false
        if (rows.isEmpty()) {
            // Couldn't read the page: count Depop sale emails from the last 10 days (ship + delivery + 2 days).
            estimated = true
            val cutoff = System.currentTimeMillis() - 10L * 86_400_000
            for (e in earnings.filter { it.time >= cutoff && it.netCents > 0 })
                sales += MoneySale(e.title.ifBlank { "Sold to ${e.handle}" }, fmt.format(java.util.Date(e.time)), e.priceCents,
                    if (e.priceCents > 0) e.priceCents - e.netCents else -1, e.netCents, "pending", "from sale email")
        }
        // Ready: only your Depop Balance, if a balance page shows it.
        var available = 0L
        var note = when {
            estimated -> "Estimated from your Depop sale emails (last 10 days) — couldn't read the Sold items page."
            unknown > 0 -> "$unknown sale(s) had no Depop email to read the amount from."
            else -> ""
        }
        for (u in listOf("https://www.depop.com/sellinghub/payments/", "https://www.depop.com/settings/balance/")) {
            val raw = PageReader.evalAsync(ctx, u, TEXT_JS, timeoutMs = 25_000) ?: continue
            val text = runCatching { JSONObject(raw).optString("text") }.getOrDefault("")
            val hit = Regex("(?:depop balance|available(?: balance| to withdraw)?|withdraw(?:able)?|balance)[\\s:]{0,6}-?\\$\\s?([\\d,]+\\.\\d{2})", RegexOption.IGNORE_CASE).find(text)
            if (hit != null) { available = Math.round((hit.groupValues[1].replace(",", "").toDoubleOrNull() ?: 0.0) * 100); break }
        }
        val pending = sales.filter { it.netCents > 0 }.sumOf { it.netCents }
        ActivityLog.add("check", "Depop money: ${sales.size} sale(s) not paid out yet (${page?.summary ?: "page not read"}), from your Depop sale emails")
        return PlatformMoney("Depop", pending, available, sales, System.currentTimeMillis(), note)
    }

    private suspend fun marketplace(ctx: Context, p: Platform) {
        val s = Store.get(ctx)
        if (!s.bool(K.connected(p), false)) return
        if (p == Platform.DEPOP) {
            val exact = runCatching { depopExact(ctx) }.onFailure { ActivityLog.add("error", "Depop money: ${it.message}") }.getOrNull()
            if (exact != null) { put(ctx, exact); return }
        }
        val texts = mutableListOf<String>()
        val links = mutableListOf<Pair<String, String>>() // link text → address, to open each sale
        val reads = if (p == Platform.VINTED) listOf("https://www.vinted.com/" to VINTED_MONEY_JS) else PAGES[p].orEmpty().map { it to TEXT_JS }
        for ((u, js) in reads) {
            val raw = PageReader.evalAsync(ctx, u, js, timeoutMs = 40_000) ?: continue
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            val url = o.optString("url"); val text = o.optString("text")
            if (url.contains("login", true) || url.contains("signin", true) || o.optString("err") == "not logged in") {
                put(ctx, PlatformMoney(p.label, -1, -1, emptyList(), System.currentTimeMillis(), "Logged out of ${p.label} in the app. Log in again in Settings."))
                return
            }
            ActivityLog.add("check", "Read ${p.label} ${if (p == Platform.VINTED) "account data" else "page " + url.substringAfter(".com")} (${text.length} characters)")
            if (text.length > 100) texts += "PAGE $url\n$text"
            o.optJSONArray("links")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { l -> links += l.optString("t") to l.optString("h") } }
        }
        if (texts.isEmpty()) {
            put(ctx, PlatformMoney(p.label, -1, -1, emptyList(), System.currentTimeMillis(), "Couldn't open your ${p.label} balance pages."))
            return
        }
        if (!Gemini.configured(s)) { put(ctx, PlatformMoney(p.label, -1, -1, emptyList(), System.currentTimeMillis(), "Add a Gemini key to read the amounts.")); return }
        val prompt = """
            These are the seller's own ${p.label} account pages or account data (balance / sold items), as plain text or JSON.
            Pull out the seller's money. Only use numbers that are on the pages; use null if something isn't shown.
            Return ONLY JSON:
            {"pending_total": dollars on the way (not yet released) or null,
             "available_total": dollars ready to withdraw / in balance or null,
             "sales":[{"title":"item name","date":"YYYY-MM-DD or empty","price":dollars or null,"fees":dollars or null,
                       "net":dollars the seller gets or null,"status":"pending|available|paid_out|cancelled|to_ship"}]}
            "to_ship" = sold, not shipped yet. "pending" = shipped / in transit / delivered but money not released yet.
            "paid_out" = finished and paid. Include every sale that is still in progress; for finished ones only the last 60 days.
            "price" is the sale price; "net" only if the page shows what the seller receives.

            ${texts.joinToString("\n\n").take(24000)}
        """.trimIndent()
        try {
            // (Network calls can't run on the screen's own thread.)
            val out = withContext(Dispatchers.IO) { Gemini.generate(s, JSONArray().put(JSONObject().put("text", prompt)), json = true, maxTokens = 2500, lite = true) }
            val o = JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1))
            fun c(v: Any?): Long = when (v) {
                is Number -> Math.round(v.toDouble() * 100)
                is String -> v.replace(Regex("[^0-9.]"), "").toDoubleOrNull()?.let { Math.round(it * 100) } ?: -1
                else -> -1
            }
            val sales = o.optJSONArray("sales")?.let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val x = a.optJSONObject(i) ?: return@mapNotNull null
                    MoneySale(x.optString("title").take(80), x.optString("date"), c(x.opt("price")), c(x.opt("fees")), c(x.opt("net")), x.optString("status", "pending"))
                }
            } ?: emptyList()
            // Fill in "you get" where the page didn't show it, using the platform's seller fee.
            fun fee(price: Long): Long = when (p) {
                Platform.MERCARI -> Math.round(price * 0.10)
                Platform.DEPOP -> Math.round(price * 0.033) + 45
                else -> 0
            }
            val cutoff = System.currentTimeMillis() - 60L * 86_400_000
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            val cleaned = sales.map { x ->
                if (x.netCents < 0 && x.priceCents > 0) x.copy(feeCents = if (x.feeCents >= 0) x.feeCents else fee(x.priceCents),
                    netCents = x.priceCents - (if (x.feeCents >= 0) x.feeCents else fee(x.priceCents)), availableOn = "est. after fees")
                else x
            }.filter { x ->
                // Keep everything still in progress; drop old finished sales (older than 60 days).
                x.status in setOf("pending", "to_ship") ||
                    runCatching { fmt.parse(x.date)!!.time >= cutoff }.getOrDefault(x.date.isBlank())
            }
            // Offers change what you get: open each sale still in progress and read the real amount from its page.
            val exact = exactAmounts(ctx, p, cleaned.filter { it.status == "pending" || it.status == "to_ship" }, links)
            val withExact = cleaned.map { x -> exact[x.title]?.let { net -> x.copy(netCents = net, feeCents = if (x.priceCents > 0) x.priceCents - net else x.feeCents, availableOn = "") } ?: x }
            val inProgress = withExact.filter { it.status == "pending" || it.status == "to_ship" }
            val fromSales = inProgress.filter { it.netCents > 0 }.sumOf { it.netCents }
            val pageTotal = c(o.opt("pending_total"))
            // The page's own total wins; if it doesn't show one, add up the sales still in progress.
            val pending = if (pageTotal > 0) pageTotal else fromSales
            var available = c(o.opt("available_total"))
            var note = ""
            if (p == Platform.DEPOP) {
                // "Ready" on Depop is only your Depop Balance (wallet). Use a number only if the page shows it
                // right next to "balance" / "available" / "withdraw"; otherwise it's not ready money.
                val all = texts.joinToString("\n")
                val shown = Regex("(?:depop balance|available(?: balance| to withdraw)?|withdraw(?:able)?|balance)[\\s:]{0,6}-?\\$\\s?([\\d,]+\\.\\d{2})", RegexOption.IGNORE_CASE)
                    .findAll(all).map { Math.round((it.groupValues[1].replace(",", "").toDoubleOrNull() ?: 0.0) * 100) }.toList()
                if (shown.isEmpty()) { available = 0; note = "Depop Balance not shown on the pages read — counted as \$0 ready." }
                else if (available !in shown) available = shown.first()
            }
            put(ctx, PlatformMoney(p.label, pending, available, withExact, System.currentTimeMillis(), note))
        } catch (e: Exception) {
            val why = e.message?.take(120) ?: e.javaClass.simpleName
            ActivityLog.add("error", "${p.label} money: $why")
            put(ctx, PlatformMoney(p.label, -1, -1, emptyList(), System.currentTimeMillis(), "Couldn't read the amounts: $why"))
        }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    /** "$8.98 will be added to your Depop balance", "You'll earn $12.40", "Your earnings $30.00" … */
    private val EARN = Regex(
        "\\$\\s?([\\d,]+\\.\\d{2})\\s+will be added to your|(?:you(?:'ll| will)?\\s+(?:earn|receive|make|get)|your earnings|net proceeds|sales proceeds|you earned|you made)[^$\\n]{0,40}\\$\\s?([\\d,]+\\.\\d{2})",
        RegexOption.IGNORE_CASE,
    )

    /** Opens each in-progress sale's own page and reads what you'll actually get. Title → cents. */
    private suspend fun exactAmounts(ctx: Context, p: Platform, sales: List<MoneySale>, links: List<Pair<String, String>>): Map<String, Long> {
        val out = java.util.concurrent.ConcurrentHashMap<String, Long>()
        val host = when (p) { Platform.DEPOP -> "depop.com"; Platform.MERCARI -> "mercari.com"; else -> return out }
        val gate = Semaphore(3)
        coroutineScope {
            sales.take(20).map { s ->
                async {
                    val key = norm(s.title.removeSuffix("...").removeSuffix("…")).take(18)
                    if (key.length < 6) return@async
                    val link = links.firstOrNull { (t, h) -> h.contains(host) && norm(t).contains(key) }?.second ?: return@async
                    gate.acquire()
                    try {
                        val raw = PageReader.evalAsync(ctx, link, TEXT_JS, timeoutMs = 30_000) ?: return@async
                        val text = runCatching { JSONObject(raw).optString("text") }.getOrDefault("")
                        val m = EARN.find(text) ?: return@async
                        val v = (m.groupValues[1].ifBlank { m.groupValues[2] }).replace(",", "").toDoubleOrNull() ?: return@async
                        out[s.title] = Math.round(v * 100)
                    } finally { gate.release() }
                }
            }.forEach { it.await() }
        }
        if (sales.isNotEmpty()) ActivityLog.add("check", "${p.label}: read the exact amount for ${out.size} of ${sales.size} sale(s) in progress")
        return out
    }

    /** Reads every connected account. Takes a minute or two. */
    suspend fun refresh(ctx: Context, progress: (String) -> Unit = {}): String {
        load(ctx)
        progress("Reading Stripe (website + card reader)…")
        withContext(Dispatchers.IO) { stripe(ctx) }
        for (p in listOf(Platform.MERCARI, Platform.DEPOP, Platform.VINTED)) {
            progress("Reading your ${p.label} balance…")
            runCatching { marketplace(ctx, p) }
        }
        Store.get(ctx).setLong("revenue_updated", System.currentTimeMillis())
        val d = _data.value
        val pending = d.filter { it.pendingCents > 0 }.sumOf { it.pendingCents }
        val avail = d.filter { it.availableCents > 0 }.sumOf { it.availableCents }
        return "On its way ${EventStore.money(pending)} · ready ${EventStore.money(avail)}".also { ActivityLog.add("info", "Money check: $it") }
    }

    /** Daily, from the background check. */
    suspend fun automatic(ctx: Context) {
        val s = Store.get(ctx)
        if (System.currentTimeMillis() - s.long("revenue_updated", 0) < 20L * 3600_000) return
        refresh(ctx)
    }
}
