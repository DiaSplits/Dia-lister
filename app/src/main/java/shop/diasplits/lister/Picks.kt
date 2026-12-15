package shop.diasplits.lister

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One thing a supplier is offering that matches what sells well for you. */
data class BuyPick(
    val name: String, val supplier: String, val price: String, val why: String,
    val url: String, val series: String, val strength: String,
) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("supplier", supplier).put("price", price)
        .put("why", why).put("url", url).put("series", series).put("strength", strength)
    companion object {
        fun fromJson(o: JSONObject) = BuyPick(
            o.optString("name"), o.optString("supplier"), o.optString("price"), o.optString("why"),
            o.optString("url"), o.optString("series"), o.optString("strength", "medium"),
        )
    }
}

/**
 * Weekly "what to buy": reads what your suppliers are offering (UNiTY with your login, Wholesale Japan,
 * any other pages you add, and screenshots of promo emails you give it) and matches it to the series that sell for you.
 */
object Picks {
    const val DEFAULT_SOURCES = "UNiTY | https://unityb2b.com\nWholesale Japan | https://wholesalejapan.shop"
    private const val K_SOURCES = "pick_sources"
    private const val K_PICKS = "buy_picks"
    private const val K_TIME = "buy_picks_time"
    private const val K_SKIP = "buy_picks_skip"
    private const val WEEK = 7L * 86_400_000

    fun sources(s: Store): List<Pair<String, String>> =
        s.str(K_SOURCES).ifBlank { DEFAULT_SOURCES }.lines().mapNotNull { l ->
            val parts = l.split("|").map { it.trim() }
            val url = parts.lastOrNull()?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            (if (parts.size > 1) parts[0] else Uri.parse(url).host.orEmpty()) to url
        }
    fun sourcesText(s: Store) = s.str(K_SOURCES).ifBlank { DEFAULT_SOURCES }
    fun setSources(s: Store, text: String) = s.setStr(K_SOURCES, text.trim())

