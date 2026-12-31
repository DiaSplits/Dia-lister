package shop.diasplits.closet

import android.util.Base64
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Date

/** Gemini reads order pages, emails and receipts, with the same kind of key DiaLister uses. */
object Gemini {
    // From Google's list of current models. The small ones have the most free requests; the bigger one is better at recognising characters.
    private val SMALL = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-3.8-flash")
    private val BIG = listOf("gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
    /** Models Google has switched off for this key. */
    private val gone = java.util.Collections.synchronizedSet(HashSet<String>())
    /** The phone test points this at a pretend Gemini. */
    internal var base = "https://generativelanguage.googleapis.com"
    fun ready(s: Store) = s.secret(Keys.GEMINI).isNotBlank()

    /** Blocking. Tries the next model when one is busy, out of free requests or retired. */
    fun ask(s: Store, prompt: String, file: Pair<String, ByteArray>? = null, pictures: List<Pair<String, ByteArray>> = emptyList(), big: Boolean = false): String {
        val key = s.secret(Keys.GEMINI)
        if (key.isBlank()) throw AppError("Add your Gemini key in Settings first. It can be the same one DiaLister uses.")
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        file?.let { (mime, b) -> parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", mime).put("data", Base64.encodeToString(b, Base64.NO_WRAP)))) }
        for ((label, b) in pictures) parts.put(JSONObject().put("text", label)).put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", Base64.encodeToString(b, Base64.NO_WRAP))))
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("maxOutputTokens", 16000)).toString()
        var last = ""; var busy = false
        for (round in 1..4) {
            var wait = 0L // seconds until a per-minute limit lets go; 0 = waiting won't help
            for (model in (listOf(s.str(Keys.MODEL).trim()) + if (big) BIG else SMALL).filter { it.isNotBlank() && it !in gone }.distinct()) {
                val req = Request.Builder().url("$base/v1beta/models/$model:generateContent").header("x-goog-api-key", key).post(body.toRequestBody(Http.JSON)).build()
                val (code, text) = try { Net.sturdy(s.ctx, "Gemini") { Http.client.newCall(req).execute().use { it.code to it.body?.string().orEmpty() } } }
                    catch (e: java.io.InterruptedIOException) { last = "Gemini took too long to answer. Try again."; busy = true; continue }
                    catch (e: java.io.IOException) { throw Blocked("Couldn't reach Gemini. Check your internet, keep the closet open, and try again.") }
                if (code in 200..299) {
                    val cand = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)
                    if (cand?.optString("finishReason") == "MAX_TOKENS") throw AppError("There were too many orders to read at once. Open fewer orders and try again.")
                    val out = cand?.optJSONObject("content")?.optJSONArray("parts").objects().filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }
                    if (out.isNotBlank()) return out
                    last = "Gemini gave an empty answer."; ActivityLog.add("$model gave an empty answer"); continue
                }
                val why = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrDefault("").take(200)
                ActivityLog.add("$model answered $code: $why")
                if (code == 401 || code == 403 || (code == 400 && why.contains("API key", true))) throw Blocked("Gemini didn't accept the key. Check it in Settings.")
                if (code == 404) { gone += model; last = "Gemini has retired $model."; continue }
                last = if (code == 429) "Gemini's free requests are used up for now." else if (code >= 500) "Gemini is overloaded right now." else "Gemini error $code: $why"
                if (code == 429 || code >= 500) busy = true
                pauseFor(code, text)?.let { wait = if (wait == 0L) it else minOf(wait, it) }
            }
            if (wait == 0L || round == 4) break
            Thread.sleep(wait * 1000)
        }
        throw if (busy) Blocked(last) else AppError(last.ifBlank { "No Gemini model answered. Check the key in Settings." })
    }

    /** How many seconds to wait before asking again, or null when that won't help today. */
    fun pauseFor(code: Int, text: String): Long? = when {
        code >= 500 -> 8L
        code != 429 || text.contains("PerDay") -> null
        else -> (Regex("\"retryDelay\"\\s*:\\s*\"([\\d.]+)s\"").find(text) ?: Regex("retry in ([\\d.]+)s").find(text))?.groupValues?.get(1)?.toDoubleOrNull()?.toLong()?.plus(1).let { if (it == null) 20L else it.takeIf { n -> n <= 70 } }
    }
}

/** Phones cut connections when the screen goes off or another app is opened. */
object Net {
    private fun inFront(ctx: android.content.Context): Boolean {
        val m = android.app.ActivityManager.RunningAppProcessInfo(); android.app.ActivityManager.getMyMemoryState(m)
        return m.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE && ctx.getSystemService(android.os.PowerManager::class.java).isInteractive
    }

