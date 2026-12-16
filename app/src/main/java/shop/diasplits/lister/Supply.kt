package shop.diasplits.lister

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** One line of a wholesale order (e.g. 10× Rice Shower fuwa petit). */
data class SupplyLine(
    val key: String,            // orderNo:sku
    val orderNo: String,
    val orderDate: Long,
    val sku: String,
    val name: String,
    val qty: Int,
    val unitCents: Long,
    val release: String = "",   // "2027-03"
    val arrival: String = "",   // "2027-05" (US arrival estimate)
    val dateNote: String = "",  // where the month came from if not the product page
    val series: String = "",
    val srpCents: Long = 0,
    val size: String = "",
    val manufacturer: String = "",
    val image: String = "",
    val looked: Boolean = false, // product page checked
    val status: String = "ordered", // ordered / shipped / arrived
    val arrivedQty: Int = 0,
    val landedCents: Long = 0,  // unit cost incl. its share of tariff + shipping
    val shipment: String = "",
    val itemId: String = "",    // listing made from this line
    /** Where it's from: UNiTY, Maki, Buyee. */
    val source: String = "UNiTY",
    /** For lots (Maki): how many of these you've made listings for so far. */
    val listed: Int = 0,
    /** Tracking number, if known. */
    val tracking: String = "",
) {
    val month: String get() = arrival.ifBlank { release }
    val preorder: Boolean get() = true

    fun toJson(): JSONObject = JSONObject().put("key", key).put("orderNo", orderNo).put("orderDate", orderDate)
        .put("sku", sku).put("name", name).put("qty", qty).put("unitCents", unitCents).put("release", release)
        .put("arrival", arrival).put("dateNote", dateNote).put("series", series).put("srpCents", srpCents)
        .put("size", size).put("manufacturer", manufacturer).put("image", image).put("looked", looked)
        .put("status", status).put("arrivedQty", arrivedQty).put("landedCents", landedCents)
        .put("shipment", shipment).put("itemId", itemId).put("source", source).put("listed", listed).put("tracking", tracking)

    companion object {
        fun fromJson(o: JSONObject) = SupplyLine(
            o.optString("key"), o.optString("orderNo"), o.optLong("orderDate"), o.optString("sku"), o.optString("name"),
            o.optInt("qty"), o.optLong("unitCents"), o.optString("release"), o.optString("arrival"), o.optString("dateNote"),
            o.optString("series"), o.optLong("srpCents"), o.optString("size"), o.optString("manufacturer"), o.optString("image"),
            o.optBoolean("looked"), o.optString("status", "ordered"), o.optInt("arrivedQty"), o.optLong("landedCents"),
            o.optString("shipment"), o.optString("itemId"), o.optString("source", "UNiTY").ifBlank { "UNiTY" }, o.optInt("listed"),
            o.optString("tracking"),
        )
    }
}

/** A shipment invoice from Unity: which lines it held and its tariff + shipping. */
data class SupplyShipment(
    val id: String, val date: Long, val tariffCents: Long, val shippingCents: Long, val tracking: String, val keys: List<String>,
    val label: String = "",
    /** Paid and in your hands. Only then do its items count as arrived. */
    val received: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("date", date).put("tariffCents", tariffCents)
        .put("shippingCents", shippingCents).put("tracking", tracking).put("keys", JSONArray(keys)).put("label", label).put("received", received)
    companion object {
        fun fromJson(o: JSONObject) = SupplyShipment(
            o.optString("id"), o.optLong("date"), o.optLong("tariffCents"), o.optLong("shippingCents"), o.optString("tracking"),
            o.optJSONArray("keys")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optString("label"), o.optBoolean("received", true),
        )
    }
}

/** Wholesale orders on the way. Saved on the phone (and included in backups). */
class SupplyStore private constructor(ctx: Context) {
    private val file = File(ctx.filesDir, "supply.json")
    private val _lines = MutableStateFlow<List<SupplyLine>>(emptyList())
    val lines: StateFlow<List<SupplyLine>> = _lines
    private val _shipments = MutableStateFlow<List<SupplyShipment>>(emptyList())
    val shipments: StateFlow<List<SupplyShipment>> = _shipments

    init {
        runCatching {
            val o = JSONObject(file.readText())
            _lines.value = o.optJSONArray("lines")?.let { a -> (0 until a.length()).map { SupplyLine.fromJson(a.getJSONObject(it)) } } ?: emptyList()
            _shipments.value = o.optJSONArray("shipments")?.let { a -> (0 until a.length()).map { SupplyShipment.fromJson(a.getJSONObject(it)) } } ?: emptyList()
        }
    }

