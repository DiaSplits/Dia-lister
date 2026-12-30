package shop.diasplits.lister

import android.util.Log

import android.content.Context
import android.util.Base64
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class Suggestion(
    val title: String,
    val description: String,
    val brand: String,
    val category: String,
    val condition: String,
    val searchQuery: String,
    val priceEstimate: Double?,
    val confidence: String,
    val notes: String,
    val tagName: String = "",
)

object Gemini {
    fun configured(s: Store) = s.str(K.GEMINI_KEY).isNotBlank()

    /** Gemini gets its own time limit (75 s) so a slow model doesn't hang the app. */
    private val geminiClient by lazy {
        Http.client.newBuilder().readTimeout(75, java.util.concurrent.TimeUnit.SECONDS).callTimeout(90, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    /** Last reason a backup model was skipped (shown in Settings). */
    @Volatile var lastRefusal: String = ""

    /** Google's own explanation from an error reply. */
    fun errorMessage(text: String): String =
        runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrNull()?.ifBlank { null } ?: text.take(300)

    /** Main model first, then the backups in the order you listed them. */
    fun modelChain(store: Store): List<String> {
        val main = store.str(K.GEMINI_MODEL).trim().ifBlank { K.DEFAULT_MODEL }
        val backups = store.str(K.GEMINI_BACKUP_MODEL, K.DEFAULT_BACKUPS).split(",", "\n").map { it.trim() }.filter { it.isNotBlank() }
        return (listOf(main) + backups).distinctBy { it.lowercase() }
    }

    /** Models whose daily limit is used up today (cleared at midnight Pacific). */
    fun usedUp(store: Store): Set<String> =
        if (System.currentTimeMillis() < store.long(K.GEMINI_BACKUP_UNTIL, 0))
            store.str(K.GEMINI_USED_UP).split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        else emptySet()

    /** The model to use right now: the first in the chain that still has daily requests left. */
    fun currentModel(store: Store): String {
        val gone = usedUp(store)
        val chain = modelChain(store)
        return chain.firstOrNull { it.lowercase() !in gone } ?: chain.first()
    }

    /**
     * Removes repeats from a title, e.g. "Super Sonico - Super Sonico - Trio-Try-iT" → "Super Sonico - Trio-Try-iT".
     */
    fun tidyTitle(t: String): String {
        fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
        // 1. Drop a " - " / " | " section that repeats an earlier one.
        val parts = t.split(Regex("\\s+[-–|·]\\s+"))
        val seen = mutableListOf<String>()
        val kept = parts.filter { p -> val n = norm(p); if (n.isBlank() || n in seen) false else { seen += n; true } }
        var out = kept.joinToString(" - ")
        // 2. Collapse a phrase repeated right after itself ("Super Sonico Super Sonico").
        out = out.replace(Regex("(?i)\\b([\\p{L}\\p{N}][\\p{L}\\p{N}' .-]{2,40}?)(?:\\s*[-–|:,]?\\s+)\\1\\b"), "$1")
        return out.replace(Regex("\\s{2,}"), " ").trim()
    }

    /** Forget today's "used up" marks (e.g. after a fix, or when you know a model still has requests left). */
    fun clearUsedUp(store: Store) { store.setStr(K.GEMINI_USED_UP, ""); store.setLong(K.GEMINI_BACKUP_UNTIL, 0) }

    private fun markUsedUp(store: Store, model: String) {
        val gone = usedUp(store) + model.lowercase()
        store.setStr(K.GEMINI_USED_UP, gone.joinToString(","))
        store.setLong(K.GEMINI_BACKUP_UNTIL, nextPacificMidnight())
    }

    /** When Gemini's daily limits reset: the next midnight, Pacific time. */
    fun nextPacificMidnight(): Long {
        val c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("America/Los_Angeles"))
        c.add(java.util.Calendar.DAY_OF_YEAR, 1)
        c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0)
        c.set(java.util.Calendar.SECOND, 30); c.set(java.util.Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    /** Blocking. */
    /**
     * [lite]: a small job (tag names, recaps, receipts, style notes) — use the Lite models first, which allow
     * 500 requests a day, and keep the main model's small daily allowance for listing suggestions.
     */
    fun generate(store: Store, parts: JSONArray, json: Boolean, maxTokens: Int = 2048, search: Boolean = false, lite: Boolean = false): String {
        val key = store.str(K.GEMINI_KEY).trim()
        if (key.isBlank()) throw ApiException("Add your Gemini API key in Settings first.")
        // Web searches use the backup (Lite) models first: they have far bigger daily allowances.
        val chain = modelChain(store).let { c -> if ((search || lite) && c.size > 1) c.drop(1) + c.first() else c }
        val skip = mutableSetOf<String>() // models skipped for this request only
        var busyRetries = 0
        fun available(m: String) = m.lowercase() !in usedUp(store) && m.lowercase() !in skip
        var model = chain.firstOrNull { available(it) } ?: chain.first()
        val body = JSONObject().put(
            "contents",
            JSONArray().put(JSONObject().put("role", "user").put("parts", parts)),
        )
        // Keep each request quick and lean: cap the answer length and keep "thinking" low.
        // (Thinking tokens count toward the cap, so leave some room.)
        val gen = JSONObject().put("maxOutputTokens", maxTokens + 1024)
        // Google Search grounding can't be combined with a forced JSON reply, so ask for JSON in the prompt instead.
        if (json && !search) gen.put("responseMimeType", "application/json")
        if (search) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        // Models that rejected our thinking setting before (remembered per model).
        fun refusesThinkingSetting(m: String) = store.str(K.GEMINI_THINK_REFUSERS).split(",").any { it.trim().equals(m, true) }
        fun applyThinking() {
            val g3 = model.lowercase().startsWith("gemini-3")
            // Gemini 3 models use thinkingLevel (default is "high", which is slow); older ones use thinkingBudget.
            if (refusesThinkingSetting(model)) gen.remove("thinkingConfig")
            else gen.put("thinkingConfig", if (g3) JSONObject().put("thinkingLevel", "low") else JSONObject().put("thinkingBudget", 0))
            // Temperature isn't recommended for Gemini 3 models.
            if (g3) gen.remove("temperature") else gen.put("temperature", 0.4)
        }
        applyThinking()
        body.put("generationConfig", gen)
        fun build() = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody(Http.JSON))
            .build()
        var req = build()
        var attempt = 0
        var code: Int
        var text: String
        while (true) {
            val r = try {
                geminiClient.newCall(req).execute().use { it.code to (it.body?.string() ?: "") }
            } catch (e: java.io.IOException) {
                // Took too long or the connection dropped: try the next model in the list for this request.
                val i = chain.indexOfFirst { it.equals(model, true) }
                val next = chain.drop(i + 1).firstOrNull { available(it) }
                if (next != null) { Log.w("DiaLister", "Gemini $model: ${e.message}; trying $next"); ActivityLog.add("ai", "$model was too slow; used $next"); model = next; applyThinking(); req = build(); attempt = 0; continue }
                throw ApiException(
                    if (e is java.net.SocketTimeoutException) "Gemini took too long to answer. Check your connection and try again."
                    else "Couldn't reach Gemini: ${e.message}",
                )
            }
            code = r.first; text = r.second
            // Google busy (503 "high demand") or a server hiccup: use the next model, or wait a moment and retry.
            if (code in 500..504) {
                skip += model.lowercase()
                val next = chain.firstOrNull { available(it) }
                if (next != null) { ActivityLog.add("ai", "$model was busy ($code); used $next"); model = next; applyThinking(); req = build(); attempt = 0; continue }
                if (busyRetries < 2) { busyRetries++; skip.clear(); Thread.sleep(4000L * busyRetries); model = chain.firstOrNull { available(it) } ?: chain.first(); applyThinking(); req = build(); continue }
            }
            // Some models don't accept the "no thinking" setting (often just "invalid argument"):
            // remember that for this model and resend without it.
            if (code == 400 && gen.has("thinkingConfig")) {
                val list = store.str(K.GEMINI_THINK_REFUSERS).split(",").map { it.trim() }.filter { it.isNotBlank() } + model
                store.setStr(K.GEMINI_THINK_REFUSERS, list.distinct().joinToString(","))
                gen.remove("thinkingConfig")
                req = build()
                continue
            }
            // A backup model that rejects the request (wrong name, unsupported setting, not available):
            // skip it for today and try the next one in the list.
            // The main model too, when Google has retired it (404).
            if (code == 404 || code in listOf(400, 403) && (search || !model.equals(chain.first(), true))) {
                Log.w("DiaLister", "Gemini $model refused ($code): ${text.take(300)}")
                ActivityLog.add("ai", "$model refused the request ($code): ${errorMessage(text).take(150)}")
                lastRefusal = "$model: " + errorMessage(text)
                // A web search a model can't do shouldn't block that model for everything else.
                if (search) skip += model.lowercase() else markUsedUp(store, model)
                val next = chain.firstOrNull { available(it) }
                if (next != null) { model = next; applyThinking(); req = build(); attempt = 0; continue }
            }
            if (code != 429) break
            val wait = Regex("""retry in ([0-9.]+)s""").find(text)?.groupValues?.get(1)?.toDoubleOrNull()
                ?: Regex(""""retryDelay"\s*:\s*"([0-9.]+)s"""").find(text)?.groupValues?.get(1)?.toDoubleOrNull()
                ?: 15.0
            val daily = text.contains("PerDay", ignoreCase = true) || text.contains("per day", ignoreCase = true)
            // Daily limit used up: move to the next backup model until the limits reset (midnight Pacific).
            // A per-minute limit only skips this model for this one request.
            if (daily || wait > 40 || attempt >= 2) {
                if (daily && !search) markUsedUp(store, model) else skip += model.lowercase()
                val next = chain.firstOrNull { available(it) }
                if (next != null) {
                    model = next
                    applyThinking()
                    req = build()
                    attempt = 0
                    continue
                }
            }
            if (attempt >= 2 || daily || wait > 40) break
            // Too many requests in a minute: wait as long as Gemini asks, then try again.
            Thread.sleep(((wait + 1) * 1000).toLong())
            attempt++
        }
        if (code == 429) {
            throw ApiException(
                (if (chain.size > 1) "All your Gemini models hit their limits (error 429). " else "Gemini's usage limit was reached (error 429). ") +
                    "Wait a minute and try again. " +
                    "If it keeps happening, you've used today's free allowance: it resets at midnight Pacific time, " +
                    "or you can turn on billing for your key in Google AI Studio for much higher limits.",
            )
        }
        if (code !in 200..299) throw ApiException("Gemini error $code ($model): ${errorMessage(text)}")
        val o = JSONObject(text)
        val cand = o.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw ApiException("Gemini gave no answer (it may have blocked the image).")
        val ps = cand.optJSONObject("content")?.optJSONArray("parts")
            ?: throw ApiException("Gemini gave an empty answer.")
        val sb = StringBuilder()
        for (i in 0 until ps.length()) sb.append(ps.getJSONObject(i).optString("text"))
        return sb.toString()
    }

    data class ReceiptInfo(val amountCents: Long?, val category: String, val note: String, val date: Long?)

    /** Reads a hotel booking, gas or toll receipt screenshot. Blocking. */
    fun readReceipt(store: Store, path: String): ReceiptInfo {
        val cats = Expense.CATEGORIES.joinToString(", ")
        val prompt = """
            This is a screenshot or photo of a receipt or booking for a small business selling at a convention.
            Find the TOTAL amount actually charged or due, including taxes and fees (for a hotel: the full stay total, not the nightly rate).
            Reply with JSON only:
            {"amount_usd": number or null, "category": one of [$cats], "vendor": "business name", "date": "YYYY-MM-DD" (check-in date for hotels) or null,
             "note": "short note, e.g. 'Hilton Garden Inn, 3 nights' or 'Shell, 12.4 gal'"}
        """.trimIndent()
        val b64 = Base64.encodeToString(Images.jpegBytes(path, 1600, 85), Base64.NO_WRAP)
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", b64)))
        val o = JSONObject(extractJson(generate(store, parts, true, maxTokens = 400, lite = true)))
        val amt = o.opt("amount_usd").let { (it as? Number)?.toDouble() ?: it?.toString()?.replace("$", "")?.replace(",", "")?.toDoubleOrNull() }
        val cat = o.optString("category").let { c -> Expense.CATEGORIES.firstOrNull { it.equals(c, true) } ?: "Other" }
        val date = o.optString("date").takeIf { it.matches(Regex("""\d{4}-\d{2}-\d{2}""")) }?.let {
            runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(it)?.time }.getOrNull()
        }
        val note = o.optString("note").ifBlank { o.optString("vendor") }
        return ReceiptInfo(amt?.let { Math.round(it * 100) }, cat, note.take(80), date)
    }

    /** Short price-tag names for many items in one request (keeps under Gemini's per-minute limit). Blocking. */
    fun shortNames(store: Store, items: List<Item>): Map<String, String> {
        if (items.isEmpty()) return emptyMap()
        val list = JSONArray()
        items.forEach { list.put(JSONObject().put("id", it.id).put("title", it.title).put("description", it.description.take(300))) }
        val prompt = """
            For each anime/idol merchandise item below, write a very short name for a price tag.
            Rules for each name: at most 26 characters. Lead with the character's name (short form fans use, e.g. "Miku", "Gojo", "Nezuko").
            Then add the most useful identifier: product line, version or type (e.g. "Luminasta 16th", "Pop Up Parade", "Acrylic Stand", "Nendoroid").
            Separate parts with " · ". No price, no shop name, no quotes, no emoji.
            Reply with JSON only: {"names": [{"id": "...", "name": "..."}]}

            Items:
            $list
        """.trimIndent()
        val raw = generate(store, JSONArray().put(JSONObject().put("text", prompt)), json = true, maxTokens = 60 * items.size + 200, lite = true)
        val arr = JSONObject(extractJson(raw)).optJSONArray("names") ?: return emptyMap()
        val out = mutableMapOf<String, String>()
        for (k in 0 until arr.length()) {
            val o = arr.optJSONObject(k) ?: continue
            val n = o.optString("name").trim().trim('"').take(32)
            if (n.isNotBlank()) out[o.optString("id")] = n
        }
        return out
    }

    /** A short price-tag name, focused on the character. Blocking. */
    fun shortName(store: Store, title: String, description: String): String {
        val prompt = """
            Write a very short name for a price tag on this anime/idol merchandise item.
            Rules: at most 26 characters. Lead with the character's name (short form fans use, e.g. "Miku", "Gojo", "Nezuko").
            Then add the most useful identifier: product line, version or type (e.g. "Luminasta 16th", "Pop Up Parade", "Acrylic Stand", "Nendoroid").
            Separate parts with " · ". No price, no brand of the shop, no quotes, no emoji. Reply with the name only.

            Listing title: $title
            Description: ${description.take(600)}
        """.trimIndent()
        val raw = generate(store, JSONArray().put(JSONObject().put("text", prompt)), json = false, maxTokens = 60, lite = true)
        return raw.lines().firstOrNull { it.isNotBlank() }.orEmpty().trim().trim('"', '\'', '*').take(32)
    }

    private fun extractJson(raw: String): String {
        val a = raw.indexOf('{')
        val b = raw.lastIndexOf('}')
        if (a < 0 || b <= a) throw ApiException("Couldn't read the AI's answer. Try again.")
        return raw.substring(a, b + 1)
    }

    private fun prompt(store: Store, hint: String): String {
        val sb = StringBuilder()
        sb.append(
            """
            You write resale listings for diasplits.shop, a shop selling anime and idol merchandise — mostly Japanese imports such as acrylic stands, can badges, rubber straps, charms, plush, figures and blind-box goods. Listings go on Mercari, Depop, Vinted and the shop's own website.

            Look at the photos and identify the EXACT item: franchise/series, character(s), the product line or collection name, manufacturer (e.g. Good Smile, Bandai, Movic, Sega, Taito, Furyu, Animate), release year or event if you can tell, size, and any text, JAN barcode or logo visible on packaging. Be specific. If you are not sure, say what you're unsure of in "notes" instead of guessing.

            """.trimIndent(),
        )
        if (hint.isNotBlank()) sb.append("\nThe seller says: ").append(hint.trim()).append("\n")
        // Stock you've told me about (from the maker's page): exact names and specs to use if the photos match.
        sb.append("\n").append(KnownCosts.productFacts()).append("\n")

        val notes = store.str(K.STYLE_NOTES)
        if (notes.isNotBlank()) {
            sb.append("\nThe seller's writing-style rules (follow these closely):\n").append(notes).append("\n")
        }
        // Once style rules exist they carry most of the style, so send just 2 short examples (fewer tokens per request).
        val ex = store.examples().takeLast(if (notes.isNotBlank()) 2 else 4)
        val exLen = if (notes.isNotBlank()) 700 else 1000
        if (ex.isNotEmpty()) {
            sb.append("\nExamples of the seller's own finished listings. Match their tone, structure, length, emoji and hashtag use, and the details they always mention:\n")
            ex.forEachIndexed { i, e ->
                sb.append("--- Example ${i + 1} ---\n")
                if (e.title.isNotBlank()) sb.append("Title: ").append(e.title).append("\n")
                sb.append(e.final.take(exLen)).append("\n")
            }
        }
        sb.append(
            """

            Reply with JSON only, in this shape:
            {"title": "max 80 characters, keyword-rich, the way the seller titles things. Never repeat a word or name: if the series and the character are the same (e.g. Super Sonico, Hatsune Miku), write it once. Use the spare characters for useful keywords instead (product line, maker, version)",
             "description": "the full listing description",
             "brand": "manufacturer or brand",
             "category": "short item type, e.g. Acrylic stand",
             "condition": "one of: New, Like new, Good, Fair, Poor",
             "search_query": "3-8 words that would find this EXACT item on eBay: character + product line + maker",
             "tag_name": "price-tag name, max 26 characters, character first then product line, parts separated by ' · ' (e.g. 'Miku · Luminasta 16th')",
             "price_estimate_usd": number or null,
             "confidence": "high, medium or low",
             "notes": "anything you're unsure about"}
            """.trimIndent(),
        )
        return sb.toString()
    }

    /** Blocking. */
    fun suggest(store: Store, photos: List<String>, hint: String): Suggestion {
        val parts = JSONArray()
        parts.put(JSONObject().put("text", prompt(store, hint)))
        // 3 photos at 768 px: Gemini reads small images just as well and each costs far fewer tokens.
        photos.take(3).forEach { p ->
            val b64 = Base64.encodeToString(Images.jpegBytes(p, 768, 78), Base64.NO_WRAP)
            parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", b64)))
        }
        val o = JSONObject(extractJson(generate(store, parts, true, maxTokens = 1500)))
        val est = o.opt("price_estimate_usd")
        return Suggestion(
            title = tidyTitle(o.optString("title")).take(80),
            description = o.optString("description"),
            brand = o.optString("brand"),
            category = o.optString("category"),
            condition = o.optString("condition"),
            searchQuery = o.optString("search_query"),
            priceEstimate = (est as? Number)?.toDouble() ?: est?.toString()?.toDoubleOrNull(),
            confidence = o.optString("confidence"),
            notes = o.optString("notes"),
            tagName = o.optString("tag_name").trim().take(32),
        )
    }

    /** Blocking. Summarizes how the seller writes, from her edits of AI drafts and her samples. */
    fun styleNotes(store: Store): String {
        val ex = store.examples().takeLast(10)
        if (ex.isEmpty()) return ""
        val sb = StringBuilder(
            "Below are resale listings written by one seller. Where an AI draft is shown, the seller rewrote it — pay close attention to what she changed, added and removed. " +
                "Write up to 12 short bullet-point rules describing HER style for titles and descriptions: tone, structure, length, emoji, hashtags, details she always includes " +
                "(condition wording, shipping, bundling, measurements, etc.), phrases she uses, and things she removes from AI drafts. Output only the bullets.\n\n",
        )
        ex.forEachIndexed { i, e ->
            sb.append("### Listing ${i + 1}\n")
            if (e.aiDraft.isNotBlank()) sb.append("AI draft:\n").append(e.aiDraft.take(700)).append("\n\n")
            sb.append("Her final:\n")
            if (e.title.isNotBlank()) sb.append("Title: ").append(e.title).append("\n")
            sb.append(e.final.take(900)).append("\n\n")
        }
        return generate(store, JSONArray().put(JSONObject().put("text", sb.toString())), false, maxTokens = 700, lite = true).trim()
    }
}

object Learning {
    /** Called whenever a listing is saved: remembers what you wrote so future drafts match it. */
    fun recordFinal(ctx: Context, item: Item) {
        if (item.description.isBlank()) return
        if (ClosetImport.isFromCloset(Store.get(ctx), item.id)) return // costume wording shouldn't teach the figure style
        // If you kept the AI text exactly, there's nothing new to learn.
        if (item.aiDescription.isNotBlank() &&
            item.description.trim() == item.aiDescription.trim() &&
            item.title.trim() == item.aiTitle.trim()
        ) return
        Store.get(ctx).addExample(StyleExample(item.id, item.aiDescription, item.title, item.description))
    }

    /** Blocking. Re-learns your style rules every 8 edited listings. */
    fun maybeRefreshNotes(ctx: Context, force: Boolean = false) {
        val s = Store.get(ctx)
        if (!Gemini.configured(s)) return
        if (!force && s.int(K.EDITS_SINCE_NOTES, 0) < 8) return
        val notes = Gemini.styleNotes(s)
        if (notes.isNotBlank()) {
            s.setStr(K.STYLE_NOTES, notes)
            s.setInt(K.EDITS_SINCE_NOTES, 0)
        }
    }
}