    /** Waits a little longer each time, and until the app is on screen again (up to 10 minutes). */
    fun pause(ctx: android.content.Context, drops: Int) {
        Thread.sleep(1500L * drops)
        val until = System.currentTimeMillis() + 600_000
        while (!inFront(ctx) && System.currentTimeMillis() < until) Thread.sleep(1000)
    }

    /** Tries again when the connection drops. A request that's merely slow isn't repeated. */
    fun <T> sturdy(ctx: android.content.Context, what: String, go: () -> T): T {
        var drops = 0
        while (true) try { return go() } catch (e: java.io.InterruptedIOException) { throw e } catch (e: java.io.IOException) {
            drops++; ActivityLog.add("$what connection dropped (try $drops of 4): ${ActivityLog.why(e)}")
            if (drops >= 4) throw e
            pause(ctx, drops)
        }
    }
}

/** US dollar rates from the European Central Bank (free, no key), for the day of the purchase. */
object Rates {
    fun usd(currency: String, date: Long): Double {
        if (currency == "USD") return 1.0
        if (!Regex("[A-Z]{3}").matches(currency)) throw AppError("\"$currency\" isn't a currency code.")
        val day = if (date in 1..System.currentTimeMillis()) java.time.Instant.ofEpochMilli(date).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString() else "latest"
        val r = Request.Builder().url("https://api.frankfurter.dev/v1/$day?base=$currency&symbols=USD").build()
        val (code, text) = Http.client.newCall(r).execute().use { it.code to it.body?.string().orEmpty() }
        if (code !in 200..299) throw AppError("Couldn't get a rate for $currency.")
        return JSONObject(text).getJSONObject("rates").getDouble("USD")
    }

    /** Fills in rates for anything that needs one. Whatever can't be fetched stays marked. */
    fun fill(s: Store) {
        val need = s.now.purchases.filter { it.currency != "USD" && it.rate <= 0 && it.total != 0L }
        val got = HashMap<Pair<String, Long>, Double>()
        for (p in need) {
            val r = got[p.currency to p.date] ?: runCatching { usd(p.currency, p.date) }.getOrNull() ?: continue
            got[p.currency to p.date] = r
            s.update { c -> c.purchase(p.id)?.takeIf { it.rate <= 0 && it.currency == p.currency }?.let { c.put(it.copy(rate = r)) } ?: c }
        }
    }
}

/** Text with numbered links and pictures, so the AI can point at one instead of having to copy an address. */
data class Marked(val text: String, val links: List<String>, val images: List<String>)

object Importer {
    /** Blocking. Reads orders out of [m] (or a receipt [file]) and adds the new ones to the unsorted list. Returns a line for the screen. */
    fun read(s: Store, source: String, m: Marked?, file: Pair<String, ByteArray>? = null, receipt: String? = null, referer: String = ""): String {
        val prompt = Orders.prompt(source, LocalDate.now()) + (m?.let { "\n\nCONTENT:\n" + it.text.take(120_000) } ?: "")
        val drafts = try { Orders.parse(Gemini.ask(s, prompt, file), m?.links.orEmpty(), m?.images.orEmpty()) }
            catch (e: org.json.JSONException) { throw AppError("Gemini's answer couldn't be read. Try again.") }
        // A receipt covers everything read from it, so each piece keeps a copy.
        return add(s, drafts.map { d -> if (receipt == null) d else d.copy(purchase = d.purchase.copy(receipts = listOf(receipt))) }, referer)
    }

    fun add(s: Store, drafts: List<Orders.Draft>, referer: String = ""): String {
        var res: Orders.Merged? = null
        s.update { c -> Orders.merge(c, drafts).also { res = it }.closet }
        val r = res!!
        ActivityLog.add("Read ${drafts.size} pieces: ${r.added.size} new, ${r.updated} updated, ${r.known} already here")
        for (d in r.added) if (d.imageUrl.isNotBlank()) Media.download(s, d.imageUrl, referer)?.let { f ->
            s.update { c -> c.purchase(d.purchase.id)?.let { c.put(it.copy(photos = it.photos + f)) } ?: c }
        }
        Rates.fill(s)
        if (drafts.isEmpty()) return "No orders found there."
        return listOfNotNull(
            if (r.added.isNotEmpty()) "Added ${r.added.size} to your unsorted purchases." else "Nothing new.",
            if (r.updated > 0) "Updated ${r.updated}." else null, if (r.known > 0) "${r.known} already here." else null,
        ).joinToString(" ")
    }

