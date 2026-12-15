package shop.diasplits.lister

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Reads your UNiTY B2B account (with the login you made inside the app):
 * order history, each order's items, and each product's release / US arrival month.
 */
object Unity {
    const val LOGIN_URL = "https://unityb2b.com/customer/account/login/"
    private const val BASE = "https://unityb2b.com"

    class NotLoggedIn : Exception("Log in to UNiTY first (Settings → Marketplace logins).")

    private fun cents(s: String): Long =
        Regex("([\\d,]+(?:\\.\\d+)?)").find(s)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let { Math.round(it * 100) } ?: 0

    private val HISTORY_JS = """
        (function(){
          function cell(tr, label, i){ var c = tr.querySelector('td[data-th="'+label+'"]'); if(!c){ c = tr.querySelectorAll('td')[i]; } return c ? c.innerText.trim() : ''; }
          var out = [];
          [].slice.call(document.querySelectorAll('table tbody tr')).forEach(function(tr){
            var a = tr.querySelector('a[href*="/sales/order/view/"]'); if(!a) return;
            out.push({no: cell(tr,'Order #',0), date: cell(tr,'Date',1), total: cell(tr,'Order Total',3), status: cell(tr,'Status',4), view: a.href});
          });
          return JSON.stringify({url: location.href, orders: out});
        })()
    """.trimIndent()

    private val ORDER_JS = """
        (function(){
          var seen = {}, out = [];
          [].slice.call(document.querySelectorAll('tr')).forEach(function(tr){
            var t = tr.innerText || ''; var m = t.match(/Ordered\s*:?\s*(\d+)/i); if(!m) return;
            var skuEl = tr.querySelector('[data-th="SKU"], td.sku, .col.sku');
            var sku = skuEl ? skuEl.innerText.trim() : ((t.match(/\b(\d{8,14})\b/) || [])[1] || '');
            if(!sku || seen[sku]) return; seen[sku] = 1;
            var nameEl = tr.querySelector('.product-item-name, [data-th="Product Name"] strong, td.name strong, .col.name strong');
            var name = nameEl ? nameEl.innerText.trim() : t.split('\n')[0].trim();
            var priceEl = tr.querySelector('[data-th="Price"] .price, td.price .price, .col.price .price');
            var price = priceEl ? priceEl.innerText : ((t.match(/\$[\d,]+\.\d\d/) || [''])[0]);
            out.push({sku: sku, name: name.replace(/\s+/g,' '), qty: +m[1], price: price});
          });
          var d = (document.querySelector('.order-date') || {}).innerText || '';
          return JSON.stringify({url: location.href, date: d, lines: out});
        })()
    """.trimIndent()

    private val PRODUCT_JS = """
        (function(){
          var m = {};
          [].slice.call(document.querySelectorAll('table tr')).forEach(function(tr){
            var c = tr.querySelectorAll('th,td'); if(c.length == 2){ m[c[0].innerText.trim()] = c[1].innerText.trim(); }
          });
          var img = (document.querySelector('meta[property="og:image"]') || {}).content || '';
          var sku = ((document.body.innerText || '').match(/SKU#?\s*:?\s*(\d{8,14})/) || [])[1] || '';
          var links = [].slice.call(document.querySelectorAll('a.product-item-link')).map(function(a){ return a.href; });
          return JSON.stringify({url: location.href, spec: m, img: img, sku: sku, links: links});
        })()
    """.trimIndent()

    private suspend fun run(ctx: Context, url: String, js: String): JSONObject {
        val raw = PageReader.eval(ctx, url, js) ?: throw Exception("UNiTY didn't load. Check your internet and try again.")
        val o = JSONObject(raw)
        if (o.optString("url").contains("/customer/account/login")) throw NotLoggedIn()
        return o
    }

    private val dateIn = listOf(SimpleDateFormat("M/d/yy", Locale.US), SimpleDateFormat("MMMM d, yyyy", Locale.US))
    private fun parseDate(s: String): Long = dateIn.firstNotNullOfOrNull { f -> runCatching { f.parse(s.trim())?.time }.getOrNull() } ?: 0L