    @Synchronized private fun save() {
        val o = JSONObject()
            .put("lines", JSONArray().apply { _lines.value.forEach { put(it.toJson()) } })
            .put("shipments", JSONArray().apply { _shipments.value.forEach { put(it.toJson()) } })
        val tmp = File(file.parentFile, "supply.json.tmp"); tmp.writeText(o.toString()); tmp.renameTo(file)
    }

    @Synchronized fun upsert(list: List<SupplyLine>) {
        val m = _lines.value.associateBy { it.key }.toMutableMap()
        list.forEach { l ->
            val old = m[l.key]
            // Keep what you've done with a line (arrived, costs, listing) when re-importing.
            m[l.key] = if (old == null) l else old.copy(name = l.name, qty = l.qty, unitCents = l.unitCents)
        }
        _lines.value = m.values.sortedByDescending { it.orderDate }
        save()
    }

    @Synchronized fun update(key: String, f: (SupplyLine) -> SupplyLine) {
        _lines.value = _lines.value.map { if (it.key == key) f(it) else it }; save()
    }

    @Synchronized fun removeWhere(f: (SupplyLine) -> Boolean) { _lines.value = _lines.value.filterNot(f); save() }

    @Synchronized fun updateAll(f: (SupplyLine) -> SupplyLine) { _lines.value = _lines.value.map(f); save() }

    @Synchronized fun addShipment(s: SupplyShipment) { _shipments.value = _shipments.value.filter { it.id != s.id } + s; save() }

    fun orderNos(): Set<String> = _lines.value.map { it.orderNo }.toSet()

    companion object {
        @Volatile private var inst: SupplyStore? = null
        fun get(ctx: Context) = inst ?: synchronized(this) { inst ?: SupplyStore(ctx.applicationContext).also { inst = it } }

        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        /** "March 2027" → "2027-03". With a range ("January 2027 to End of February 2027") takes the [last] or first month. */
        fun parseMonth(text: String, last: Boolean = false): String {
            val found = Regex("(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z.]*\\s*,?\\s*(20\\d\\d)", RegexOption.IGNORE_CASE).findAll(text)
                .map { "%s-%02d".format(it.groupValues[2], MONTHS.indexOf(it.groupValues[1].lowercase().take(3)) + 1) }.toList()
            if (found.isNotEmpty()) return if (last) found.last() else found.first()
            Regex("(\\d{1,2})/(?:\\d{1,2}/)?(20\\d\\d)").find(text)?.let { return "%s-%02d".format(it.groupValues[2], it.groupValues[1].toInt()) }
            return ""
        }

        fun monthLabel(m: String): String = runCatching {
            SimpleDateFormat("MMMM yyyy", Locale.US).format(SimpleDateFormat("yyyy-MM", Locale.US).parse(m)!!)
        }.getOrDefault(m.ifBlank { "Month unknown" })

        fun thisMonth(): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
        fun nextMonth(): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Calendar.getInstance().apply { add(Calendar.MONTH, 1) }.time)

        /** Name without "Pre Order" and the character, used to spot the same release line. */
        private fun lineWords(name: String): List<String> =
            name.lowercase().replace(Regex("\\bpre ?order\\b|\\bre-?release\\b|[^a-z0-9 ]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() }

        /**
         * Same release: barcodes from the same maker's run (first 10 digits match) and names that end the same way,
         * e.g. "Rice Shower fuwa petit Finger Mascot" and "Tokai Teio fuwa petit Finger Mascot".
         */
        fun sameRelease(a: SupplyLine, b: SupplyLine): Boolean {
            if (a.sku.length < 12 || b.sku.length < 12 || a.sku.take(9) != b.sku.take(9)) return false
            if (a.series.isNotBlank() && b.series.isNotBlank() && a.series != b.series) return false
            val wa = lineWords(a.name); val wb = lineWords(b.name)
            var n = 0
            while (n < wa.size && n < wb.size && wa[wa.size - 1 - n] == wb[wb.size - 1 - n]) n++
            return n >= 2
        }

        /** Fills missing months from items in the same release. Returns how many were filled. */
        fun shareMonths(list: List<SupplyLine>): List<SupplyLine> = list.map { l ->
            if (l.month.isNotBlank()) return@map l
            val sib = list.firstOrNull { it !== l && it.month.isNotBlank() && it.dateNote.isBlank() && sameRelease(l, it) }
                ?: return@map l
            l.copy(release = sib.release, arrival = sib.arrival, dateNote = "Same release as ${sib.name.removeSuffix(" Pre Order").take(40)}")
        }
    }
}