    /** Loads a sorted costume list, then fetches the shop's picture of each piece. Pictures that didn't come are tried again when the list is loaded again. */
    fun list(s: Store, text: String, say: (String) -> Unit = {}): String {
        val entries = CostumeList.parse(text)
        var res: CostumeList.Loaded? = null
        s.update { c -> CostumeList.load(c, entries).also { res = it }.closet }
        val r = res!!
        ActivityLog.add("Loaded a list: ${r.costumes} new costumes, ${r.pieces} new pieces, ${r.known} already here, ${r.photos.size} pictures to fetch, ${r.mine.values.sumOf { it.size }} of your own photos")
        CostumeList.mascots(text).mapNotNull { l -> runCatching { android.util.Base64.decode(l.substringAfter(','), android.util.Base64.DEFAULT) }.getOrNull() }.let { if (it.isNotEmpty()) s.setMascots(it) }
        val done = java.util.concurrent.atomic.AtomicInteger(); val got = java.util.concurrent.atomic.AtomicInteger()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        say("Getting pictures…")
        try {
            r.photos.map { (id, links) -> pool.submit {
                val files = links.mapNotNull { picture(s, it) }
                if (files.isNotEmpty()) { got.incrementAndGet(); s.update { c -> c.purchase(id)?.let { c.put(it.copy(photos = it.photos + files)) } ?: c } }
                say("Getting pictures… ${done.incrementAndGet()} of ${r.photos.size}")
            } }.forEach { it.get() }
        } finally { pool.shutdownNow() }
        var charts = 0
        r.charts.forEach { (id, links) ->
            val files = links.mapNotNull { picture(s, it) }
            if (files.isNotEmpty()) { charts++; s.update { c -> c.purchase(id)?.let { c.put(it.copy(charts = it.charts + files)) } ?: c } }
            say("Getting size charts…")
        }
        // One after the other, so a costume's photos keep the order of the list.
        var own = 0
        r.mine.forEach { (id, links) -> links.forEach { link ->
            picture(s, link)?.let { n ->
                val name = CostumeList.fileName(link)
                if (s.file(n).renameTo(s.file(name))) { own++; s.update { c -> c.costume(id)?.let { c.put(it.copy(photos = (it.photos + name).distinct())) } ?: c } }
            }
        } }
        Rates.fill(s)
        val all = r.photos.size + r.charts.size + r.mine.values.sumOf { it.size }; val missed = all - got.get() - own - charts
        if (missed > 0) ActivityLog.problem("$missed of $all pictures from the list couldn't be fetched")
        return listOfNotNull("Added ${r.costumes} costume${if (r.costumes == 1) "" else "s"} and ${r.pieces} piece${if (r.pieces == 1) "" else "s"}, with ${got.get()} picture${if (got.get() == 1) "" else "s"}.",
            if (own > 0) "Added $own of your own photo${if (own == 1) "" else "s"}." else null,
            if (charts > 0) "Added $charts size chart${if (charts == 1) "" else "s"}." else null,
            if (r.measured > 0) "Filled in measurements for ${r.measured} piece${if (r.measured == 1) "" else "s"}." else null,
            if (r.known > 0) "${r.known} already here." else null,
            if (missed > 0) "$missed picture${if (missed == 1) "" else "s"} didn't load. Load the list again to try those once more." else null).joinToString(" ")
    }

    private fun picture(s: Store, link: String): String? {
        if (link.startsWith("data:image/")) return runCatching { Media.addImage(s, android.util.Base64.decode(link.substringAfter(','), android.util.Base64.DEFAULT)) }.getOrNull()
        // "page:" is a product page: its main picture is in its og:image tag.
        val link = if (!link.startsWith("page:")) link else runCatching { Http.client.newCall(Request.Builder().url(link.substring(5)).header("User-Agent", Http.AGENT).build()).execute().use { if (it.isSuccessful) CostumeList.pagePicture(it.body?.string().orEmpty()) else null } }.getOrNull() ?: return null
        val big = CostumeList.full(link)
        return Media.download(s, big) ?: if (big != link) Media.download(s, link) else null
    }

