package shop.diasplits.lister

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Something that sold online and needs packing and shipping. */
data class ShipTask(
    val itemId: String,
    val name: String,
    val platform: String,
    val soldAt: Long,
    val shipBy: Long,
    val box: String,
    val units: Int = 1,
    val packed: Boolean = false,
    val shipped: Boolean = false,
    val reminded: Boolean = false,
    /** Who it's going to, from the sale email — to match the printed label. */
    val buyer: String = "",
    val place: String = "",
    /** Link to the prepaid label from the sale email (a PDF, or a page to print). */
    val labelUrl: String = "",
    /** The other items in the same package (Mercari bundles). */
    val alsoItems: List<String> = emptyList(),
    /** When the platform said it arrived (0 = not yet). */
    val delivered: Long = 0,
) {
    fun toJson(): JSONObject = JSONObject().put("itemId", itemId).put("name", name).put("platform", platform)
        .put("soldAt", soldAt).put("shipBy", shipBy).put("box", box).put("units", units)
        .put("packed", packed).put("shipped", shipped).put("reminded", reminded).put("buyer", buyer).put("place", place).put("labelUrl", labelUrl).put("alsoItems", org.json.JSONArray(alsoItems)).put("delivered", delivered)

    companion object {
        fun fromJson(o: JSONObject) = ShipTask(
            o.optString("itemId"), o.optString("name"), o.optString("platform"), o.optLong("soldAt"), o.optLong("shipBy"),
            o.optString("box"), o.optInt("units", 1), o.optBoolean("packed"), o.optBoolean("shipped"), o.optBoolean("reminded"),
            o.optString("buyer"), o.optString("place"), o.optString("labelUrl"),
            o.optJSONArray("alsoItems")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optLong("delivered"),
        )
    }
}

object Shipping {
    /** Aim to ship within 2 days of the sale. */
    private const val SHIP_WITHIN = 2L * 24 * 3600_000
    const val DEFAULT_BOXES = "10x6x6, 11x7x7, 15x9x9, 12x6x6, 7x7x7, 10x8x6, Bubble mailer"

    private val _tasks = MutableStateFlow<List<ShipTask>>(emptyList())
    val tasks: StateFlow<List<ShipTask>> = _tasks
    private var loaded = false

    fun load(s: Store): List<ShipTask> {
        if (!loaded) {
            _tasks.value = runCatching {
                val a = JSONArray(s.str(K.SHIP_TASKS))
                (0 until a.length()).map { ShipTask.fromJson(a.getJSONObject(it)) }
            }.getOrDefault(emptyList()).map { t ->
                // An older version guessed "Unknown" for Vinted buyers (and a wrong label link): clear it so the email is read again.
                fun bad(x: String) = x.trim().equals("unknown", true) || x.contains("Unknown · Unknown")
                if (bad(t.buyer) || bad(t.place)) t.copy(buyer = "", place = "", labelUrl = if (t.platform == "Vinted") "" else t.labelUrl)
                else if (t.platform == "Vinted" && Regex("^tracking [A-Z0-9]{8,}S$").matches(t.place)) t.copy(place = t.place.dropLast(1)) // read "Shipping" into it
                else if (t.name.startsWith("Bundle (") && t.alsoItems.isEmpty()) {
                    // Bundles made before photos were kept: find the other items from the names.
                    val parts = t.name.substringAfter("): ").split(" + ").map { it.trim() }
                    val others = parts.drop(1).mapNotNull { n -> s.items.value.firstOrNull { it.id != t.itemId && (it.tagName == n || it.title.take(30) == n) }?.id }
                    val first = s.get(t.itemId)
                    t.copy(alsoItems = others, box = if (first != null) suggestBox(s, first, parts.size) else t.box)
                }
                else t
            }
            loaded = true
            // 1.22 marked the Dec 19 Vinted bundle shipped from an old notification (from before the sale): undo once.
            if (s.long("fix_1219_unship", 0) == 0L) {
                s.setLong("fix_1219_unship", System.currentTimeMillis())
                val fixed = _tasks.value.map {
                    if (it.platform == "Vinted" && it.shipped && it.delivered == 0L && it.soldAt in 1797688800000L..1797703200000L) it.copy(shipped = false) else it
                }
                if (fixed != _tasks.value) save(s, fixed)
            }
            val merged = mergeVintedBundles(s, _tasks.value)
            if (merged != _tasks.value) save(s, merged)
        }
        return _tasks.value
    }

