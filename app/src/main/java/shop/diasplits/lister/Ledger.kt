package shop.diasplits.lister

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One sale of one listing (any channel), kept for insights. */
data class LedgerEntry(
    val itemId: String,
    val title: String,
    val channel: String,   // Market, Website, Mercari, Depop, Vinted
    val units: Int,
    val priceCents: Long,  // each
    val time: Long,
    val listedAt: Long,
) {
    fun toJson(): JSONObject = JSONObject().put("i", itemId).put("t", title).put("c", channel).put("u", units)
        .put("p", priceCents).put("at", time).put("l", listedAt)
    companion object {
        fun fromJson(o: JSONObject) = LedgerEntry(o.optString("i"), o.optString("t"), o.optString("c"), o.optInt("u", 1),
            o.optLong("p"), o.optLong("at"), o.optLong("l"))
    }
}

/** Every sale, for the insights page and the weekly summary. Fills in from your past sales the first time. */
object Ledger {
    private val _entries = MutableStateFlow<List<LedgerEntry>>(emptyList())
    val entries: StateFlow<List<LedgerEntry>> = _entries
    private var file: File? = null

    @Synchronized fun load(ctx: Context): List<LedgerEntry> {
        if (file == null) {
            val f = File(ctx.applicationContext.filesDir, "ledger.json"); file = f
            if (f.exists()) {
                _entries.value = runCatching { JSONArray(f.readText()).let { a -> (0 until a.length()).map { LedgerEntry.fromJson(a.getJSONObject(it)) } } }.getOrDefault(emptyList())
            } else backfill(ctx)
        }
        return _entries.value
    }

    private fun save() = runCatching { file?.writeText(JSONArray().apply { _entries.value.forEach { put(it.toJson()) } }.toString()) }

    @Synchronized fun add(ctx: Context, e: LedgerEntry) { load(ctx); _entries.value = _entries.value + e; save() }

    /** Fixes what the most recent sale of an item actually sold for (an accepted offer). */
    @Synchronized fun setLatestPrice(ctx: Context, itemId: String, eachCents: Long): Boolean {
        val last = load(ctx).filter { it.itemId == itemId }.maxByOrNull { it.time } ?: return false
        _entries.value = _entries.value.map { if (it === last) it.copy(priceCents = eachCents) else it }; save(); return true
    }

    /** Takes back the most recent sale of an item (e.g. an offer that was never paid). */
    @Synchronized fun removeLatest(ctx: Context, itemId: String): LedgerEntry? {
        val last = load(ctx).filter { it.itemId == itemId }.maxByOrNull { it.time } ?: return null
        _entries.value = _entries.value - last; save(); return last
    }

    /** Takes back one particular sale of an item: the one on [channel] closest to [time]. */
    @Synchronized fun removeNear(ctx: Context, itemId: String, channel: String, time: Long): LedgerEntry? {
        val hit = load(ctx).filter { it.itemId == itemId && it.channel == channel }.minByOrNull { kotlin.math.abs(it.time - time) } ?: return null
        _entries.value = _entries.value - hit; save(); return hit
    }

    /** First run: market sales from your shows, plus the last online sale of each sold listing. */
    private fun backfill(ctx: Context) {
        val items = Store.get(ctx).items.value.associateBy { it.id }
        val out = mutableListOf<LedgerEntry>()
        for (s in EventStore.get(ctx).sales.value) for (l in s.lines) {
            val it0 = l.itemId?.let { items[it] }
            out += LedgerEntry(l.itemId.orEmpty(), it0?.title ?: l.name, "Market", l.qty, l.priceCents, s.time, it0?.createdAt ?: 0)
        }
        for (i in items.values) if (i.soldOn != null && i.soldAt > 0) {
            out += LedgerEntry(i.id, i.title, i.soldOn.label, 1, Math.round((i.price.toDoubleOrNull() ?: 0.0) * 100), i.soldAt, i.createdAt)
        }
        _entries.value = out.sortedBy { it.time }
        save()
    }

    // ---- series (anime / franchise), worked out by AI once per title ----

    fun seriesMap(s: Store): JSONObject = runCatching { JSONObject(s.str("series_map")) }.getOrDefault(JSONObject())

    fun seriesOf(s: Store, title: String): String = seriesMap(s).optString(title.take(120)).ifBlank { "Other" }

    /** Sorts titles into series with the Lite AI model, 60 at a time. Returns how many were sorted. */
    fun classify(ctx: Context): Int {
        val s = Store.get(ctx)
        if (!Gemini.configured(s)) return 0
        val map = seriesMap(s)
        val titles = (load(ctx).map { it.title } + s.items.value.map { it.title }).map { it.take(120) }.distinct().filter { !map.has(it) }
        var n = 0
        for (chunk in titles.chunked(60)) {
            val prompt = """
                For each anime / game / idol merchandise title, give the franchise or series it belongs to, using its common
                English name (e.g. "Puella Magi Madoka Magica", "Hatsune Miku", "Love Live!", "Super Sonico", "NIKKE", "Uma Musume").
                Clothing or non-anime goods: "Fashion & other". Reply with ONLY a JSON array of strings, same order and length.

                ${chunk.mapIndexed { i, t -> "$i. $t" }.joinToString("\n")}
            """.trimIndent()
            val out = runCatching { Gemini.generate(s, JSONArray().put(JSONObject().put("text", prompt)), json = true, maxTokens = 40 * chunk.size + 200, lite = true) }.getOrNull() ?: break
            val arr = runCatching { JSONArray(out.substring(out.indexOf('['), out.lastIndexOf(']') + 1)) }.getOrNull() ?: continue
            chunk.forEachIndexed { i, t -> arr.optString(i).takeIf { it.isNotBlank() }?.let { map.put(t, it.take(60)); n++ } }
            s.setStr("series_map", map.toString())
        }
        return n
    }
}