    /**
     * Imports new orders (all of them with [full]) and looks up release months for products not checked yet.
     * [progress] gets short status lines for the screen.
     */
    suspend fun sync(ctx: Context, full: Boolean = false, progress: (String) -> Unit = {}): String {
        val ss = SupplyStore.get(ctx)
        val have = ss.orderNos()
        val orders = mutableListOf<JSONObject>()
        for (page in 1..10) {
            progress("Reading your order history (page $page)…")
            val o = run(ctx, "$BASE/sales/order/history/?limit=50&p=$page", HISTORY_JS)
            val list = o.optJSONArray("orders") ?: JSONArray()
            var added = 0
            for (i in 0 until list.length()) {
                val ord = list.getJSONObject(i)
                if (orders.none { it.optString("no") == ord.optString("no") }) { orders += ord; added++ }
            }
            // Stop at the last page, or once we reach orders we already have.
            if (added == 0 || list.length() < 50) break
            if (!full && list.let { a -> (0 until a.length()).any { a.getJSONObject(it).optString("no") in have } }) break
        }
        val todo = orders.filter { full || it.optString("no") !in have }
        var newLines = 0
        todo.forEachIndexed { i, ord ->
            val no = ord.optString("no")
            progress("Reading order #$no (${i + 1} of ${todo.size})…")
            val o = runCatching { run(ctx, ord.optString("view"), ORDER_JS) }.getOrElse { if (it is NotLoggedIn) throw it else return@forEachIndexed }
            val date = parseDate(ord.optString("date")).takeIf { it > 0 } ?: parseDate(o.optString("date"))
            val ls = o.optJSONArray("lines") ?: JSONArray()
            val lines = (0 until ls.length()).map { j ->
                val l = ls.getJSONObject(j)
                SupplyLine(
                    key = "$no:${l.optString("sku")}", orderNo = no, orderDate = date, sku = l.optString("sku"),
                    name = l.optString("name"), qty = l.optInt("qty"), unitCents = cents(l.optString("price")),
                )
            }
            newLines += lines.size
            ss.upsert(lines)
        }
        val found = lookUpProducts(ctx, progress)
        val shared = SupplyStore.shareMonths(ss.lines.value)
        ss.updateAll { l -> shared.firstOrNull { it.key == l.key } ?: l }
        var web = ""
        if (ss.lines.value.any { it.status != "arrived" && it.month.isBlank() } && Gemini.configured(Store.get(ctx))) {
            web = " " + kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { webMonths(ctx, force = false, progress = progress) }
        }
        val missing = ss.lines.value.count { it.status != "arrived" && it.month.isBlank() }
        Store.get(ctx).setLong(K.UNITY_LAST_SYNC, System.currentTimeMillis())
        return buildString {
            append(if (todo.isEmpty()) "No new orders." else "Imported ${todo.size} order(s), $newLines item line(s).")
            if (found > 0) append(" Found release months for $found product(s).")
            if (missing > 0) append(" $missing item(s) still need a month.")
            if (web.isNotBlank()) append(web)
        }
    }