    /**
     * Vinted reports each item in a bundle as its own sale, a moment apart. Sales on Vinted that came in
     * within a few minutes of each other are one buyer's bundle: show them as one package, like Mercari bundles.
     */
    private const val BUNDLE_WINDOW = 15L * 60_000
    fun mergeVintedBundles(s: Store, list: List<ShipTask>): List<ShipTask> {
        val singles = list.filter { it.platform == "Vinted" && !it.shipped && it.alsoItems.isEmpty() && !it.name.startsWith("Bundle") }
            .sortedBy { it.soldAt }
        if (singles.size < 2) return list
        val groups = mutableListOf<MutableList<ShipTask>>()
        for (t in singles) {
            val g = groups.lastOrNull()
            if (g != null && t.soldAt - g.last().soldAt <= BUNDLE_WINDOW) g += t else groups += mutableListOf(t)
        }
        var out = list
        for (g in groups.filter { it.size > 1 }) out = bundle(s, out, g)
        return out
    }

    private fun save(s: Store, list: List<ShipTask>) {
        // Keep shipped ones for 2 weeks so you can look back, then drop them.
        val cutoff = System.currentTimeMillis() - 14L * 24 * 3600_000
        val keep = list.filter { !it.shipped || it.soldAt > cutoff }
        _tasks.value = keep
        s.setStr(K.SHIP_TASKS, JSONArray().apply { keep.forEach { put(it.toJson()) } }.toString())
    }

    /** Turns several To ship entries into one bundle package (the first one with a label is kept). */
    private fun bundle(s: Store, list: List<ShipTask>, g: List<ShipTask>): List<ShipTask> {
        val parts = g.flatMap { t -> listOf(t) }
        val main = parts.firstOrNull { it.place.isNotBlank() || it.labelUrl.isNotBlank() } ?: parts.first()
        val others = parts.filter { it !== main }
        val names = (listOf(main) + others).flatMap { t ->
            if (t.name.startsWith("Bundle (")) t.name.substringAfter("): ").split(" + ") else listOf(t.name.take(30))
        }
        val also = (main.alsoItems + others.flatMap { listOf(it.itemId) + it.alsoItems }).distinct()
        val first = s.get(main.itemId)
        val merged = main.copy(
            name = ("Bundle (${names.size}): " + names.joinToString(" + ")).take(120),
            alsoItems = also,
            units = (listOf(main) + others).sumOf { it.units.coerceAtLeast(1) },
            shipBy = (listOf(main) + others).minOf { it.shipBy },
            packed = (listOf(main) + others).all { it.packed },
            box = if (first != null) suggestBox(s, first, names.size) else main.box,
        )
        ActivityLog.add("sale", "${main.platform} bundle: " + names.joinToString(" + ") + " \u2014 one package")
        return list.filterNot { o -> others.any { it.soldAt == o.soldAt && it.itemId == o.itemId } }
            .map { if (it.soldAt == main.soldAt && it.itemId == main.itemId) merged else it }
    }

    /** "⋯ → Bundle with …": you say two packages are going to the same buyer. */
    fun combine(s: Store, a: ShipTask, b: ShipTask) {
        val list = load(s)
        val x = list.firstOrNull { it.soldAt == a.soldAt && it.itemId == a.itemId } ?: return
        val y = list.firstOrNull { it.soldAt == b.soldAt && it.itemId == b.itemId } ?: return
        save(s, bundle(s, list, listOf(x, y)))
    }

    fun boxes(s: Store): List<String> =
        s.str(K.BOXES).ifBlank { DEFAULT_BOXES }.split(",").map { it.trim() }.filter { it.isNotBlank() }