    fun receipt(s: Store, bytes: ByteArray): String {
        val pdf = Media.isPdf(bytes)
        val name = Media.addReceipt(s, bytes)
        // Phone photos are big; the kept receipt is the original, the AI gets a smaller copy.
        val send = if (pdf) "application/pdf" to bytes else "image/jpeg" to (Media.addImage(s, bytes)?.let { n -> s.file(n).let { f -> f.readBytes().also { f.delete() } } } ?: bytes)
        return read(s, "a receipt or order screenshot", null, send, receipt = name)
    }
}

/** Order emails from Gmail, read-only, with an app password that stays on this phone. */
object Mail {
    /** Port of the phone test's mail server on this phone. */
    internal var pretend: Int? = null
    const val SHOPS = "aliexpress.com, superbuy.com, buyee.jp, taobao.com, etsy.com, ebay.com, amazon.com, shein.com"
    fun ready(s: Store) = s.str(Keys.GMAIL).isNotBlank() && s.secret(Keys.GMAIL_PW).isNotBlank()

    fun check(s: Store, days: Int, progress: (String) -> Unit): String {
        if (!ready(s)) throw AppError("Add your Gmail address and app password in Settings first.")
        if (!Gemini.ready(s)) throw AppError("Add your Gemini key in Settings first. It reads the emails.")
        val from = s.str(Keys.MAIL_FROM).ifBlank { SHOPS }.split(",", "\n", " ").map { it.trim() }.filter { it.isNotBlank() }
        val since = Date(System.currentTimeMillis() - days * 86_400_000L)
        val login = Mailbox.Login(s.str(Keys.GMAIL).trim(), s.secret(Keys.GMAIL_PW).replace(" ", "")).let { l -> pretend?.let { l.copy(host = "127.0.0.1", port = it, secure = false) } ?: l }
        val seen = LinkedHashSet(s.str(Keys.MAIL_SEEN).split(",").filter { it.isNotBlank() })
        fun done(ids: Collection<String>) { if (seen.addAll(ids)) s.setStr(Keys.MAIL_SEEN, seen.toList().takeLast(10000).joinToString(",")) }
        fun open(want: Set<String>, take: (Mailbox.Letter) -> Unit = {}) = Mailbox.fetch(login, from, since, want, progress, { ActivityLog.add(it) }, { Net.pause(s.ctx, it) }, take)
        val start = s.now.purchases.size
        fun added() = (s.now.purchases.size - start).coerceAtLeast(0)
        ActivityLog.add("Checking order emails from the last $days days")
        tidy(s)

        val heads = open(emptySet())
        val plan = MailPlan.make(heads, seen, MailPlan.known(s.now))
        ActivityLog.add("Found ${heads.size} emails about orders, ${heads.count { it.id !in seen }} new: ${plan.open.size} AliExpress orders to read, ${plan.unsure.size + plan.ai.size} from other shops to look at, the rest are delivery updates, tracking and ads")
        if (heads.all { it.id in seen }) return "No new order emails."

        // AliExpress first: it needs no AI, so nothing can run out.
        val odd = mutableListOf<Mailbox.Letter>(); var failed = 0
        try { if (plan.open.isNotEmpty()) open(plan.open.map { it.id }.toSet()) { m ->
            try {
                val ali = AliExpress.read(m.subject, m.html, m.received?.time ?: System.currentTimeMillis())
                if (ali == null) odd += m else { keep(s, m, ali); done(plan.follow[m.id].orEmpty() + m.id) }
            } catch (e: Exception) { failed++; ActivityLog.problem("Couldn't read \"${m.subject}\": ${ActivityLog.why(e)}") }
        } } finally { s.update { Orders.settle(MailPlan.move(it, plan.moves), System.currentTimeMillis()) } } // also for what was read before an interruption
        ActivityLog.add("AliExpress: ${added()} pieces added" + if (odd.isNotEmpty()) ", ${odd.size} emails had a different layout" else "")
        done(plan.skip)

        // The other shops: first by subject, all at once, then only the ones that could be cosplay.
        try {
            val want = plan.ai.toMutableList()
            for (some in plan.unsure.chunked(80)) {
                progress("Sorting the other shops' emails…")
                val pick = Cosplays.pickEmails(s, some.map { it.subject to it.from.substringAfterLast("@").trimEnd('>') })
                want += some.filterIndexed { i, _ -> i in pick }; done(some.filterIndexed { i, _ -> i !in pick }.map { it.id })
            }
            ActivityLog.add("Other shops: ${want.size} emails worth reading")
            val letters = odd.toMutableList()
            if (want.isNotEmpty()) open(want.map { it.id }.toSet()) { letters += it }
            for ((i, m) in letters.withIndex()) {
                progress("Reading order ${i + 1} of ${letters.size} from other shops…")
                try {
                    val before = s.now.purchases.size
                    if (m.html.isNotBlank() || m.plain.isNotBlank()) {
                        val marked = mark(m.html.ifBlank { m.plain }).let { if (AliExpress.isFrom(m.from)) it.copy(text = AliExpress.trim(it.text)) else it }
                        val text = "Subject: ${m.subject}\nReceived: ${m.received}\nFrom: ${m.from}\n\n" + marked.text
                        val kept = Media.addText(s, text)
                        try { Importer.read(s, "an email from a shop", marked.copy(text = text), receipt = kept) } finally { if (kept !in s.now.files) s.file(kept).delete() }
                    }
                    ActivityLog.add("Read \"${m.subject}\": ${(s.now.purchases.size - before).let { if (it == 0) "nothing new" else "$it added" }}")
                    done(plan.follow[m.id].orEmpty() + m.id)
                } catch (e: Blocked) { throw e } // not marked as read, so the next scan tries it again
                catch (e: Exception) { failed++; ActivityLog.problem("Couldn't read \"${m.subject}\": ${ActivityLog.why(e)}") }
            }
        } catch (e: AppError) { throw Blocked((if (added() > 0) "Added ${added()} purchases, then stopped. " else "") + e.message + " Scan again later to go on from here.") }
        return (if (added() > 0) "Added ${added()} purchases." else "Nothing new to add.") + if (failed > 0) " $failed emails couldn't be read; see the activity log." else ""
    }