    /** Looks up each product we haven't checked yet. */
    private suspend fun lookUpProducts(ctx: Context, progress: (String) -> Unit): Int {
        val ss = SupplyStore.get(ctx)
        val skus = ss.lines.value.filter { !it.looked && it.sku.isNotBlank() }.map { it.sku }.distinct()
        var found = 0
        skus.forEachIndexed { i, sku ->
            progress("Looking up release months (${i + 1} of ${skus.size})…")
            val info = runCatching { product(ctx, sku) }.getOrElse { if (it is NotLoggedIn) throw it else null }
            ss.updateAll { l ->
                if (l.sku != sku) l
                else if (info == null) l.copy(looked = true)
                else {
                    val m = info.optJSONObject("spec") ?: JSONObject()
                    fun f(vararg keys: String) = keys.firstNotNullOfOrNull { k -> m.keys().asSequence().firstOrNull { it.equals(k, true) }?.let { m.optString(it) } }.orEmpty()
                    val rel = SupplyStore.parseMonth(f("Release Date (Estimate)", "Release Date"))
                    val arr = SupplyStore.parseMonth(f("US Arrival (Estimate)", "US Arrival", "Arrival (Estimate)"), last = true)
                    if (rel.isNotBlank() || arr.isNotBlank()) found++
                    l.copy(
                        looked = true,
                        release = rel.ifBlank { l.release }, arrival = arr.ifBlank { l.arrival },
                        dateNote = if (rel.isNotBlank() || arr.isNotBlank()) "" else l.dateNote,
                        series = f("Series").ifBlank { l.series }, srpCents = cents(f("SRP")).takeIf { it > 0 } ?: l.srpCents,
                        size = f("Product Size").ifBlank { l.size }, manufacturer = f("Manufacturer").ifBlank { l.manufacturer },
                        image = info.optString("img").ifBlank { l.image },
                    )
                }
            }
        }
        return found
    }

    /** Finds the product page for a barcode. Returns its details, or null if UNiTY took the page down. */
    private suspend fun product(ctx: Context, sku: String): JSONObject? {
        val s = run(ctx, "$BASE/catalogsearch/result/?q=$sku", PRODUCT_JS)
        fun isIt(o: JSONObject): Boolean {
            val spec = o.optJSONObject("spec") ?: return false
            return o.optString("sku") == sku || spec.optString("Barcode") == sku
        }
        if (isIt(s)) return s // search went straight to the product
        val links = s.optJSONArray("links") ?: return null
        for (i in 0 until minOf(3, links.length())) {
            val p = run(ctx, links.getString(i), PRODUCT_JS)
            if (isIt(p)) return p
        }
        return null
    }

    // ---------------- release months from the web ----------------

    private fun addMonths(m: String, n: Int): String = runCatching {
        val f = SimpleDateFormat("yyyy-MM", Locale.US)
        val c = java.util.Calendar.getInstance().apply { time = f.parse(m)!!; add(java.util.Calendar.MONTH, n) }
        f.format(c.time)
    }.getOrDefault(m)

    private fun monthsBetween(a: String, b: String): Int? = runCatching {
        val (ya, ma) = a.split("-").map { it.toInt() }; val (yb, mb) = b.split("-").map { it.toInt() }
        (yb - ya) * 12 + (mb - ma)
    }.getOrNull()

    /** How long UNiTY usually takes after the Japan release, from your own items that show both (default 2 months). */
    fun usualGap(lines: List<SupplyLine>): Int {
        val gaps = lines.filter { it.dateNote.isBlank() && it.release.isNotBlank() && it.arrival.isNotBlank() }
            .mapNotNull { monthsBetween(it.release, it.arrival) }.filter { it in 0..8 }.sorted()
        return if (gaps.isEmpty()) 2 else gaps[gaps.size / 2]
    }