    fun load(s: Store): List<BuyPick> = runCatching {
        val a = JSONArray(s.str(K_PICKS)); (0 until a.length()).map { BuyPick.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())
    fun skipped(s: Store): String = s.str(K_SKIP)
    fun lastRun(s: Store) = s.long(K_TIME, 0)

    /** What has sold, by series, over the last 6 months — the "what sells for you" side. */
    private fun salesSummary(ctx: Context): String {
        val s = Store.get(ctx)
        val since = System.currentTimeMillis() - 182L * 86_400_000
        val sales = Ledger.load(ctx).filter { it.time >= since }
        if (sales.isEmpty()) return "No sales recorded yet."
        val bySeries = sales.groupBy { Ledger.seriesOf(s, it.title) }
        val lines = bySeries.map { (series, l) ->
            val units = l.sumOf { it.units }
            val rev = l.sumOf { it.priceCents * it.units }
            val days = l.filter { it.listedAt in 1 until it.time }.map { (it.time - it.listedAt) / 86_400_000.0 }
            Triple(series, units, "$series: $units sold, ${EventStore.money(rev)}" +
                (if (days.isNotEmpty()) ", sells in ~${days.average().toInt()} days" else ""))
        }.sortedByDescending { it.second }
        val stock = s.items.value.filter { !it.sold }.groupBy { Ledger.seriesOf(s, it.title) }
            .mapValues { (_, l) -> l.sumOf { it.quantity } }
        val slow = s.items.value.filter { !it.sold && it.ageDays >= 60 }.groupBy { Ledger.seriesOf(s, it.title) }
            .mapValues { it.value.size }.toList().sortedByDescending { it.second }.take(8)
        val onTheWay = SupplyStore.get(ctx).lines.value.filter { it.status != "arrived" }
            .groupBy { it.series.ifBlank { it.name.take(40) } }.mapValues { (_, l) -> l.sumOf { it.qty } }
        val topTitles = sales.groupBy { it.title }.toList().sortedByDescending { (_, l) -> l.sumOf { it.units } }.take(15)
        return buildString {
            append("SALES BY SERIES (last 6 months):\n"); lines.take(25).forEach { append("- ${it.third}\n") }
            append("\nTOP ITEMS:\n"); topTitles.forEach { (t, l) -> append("- ${t.take(80)} ×${l.sumOf { it.units }}\n") }
            append("\nIN STOCK NOW (series: units): ${stock.toList().sortedByDescending { it.second }.take(25).joinToString { "${it.first}: ${it.second}" }}\n")
            if (slow.isNotEmpty()) append("SLOW (listed 60+ days): ${slow.joinToString { "${it.first}: ${it.second}" }}\n")
            if (onTheWay.isNotEmpty()) append("ALREADY ORDERED, ON THE WAY: ${onTheWay.toList().take(25).joinToString { "${it.first}: ${it.second}" }}\n")
        }
    }

    /** Reads a supplier site: the front page plus its "new / pre-order / sale" pages. */
    private suspend fun readSupplier(ctx: Context, name: String, url: String): String? {
        val home = Suppliers.page(ctx, url) ?: return null
        val want = Regex("pre-?order|new|arriv|latest|coming|release|restock|sale|deal|limited", RegexOption.IGNORE_CASE)
        val host = Uri.parse(url).host.orEmpty().removePrefix("www.")
        val links = home.optJSONArray("links") ?: JSONArray()
        val more = (0 until links.length()).mapNotNull { links.optJSONObject(it) }
            .filter { it.optString("h").contains(host) && (want.containsMatchIn(it.optString("h")) || want.containsMatchIn(it.optString("t"))) }
            .map { it.optString("h").substringBefore('#') }
            .filter { !Regex("login|account|cart|checkout|help|faq|policy|contact", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            .distinct().take(3)
        val texts = mutableListOf(home.optString("text").take(6000))
        for (u in more) Suppliers.page(ctx, u)?.let { texts += "PAGE $u\n" + it.optString("text").take(7000) }
        ActivityLog.add("check", "Buy ideas: read ${texts.size} page(s) from $name")
        return "=== $name ($url) ===\n" + texts.joinToString("\n\n").take(16000)
    }

    /** Finds this week's ideas. Screenshots of promo emails can be added. */
    suspend fun run(ctx: Context, screenshots: List<Uri> = emptyList(), progress: (String) -> Unit = {}): String {
        val s = Store.get(ctx)
        if (!Gemini.configured(s)) throw Exception("Add a Gemini key first.")
        progress("Sorting your sales by series…")
        withContext(Dispatchers.IO) { runCatching { Ledger.classify(ctx) } }
        val summary = salesSummary(ctx)
        val offers = mutableListOf<String>()
        for ((name, url) in sources(s)) {
            if (url.contains("unityb2b") && !s.bool(K.UNITY_CONNECTED, false)) continue
            progress("Reading $name…")
            runCatching { readSupplier(ctx, name, url) }.getOrNull()?.let { offers += it }
        }
        val parts = JSONArray()
        for (u in screenshots.take(6)) {
            val path = Images.importUri(ctx, u) ?: continue
            val b = Images.jpegBytes(path, 1600, 85).also { java.io.File(path).delete() }
            parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg")
                .put("data", android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP))))
        }
        if (offers.isEmpty() && parts.length() == 0) throw Exception("Couldn't read any supplier pages (log in to UNiTY in the app, or add screenshots).")
        progress("Matching offers to what sells for you…")
        parts.put(JSONObject().put("text", """
            You help a small anime/idol merch reseller (conventions + Mercari/Depop/Vinted + website) decide what to buy wholesale this week.
            Below are (1) their sales history and stock, and (2) what suppliers are offering right now${if (screenshots.isNotEmpty()) ", plus screenshots of supplier promo emails" else ""}.
            Pick up to 8 specific offered products worth buying, favoring series/characters that sell well and fast for them,
            and avoid series that are slow, already heavily stocked, or already on the way. Only pick products that actually appear in the offers.
            Note minimum order quantities or deadlines if shown. Mention wholesale price and suggested retail if shown.
            Return ONLY JSON:
            {"picks":[{"name":"product","supplier":"which supplier","price":"wholesale price / MOQ / deadline as shown","why":"one short sentence tied to their sales numbers","url":"product or page URL if known, else empty","series":"series","strength":"high|medium"}],
             "skip":"one short sentence on what to avoid this week and why"}

            ${summary}

            OFFERS:
            ${offers.joinToString("\n\n").take(40000)}
        """.trimIndent()))
        val out = withContext(Dispatchers.IO) { Gemini.generate(s, parts, json = true, maxTokens = 2500, lite = true) }
        val o = JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1))
        val a = o.optJSONArray("picks") ?: JSONArray()
        val picks = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(BuyPick::fromJson) }.filter { it.name.isNotBlank() }
        s.setStr(K_PICKS, JSONArray().apply { picks.forEach { put(it.toJson()) } }.toString())
        s.setStr(K_SKIP, o.optString("skip"))
        s.setLong(K_TIME, System.currentTimeMillis())
        val msg = "Buy ideas: ${picks.size} pick(s) from ${offers.size} supplier(s)" + (if (screenshots.isNotEmpty()) " + ${screenshots.size} screenshot(s)" else "") + "."
        ActivityLog.add("ai", msg)
        postToDiscord(ctx, picks, o.optString("skip"))
        return msg
    }

    private fun postToDiscord(ctx: Context, picks: List<BuyPick>, skip: String) {
        val s = Store.get(ctx)
        if (picks.isEmpty() || !Discord.configured(s)) return
        val t = StringBuilder("🛒 **Buy ideas this week**\n")
        picks.forEachIndexed { i, p ->
            t.append("${i + 1}. ${if (p.strength == "high") "⭐ " else ""}**${p.name.take(70)}** (${p.supplier}) ${p.price.take(50)}\n   ${p.why.take(140)}\n")
        }
        if (skip.isNotBlank()) t.append("\n🙅 $skip\n")
        runCatching { Discord.post(s, Discord.generalChannel(s), t.toString().take(1900)) }
    }

    /** Weekly, from the background check (Thursday or later, so it's ready for the Friday summary). */
    suspend fun automatic(ctx: Context) {
        val s = Store.get(ctx)
        if (!Gemini.configured(s) || System.currentTimeMillis() - lastRun(s) < WEEK - 6 * 3600_000L) return
        val r = runCatching { run(ctx) }
        r.onSuccess { msg ->
            val n = load(s).size
            if (n > 0) Notifier.notify(ctx, "buy_picks".hashCode(), "🛒 $n buy ideas this week",
                load(s).take(3).joinToString(" · ") { it.name.take(40) }, null, null)
            ActivityLog.add("info", msg)
        }.onFailure { s.setLong(K_TIME, System.currentTimeMillis() - WEEK + 86_400_000); ActivityLog.add("error", "Buy ideas: ${it.message}") }
    }
}
