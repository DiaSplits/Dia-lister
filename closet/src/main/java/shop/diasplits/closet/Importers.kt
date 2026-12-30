package shop.diasplits.closet

import android.util.Base64
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Date
import java.util.Properties
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.search.AndTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.OrTerm
import javax.mail.search.ReceivedDateTerm

/** Gemini reads order pages, emails and receipts, with the same kind of key DiaLister uses. */
object Gemini {
    private val BACKUPS = listOf("gemini-2.5-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
    /** The phone test points this at a pretend Gemini. */
    internal var base = "https://generativelanguage.googleapis.com"
    fun ready(s: Store) = s.secret(Keys.GEMINI).isNotBlank()

    /** Blocking. Tries the next model when one is busy, out of free requests or retired. */
    fun ask(s: Store, prompt: String, file: Pair<String, ByteArray>? = null): String {
        val key = s.secret(Keys.GEMINI)
        if (key.isBlank()) throw AppError("Add your Gemini key in Settings first. It can be the same one DiaLister uses.")
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        file?.let { (mime, b) -> parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", mime).put("data", Base64.encodeToString(b, Base64.NO_WRAP)))) }
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("maxOutputTokens", 16000)).toString()
        var last = ""
        for (model in (listOf(s.str(Keys.MODEL).trim()) + BACKUPS).filter { it.isNotBlank() }.distinct()) {
            val req = Request.Builder().url("$base/v1beta/models/$model:generateContent").header("x-goog-api-key", key).post(body.toRequestBody(Http.JSON)).build()
            val (code, text) = try { Http.client.newCall(req).execute().use { it.code to it.body?.string().orEmpty() } }
                catch (e: java.io.IOException) { last = "Couldn't reach Gemini (${e.message})."; continue }
            if (code in 200..299) {
                val cand = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)
                if (cand?.optString("finishReason") == "MAX_TOKENS") throw AppError("There were too many orders to read at once. Open fewer orders and try again.")
                val out = cand?.optJSONObject("content")?.optJSONArray("parts").objects().filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }
                if (out.isNotBlank()) return out
                last = "Gemini gave an empty answer."; continue
            }
            val why = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrDefault("").take(200)
            last = if (code == 429) "Gemini's free requests are used up for now. Try again later." else "Gemini error $code: $why"
            if (code == 401 || code == 403 || (code == 400 && why.contains("API key", true))) throw AppError("Gemini didn't accept the key. Check it in Settings.")
        }
        throw AppError(last)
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
    const val SHOPS = "aliexpress.com, superbuy.com, buyee.jp, taobao.com, etsy.com, ebay.com, amazon.com, shein.com"
    private val ORDERISH = Regex("order|receipt|invoice|payment|paid|purchase|ship|parcel|package|deliver|refund|bought|confirm", RegexOption.IGNORE_CASE)
    private const val PER_RUN = 20
    fun ready(s: Store) = s.str(Keys.GMAIL).isNotBlank() && s.secret(Keys.GMAIL_PW).isNotBlank()

    fun check(s: Store, days: Int, progress: (String) -> Unit): String {
        if (!ready(s)) throw AppError("Add your Gmail address and app password in Settings first.")
        if (!Gemini.ready(s)) throw AppError("Add your Gemini key in Settings first. It reads the emails.")
        val props = Properties().apply {
            put("mail.store.protocol", "imaps"); put("mail.imaps.host", "imap.gmail.com"); put("mail.imaps.port", "993")
            put("mail.imaps.ssl.enable", "true"); put("mail.imaps.connectiontimeout", "20000"); put("mail.imaps.timeout", "60000")
        }
        val box = Session.getInstance(props).getStore("imaps")
        try { box.connect("imap.gmail.com", s.str(Keys.GMAIL).trim(), s.secret(Keys.GMAIL_PW).replace(" ", "")) }
        catch (e: javax.mail.AuthenticationFailedException) { throw AppError("Gmail didn't accept the sign-in. Check the address and app password in Settings.") }
        catch (e: Exception) { throw AppError("Couldn't reach Gmail. Check your connection and try again.") }
        try {
            val folder = runCatching { box.getFolder("[Gmail]/All Mail").also { it.open(Folder.READ_ONLY) } }.getOrElse { box.getFolder("INBOX").also { it.open(Folder.READ_ONLY) } }
            val from = s.str(Keys.MAIL_FROM).ifBlank { SHOPS }.split(",", "\n", " ").map { it.trim() }.filter { it.isNotBlank() }
            val since = ReceivedDateTerm(ComparisonTerm.GE, Date(System.currentTimeMillis() - days * 86_400_000L))
            progress("Looking for order emails…")
            val seen = s.str(Keys.MAIL_SEEN).split(",").filter { it.isNotBlank() }.toMutableList()
            fun id(m: Message) = (m.getHeader("Message-ID")?.firstOrNull() ?: (m.subject.orEmpty() + m.receivedDate?.time)).hashCode().toString()
            val todo = folder.search(AndTerm(OrTerm(from.map { FromStringTerm(it) }.toTypedArray()), since))
                .filter { ORDERISH.containsMatchIn(it.subject.orEmpty()) }.sortedBy { it.receivedDate }.filter { id(it) !in seen }
            var added = 0; var problem: String? = null; var done = 0
            for ((i, m) in todo.take(PER_RUN).withIndex()) {
                progress("Reading email ${i + 1} of ${minOf(todo.size, PER_RUN)}…")
                try {
                    val before = s.now.purchases.size
                    val html = html(m)
                    val marked = mark(html.ifBlank { plain(m) })
                    val text = "Subject: ${m.subject}\nReceived: ${m.receivedDate}\nFrom: ${m.from?.firstOrNull()}\n\n" + marked.text
                    val kept = Media.addText(s, text)
                    Importer.read(s, "an email from a shop", marked.copy(text = text), receipt = kept)
                    val now = s.now
                    if (kept !in now.files) s.file(kept).delete()
                    added += now.purchases.size - before
                    seen += id(m); done++
                    s.setStr(Keys.MAIL_SEEN, seen.takeLast(3000).joinToString(","))
                } catch (e: Exception) { problem = e.message; break } // not marked as read, so the next check tries it again
            }
            runCatching { folder.close(false) }
            if (problem != null && done == 0) throw AppError(problem)
            val left = todo.size - done
            return when {
                todo.isEmpty() -> "No new order emails."
                else -> "Read $done emails and added $added purchases." + (if (left > 0) " $left left: check again to go on." else "") + (problem?.let { " Stopped early: $it" } ?: "")
            }
        } finally { runCatching { box.close() } }
    }

    private fun html(p: Part): String = when {
        p.isMimeType("text/html") -> p.content.toString()
        p.isMimeType("multipart/*") -> (p.content as Multipart).let { mp -> (0 until mp.count).joinToString("") { html(mp.getBodyPart(it)) } }
        else -> ""
    }
    private fun plain(p: Part): String = when {
        p.isMimeType("text/plain") -> p.content.toString()
        p.isMimeType("multipart/*") -> (p.content as Multipart).let { mp -> (0 until mp.count).joinToString("\n") { plain(mp.getBodyPart(it)) } }
        else -> ""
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