    /**
     * Asks Gemini (with Google Search) for the Japan release month of items that still need one,
     * then adds UNiTY's usual delay to estimate US arrival. One request covers several release groups.
     */
    fun webMonths(ctx: Context, force: Boolean = true, progress: (String) -> Unit = {}): String {
        val store = Store.get(ctx)
        if (!Gemini.configured(store)) return "Add your Gemini key in Settings to look months up online."
        val ss = SupplyStore.get(ctx)
        // Automatic runs skip items already searched once, to save your Gemini allowance.
        val tried = store.str("unity_web_tried").split(",").filter { it.isNotBlank() }.toMutableSet()
        val need = ss.lines.value.filter { it.status != "arrived" && it.month.isBlank() && (force || it.key !in tried) }
        if (need.isEmpty()) return "Every item already has a month."
        val groups = mutableListOf<MutableList<SupplyLine>>()
        need.forEach { l -> groups.firstOrNull { g -> SupplyStore.sameRelease(g[0], l) }?.add(l) ?: groups.add(mutableListOf(l)) }
        val gap = usualGap(ss.lines.value)
        var found = 0
        // Newest orders first (most likely still coming), 10 groups per search, spaced out to stay under per-minute limits.
        groups.sortByDescending { g -> g.maxOf { it.orderDate } }
        groups.chunked(10).forEachIndexed { ci, chunk ->
            if (ci > 0) Thread.sleep(6_000)
            progress("Searching online for release months (${ci * 10 + 1}–${ci * 10 + chunk.size} of ${groups.size})…")
            val list = chunk.mapIndexed { i, g ->
                val l = g.first()
                "$i. ${l.name.removeSuffix(" Pre Order")} | JAN/barcode ${l.sku}" +
                    (if (l.manufacturer.isNotBlank()) " | ${l.manufacturer}" else "") +
                    (if (g.size > 1) " | same release as: " + g.drop(1).take(3).joinToString("; ") { it.name.removeSuffix(" Pre Order") } else "")
            }.joinToString("\n")
            val prompt = """
                Find the official JAPAN release month for each of these anime figures / goods (prize figures, plush, blind boxes).
                Search by the JAN barcode and the product name. Prefer the maker's site, AmiAmi, Hobby Search, HLJ, Good Smile, Taito/SEGA/Furyu/Bandai prize schedules.
                Only give a month you actually found for THIS product (not a different version). If not found, use "".
                Reply with ONLY a JSON array, no other text:
                [{"i":0,"month":"YYYY-MM","source":"site name"}]

                $list
            """.trimIndent()
            val out = runCatching {
                Gemini.generate(store, JSONArray().put(JSONObject().put("text", prompt)), json = true, maxTokens = 1200, search = true)
            }.getOrElse {
                val limit = (it.message ?: "").contains("429")
                val why = if (limit) "Gemini's limit for now was reached. Tap Find release months online again later to continue." else (it.message ?: "")
                return if (found > 0) "Found $found month(s) online, then paused. $why" else "Online lookup paused. $why"
            }
            chunk.flatten().forEach { tried += it.key }
            store.setStr("unity_web_tried", tried.toList().takeLast(800).joinToString(","))
            val arr = runCatching { JSONArray(out.substring(out.indexOf('['), out.lastIndexOf(']') + 1)) }.getOrNull() ?: return@forEachIndexed
            for (k in 0 until arr.length()) {
                val r = arr.optJSONObject(k) ?: continue
                val g = chunk.getOrNull(r.optInt("i", -1)) ?: continue
                val rel = Regex("^(20\\d\\d)-(\\d{1,2})").find(r.optString("month").trim())?.let { "%s-%02d".format(it.groupValues[1], it.groupValues[2].toInt()) } ?: continue
                val src = r.optString("source").take(30)
                val keys = g.map { it.key }.toSet()
                ss.updateAll { l ->
                    if (l.key !in keys || l.month.isNotBlank()) l
                    else l.copy(release = rel, arrival = addMonths(rel, gap), dateNote = "Web: Japan ${SupplyStore.monthLabel(rel)}${if (src.isNotBlank()) " ($src)" else ""}, +$gap mo for US")
                }
                found++
            }
        }
        val left = ss.lines.value.count { it.status != "arrived" && it.month.isBlank() }
        return "Found $found release month(s) online." + if (left > 0) " $left item(s) still need one." else ""
    }

    // ---------------- shipment invoices ----------------