    /** Picks a box from your list based on what the item is. You can always change it on the item. */
    fun suggestBox(s: Store, item: Item, units: Int = 1): String {
        if (item.box.isNotBlank() && units <= 1) return item.box
        val mine = boxes(s)
        fun pick(vararg want: String) = want.firstOrNull { w -> mine.any { it.equals(w, true) } }
            ?: mine.firstOrNull { b -> want.any { b.contains(it, true) } }
        val t = (item.title + " " + item.category + " " + item.tagName).lowercase()
        val small = Regex("keychain|key chain|acrylic|stand|pin\\b|badge|button|charm|strap|sticker|card|photocard|clear file|coaster")
        val big = Regex("1/[4-7]\\b|scale|large|big|jumbo|plush|pop up parade xl|statue|ichiban kuji a prize|last one")
        return when {
            units == 2 -> pick("11x7x7", "15x9x9")
            units >= 3 -> pick("15x9x9", "11x7x7")
            small.containsMatchIn(t) -> pick("Bubble mailer", "7x7x7")
            big.containsMatchIn(t) -> pick("15x9x9", "11x7x7")
            Regex("figure|prize|nendoroid|figma|statue|sofvi|banpresto|taito|sega|furyu|good smile").containsMatchIn(t) -> pick("10x6x6", "11x7x7")
            else -> pick("10x6x6")
        } ?: mine.firstOrNull().orEmpty()
    }

    /** Called when something sells online. */
    fun add(ctx: Context, item: Item, platform: Platform, units: Int) {
        val s = Store.get(ctx)
        val now = System.currentTimeMillis()
        val t = ShipTask(
            itemId = item.id, name = item.tagName.ifBlank { item.title.take(60) }, platform = platform.label,
            soldAt = now, shipBy = now + SHIP_WITHIN, box = suggestBox(s, item, units), units = units,
        )
        save(s, mergeVintedBundles(s, load(s) + t))
    }

    /** A sale of something that isn't a listing in the app (found in a sale email). */
    fun addExternal(s: Store, id: String, name: String, platform: String, buyer: String, place: String, labelUrl: String,
                    alsoItems: List<String> = emptyList(), box: String = "") {
        val now = System.currentTimeMillis()
        save(s, load(s) + ShipTask(
            itemId = id, name = name, platform = platform, soldAt = now, shipBy = now + SHIP_WITHIN,
            box = box.ifBlank { boxes(s).firstOrNull().orEmpty() }, buyer = buyer, place = place, labelUrl = labelUrl, alsoItems = alsoItems,
        ))
    }

    fun update(s: Store, soldAt: Long, itemId: String, f: (ShipTask) -> ShipTask) =
        save(s, load(s).map { if (it.soldAt == soldAt && it.itemId == itemId) f(it) else it })

    fun open(s: Store) = load(s).filter { !it.shipped }

    fun remove(s: Store, soldAt: Long, itemId: String) = save(s, load(s).filterNot { it.soldAt == soldAt && it.itemId == itemId })

    /** Drops the newest not-yet-shipped package for an item. */
    fun removeLatestFor(s: Store, itemId: String) {
        val t = load(s).filter { it.itemId == itemId && !it.shipped }.maxByOrNull { it.soldAt } ?: return
        remove(s, t.soldAt, t.itemId)
    }

    /** Drops the not-yet-shipped package for one particular sale: same item and site, closest to [time] (within a day). */
    fun removeNear(s: Store, itemId: String, platform: String, time: Long) {
        val t = load(s).filter { it.itemId == itemId && it.platform == platform && !it.shipped && kotlin.math.abs(it.soldAt - time) < 24L * 3600_000 }
            .minByOrNull { kotlin.math.abs(it.soldAt - time) } ?: return
        remove(s, t.soldAt, t.itemId)
    }

    /** Reminds you about anything due within a day. Called by the hourly check. */
    fun remind(ctx: Context) {
        val s = Store.get(ctx)
        val now = System.currentTimeMillis()
        val due = load(s).filter { !it.shipped && !it.reminded && it.shipBy - now < 24L * 3600_000 }
        if (due.isEmpty()) return
        Notifier.notify(
            ctx, "ship".hashCode(),
            "📦 ${due.size} order${if (due.size == 1) "" else "s"} to ship today",
            due.take(3).joinToString(", ") { "${it.name} (${it.platform}, ${it.box})" },
            null, null,
        )
        save(s, load(s).map { t -> if (due.any { it.soldAt == t.soldAt && it.itemId == t.itemId }) t.copy(reminded = true) else t })
    }
}