    /** Version 1.5 took parcel tracking emails for orders. Takes those back out, once, unless they were put on a costume. */
    private fun tidy(s: Store) {
        if (s.str("tidied").isNotBlank()) return
        val parcel = Regex("^Subject: (Package [A-Z0-9]+|Your \\d+ packages)\\b")
        val gone = s.now.purchases.filter { p -> p.costumeId.isBlank() && p.receipts.isNotEmpty() && p.receipts.all { r -> r.endsWith(".txt") && runCatching { parcel.containsMatchIn(s.file(r).readText()) }.getOrDefault(false) } }
        if (gone.isNotEmpty()) { s.update { c -> gone.fold(c) { a, p -> a.dropPurchase(p.id) } }; ActivityLog.add("Took out ${gone.size} entries made from parcel tracking emails: ${gone.joinToString { it.name }}") }
        s.setStr("tidied", "1")
    }

    /** An AliExpress email that was read on the phone: its pieces with their pictures, and the email as the receipt. */
    fun keep(s: Store, m: Mailbox.Letter, ali: AliExpress.Read) {
        if (ali.drafts.isEmpty()) { s.update { Orders.advance(it, ali.orderNo, ali.stage) }; return }
        val kept = Media.addText(s, "Subject: ${m.subject}\nReceived: ${m.received}\nFrom: ${m.from}\n\n" + AliExpress.trim(mark(m.html).text))
        try { Importer.add(s, ali.drafts.map { it.copy(purchase = it.purchase.copy(receipts = listOf(kept))) }) } finally { if (kept !in s.now.files) s.file(kept).delete() }
    }

    fun mark(html: String): Marked {
        val links = mutableListOf<String>(); val images = mutableListOf<String>()
        fun un(s: String) = s.replace("&amp;", "&")
        var h = html.replace(Regex("(?is)<(style|script|head)\\b.*?</\\1>"), " ")
        h = Regex("(?is)<img\\b[^>]*?\\bsrc\\s*=\\s*[\"'](https?://[^\"']+)[\"'][^>]*>").replace(h) { images += un(it.groupValues[1]); " [IMG ${images.size}] " }
        h = Regex("(?is)<a\\b[^>]*?\\bhref\\s*=\\s*[\"'](https?://[^\"']+)[\"'][^>]*>").replace(h) { links += un(it.groupValues[1]); " [LINK ${links.size}] " }
        h = h.replace(Regex("(?i)<(br|/p|/tr|/div|/li|/h\\d)\\b[^>]*>"), "\n").replace(Regex("<[^>]+>"), " ")
        val text = android.text.Html.fromHtml(h.replace("\n", "<br>"), android.text.Html.FROM_HTML_MODE_LEGACY).toString()
        return Marked(text.lines().map { it.replace(Regex("[\\s\\u00a0\\u200c\\u034f\\u00ad]+"), " ").trim() }.filter { it.isNotBlank() }.joinToString("\n"), links, images)
    }
}