    /**
     * Reads a "Ready for Shipment" invoice PDF with AI and spreads its tariff + shipping over the items in it,
     * by price (a $15 figure carries more than a $5 mascot).
     */
    fun applyInvoice(ctx: Context, uri: Uri): String {
        val store = Store.get(ctx)
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw Exception("Couldn't open that file.")
        if (bytes.size > 15 * 1024 * 1024) throw Exception("That file is too big to read.")
        val prompt = """
            This PDF has one or more invoices from the wholesaler UNiTY Trading. Return JSON:
            {"orders":[{"order":"order number exactly as printed","lines":[{"sku":"product id / barcode digits","qty":number,"price":number}]}],
             "tariff": total of every "Tariff Surcharge" amount in the file,
             "shipping": total of every "Shipping" amount in the file,
             "tracking": "tracking number(s) if shown, comma separated"}
            Use 0 when a total isn't shown. Numbers only, no $ signs.
        """.trimIndent()
        val parts = JSONArray()
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "application/pdf").put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))))
            .put(JSONObject().put("text", prompt))
        val out = JSONObject(Gemini.generate(store, parts, json = true, maxTokens = 4096))
        val tariff = Math.round(out.optDouble("tariff", 0.0) * 100)
        val ship = Math.round(out.optDouble("shipping", 0.0) * 100)
        val extra = tariff + ship
        val ss = SupplyStore.get(ctx)
        fun norm(n: String) = n.trim().trimStart('0')
        val pairs = mutableListOf<Pair<SupplyLine, Int>>() // line, units in this shipment
        val orders = out.optJSONArray("orders") ?: JSONArray()
        for (i in 0 until orders.length()) {
            val o = orders.getJSONObject(i)
            val no = norm(o.optString("order"))
            val mine = ss.lines.value.filter { norm(it.orderNo) == no }
            if (mine.isEmpty()) continue
            val ls = o.optJSONArray("lines")
            if (ls == null || ls.length() == 0) { mine.forEach { pairs += it to it.qty }; continue }
            for (j in 0 until ls.length()) {
                val l = ls.getJSONObject(j)
                val hit = mine.firstOrNull { it.sku == l.optString("sku").filter { c -> c.isDigit() } } ?: continue
                pairs += hit to (l.optInt("qty").takeIf { it > 0 } ?: hit.qty)
            }
        }
        if (pairs.isEmpty()) throw Exception("Couldn't match this invoice to any imported orders. Sync your UNiTY orders first.")
        val value = pairs.sumOf { (l, q) -> l.unitCents * q }.coerceAtLeast(1)
        val id = "inv-" + System.currentTimeMillis()
        for ((l, q) in pairs) {
            val share = extra * (l.unitCents * q) / value
            val landed = l.unitCents + if (q > 0) share / q else 0
            ss.update(l.key) { it.copy(status = if (it.status == "arrived") "arrived" else "shipped", landedCents = landed, shipment = id) }
        }
        ss.addShipment(SupplyShipment(id, System.currentTimeMillis(), tariff, ship, out.optString("tracking"), pairs.map { it.first.key }))
        return "Shipment added: ${pairs.size} item line(s). Tariff ${EventStore.money(tariff)} + shipping ${EventStore.money(ship)} split by price."
    }

    // ---------------- reminders ----------------

    /** At the start of each month: what's due this month (notification + Discord). Also a daily check for new orders. */
    suspend fun automatic(ctx: Context) {
        val store = Store.get(ctx)
        if (store.bool(K.UNITY_CONNECTED, false) && System.currentTimeMillis() - store.long(K.UNITY_LAST_SYNC, 0) > 20L * 3600_000) {
            runCatching { sync(ctx) }
        }
        val month = SupplyStore.thisMonth()
        if (store.str(K.SUPPLY_MONTH_NOTED) == month) return
        val due = SupplyStore.get(ctx).lines.value.filter { it.status != "arrived" && it.month == month }
        store.setStr(K.SUPPLY_MONTH_NOTED, month)
        if (due.isEmpty()) return
        val units = due.sumOf { it.qty }
        Notifier.notify(
            ctx, "supply".hashCode(), "📦 Arriving this month: $units item${if (units == 1) "" else "s"}",
            due.take(3).joinToString(", ") { it.name.removeSuffix(" Pre Order") } + if (due.size > 3) "…" else "", null, null,
        )
        Discord.later(ctx, "arrivals") { s ->
            Discord.post(s, Discord.generalChannel(s), "📦 **Arriving ${SupplyStore.monthLabel(month)}** (UNiTY estimate)\n" +
                due.joinToString("\n") { "• ${it.qty}× ${it.name.removeSuffix(" Pre Order")}" })
        }
    }
}
