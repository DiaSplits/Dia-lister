package shop.diasplits.lister

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** A show / convention you sell at. */
data class ShowEvent(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val location: String,
    val createdAt: Long = System.currentTimeMillis(),
    val expenses: List<Expense> = emptyList(),
    /** This show's Discord channel, once created. */
    val discordChannelId: String = "",
    /** Show dates ("yyyy-MM-dd"), optional. Payment app sales on these days count toward this show. */
    val startDay: String = "",
    val endDay: String = "",
) {
    fun covers(day: String): Boolean = startDay.isNotBlank() && day >= startDay && day <= endDay.ifBlank { startDay }
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("location", location).put("createdAt", createdAt)
        .put("expenses", JSONArray().apply { expenses.forEach { put(it.toJson()) } })
        .put("discordChannelId", discordChannelId)
        .put("startDay", startDay).put("endDay", endDay)

    companion object {
        fun fromJson(o: JSONObject) = ShowEvent(
            id = o.getString("id"), name = o.optString("name"), location = o.optString("location"),
            createdAt = o.optLong("createdAt"),
            expenses = o.optJSONArray("expenses")?.let { a -> (0 until a.length()).map { Expense.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
            discordChannelId = o.optString("discordChannelId"),
            startDay = o.optString("startDay"), endDay = o.optString("endDay"),
        )
    }
}

data class Expense(
    val id: String = UUID.randomUUID().toString(),
    val category: String,
    val amountCents: Long,
    val note: String = "",
    val date: Long = System.currentTimeMillis(),
    val receipt: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("category", category).put("amountCents", amountCents)
        .put("note", note).put("date", date).put("receipt", receipt ?: "")

    companion object {
        val CATEGORIES = listOf("Hotel", "Gas", "Tolls", "Table / booth", "Parking", "Food", "Supplies", "Other")
        fun fromJson(o: JSONObject) = Expense(
            o.getString("id"), o.optString("category", "Other"), o.optLong("amountCents"), o.optString("note"),
            o.optLong("date"), o.optString("receipt").ifBlank { null },
        )
    }
}

data class SaleLine(val itemId: String?, val name: String, val qty: Int, val priceCents: Long)

/** One completed checkout. method is "cash" or "card". */
data class SaleRecord(
    val id: String = UUID.randomUUID().toString(),
    val eventId: String?,
    val time: Long = System.currentTimeMillis(),
    val method: String,
    val subtotalCents: Long,
    val taxCents: Long,
    val totalCents: Long,
    val lines: List<SaleLine>,
    val paymentId: String? = null,
) {
    val itemCount get() = lines.sumOf { it.qty }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("eventId", eventId ?: "").put("time", time).put("method", method)
        .put("subtotalCents", subtotalCents).put("taxCents", taxCents).put("totalCents", totalCents)
        .put("paymentId", paymentId ?: "")
        .put("lines", JSONArray().apply {
            lines.forEach { put(JSONObject().put("itemId", it.itemId ?: "").put("name", it.name).put("qty", it.qty).put("priceCents", it.priceCents)) }
        })

    companion object {
        fun fromJson(o: JSONObject) = SaleRecord(
            id = o.getString("id"), eventId = o.optString("eventId").ifBlank { null }, time = o.optLong("time"),
            method = o.optString("method", "card"), subtotalCents = o.optLong("subtotalCents"), taxCents = o.optLong("taxCents"),
            totalCents = o.optLong("totalCents"), paymentId = o.optString("paymentId").ifBlank { null },
            lines = o.optJSONArray("lines")?.let { a ->
                (0 until a.length()).map {
                    val l = a.getJSONObject(it)
                    SaleLine(l.optString("itemId").ifBlank { null }, l.optString("name"), l.optInt("qty", 1), l.optLong("priceCents"))
                }
            } ?: emptyList(),
        )
    }
}

data class DayTotal(val day: String, val dayStart: Long, val cashCents: Long, val cardCents: Long, val items: Int, val sales: Int) {
    val totalCents get() = cashCents + cardCents
}

/** Shows, their expenses, and every checkout sale. Saved on the phone. */
class EventStore private constructor(ctx: Context) {
    private val dir = ctx.filesDir
    private val appCtx = ctx.applicationContext
    private val eventsFile = File(dir, "events.json")
    private val salesFile = File(dir, "sales.json")
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _events = MutableStateFlow(load(eventsFile) { ShowEvent.fromJson(it) })
    val events: StateFlow<List<ShowEvent>> = _events
    private val _sales = MutableStateFlow(load(salesFile) { SaleRecord.fromJson(it) })
    val sales: StateFlow<List<SaleRecord>> = _sales

    private fun <T> load(f: File, parse: (JSONObject) -> T): List<T> = try {
        if (!f.exists()) emptyList() else JSONArray(f.readText()).let { a -> (0 until a.length()).map { parse(a.getJSONObject(it)) } }
    } catch (e: Exception) { emptyList() }

    private fun write(f: File, a: JSONArray) {
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(a.toString())
        if (!tmp.renameTo(f)) { f.writeText(a.toString()); tmp.delete() }
    }

    private fun saveEvents(list: List<ShowEvent>) { _events.value = list; write(eventsFile, JSONArray().apply { list.forEach { put(it.toJson()) } }) }
    private fun saveSales(list: List<SaleRecord>) { _sales.value = list; write(salesFile, JSONArray().apply { list.forEach { put(it.toJson()) } }) }

    fun event(id: String?): ShowEvent? = _events.value.firstOrNull { it.id == id }

    @Synchronized fun upsertEvent(e: ShowEvent) {
        val l = _events.value.toMutableList(); val i = l.indexOfFirst { it.id == e.id }
        if (i >= 0) l[i] = e else l.add(0, e)
        saveEvents(l)
        assignLooseSales()
    }

    @Synchronized fun deleteEvent(id: String) {
        saveEvents(_events.value.filter { it.id != id })
        saveSales(_sales.value.map { if (it.eventId == id) it.copy(eventId = null) else it })
        if (currentEventId() == id) prefs.edit().remove(CUR).remove(CUR_DAY).apply()
    }

    @Synchronized fun addExpense(eventId: String, x: Expense) {
        val e = event(eventId) ?: return
        upsertEvent(e.copy(expenses = (e.expenses.filter { it.id != x.id } + x).sortedBy { it.date }))
    }

    @Synchronized fun deleteExpense(eventId: String, expenseId: String) {
        val e = event(eventId) ?: return
        e.expenses.firstOrNull { it.id == expenseId }?.receipt?.let { runCatching { File(it).delete() } }
        upsertEvent(e.copy(expenses = e.expenses.filter { it.id != expenseId }))
    }

    @Synchronized fun addSale(s: SaleRecord) = saveSales(listOf(s) + _sales.value)
    @Synchronized fun deleteSale(id: String) = saveSales(_sales.value.filter { it.id != id })

    // ---- which event you're selling at today ----
    fun currentEventId(): String? = prefs.getString(CUR, null)
    /** True if you've already picked an event (or "not at an event") today. */
    fun pickedToday(): Boolean = prefs.getString(CUR_DAY, null) == today()
    fun setCurrent(eventId: String?) {
        prefs.edit().putString(CUR, eventId).putString(CUR_DAY, today()).apply()
        // Remember which show you were at each day (for matching Payment app sales later).
        val m = runCatching { JSONObject(prefs.getString(DAYS, "{}")) }.getOrDefault(JSONObject())
        m.put(today(), eventId ?: "none")
        prefs.edit().putString(DAYS, m.toString()).apply()
    }

    /**
     * The show a sale at [time] belongs to: the show you picked that day, else a show whose dates cover that day,
     * else a show you made other sales at that day. Null if none.
     */
    fun eventFor(time: Long): String? {
        val day = dayKey(time)
        val picked = runCatching { JSONObject(prefs.getString(DAYS, "{}")).optString(day) }.getOrDefault("")
        if (picked == "none") return null
        if (picked.isNotBlank() && event(picked) != null) return picked
        _events.value.firstOrNull { it.covers(day) }?.let { return it.id }
        return _sales.value.firstOrNull { it.eventId != null && dayKey(it.time) == day }?.eventId
    }

    fun hasPayment(id: String) = _sales.value.any { it.paymentId == id }

    /** Puts Payment app sales that had no show into the show that matches their date (e.g. after you add show dates). */
    @Synchronized fun assignLooseSales(): Int {
        var n = 0
        val list = _sales.value.map { s ->
            if (s.eventId == null && s.paymentId?.startsWith("pi_") == true) eventFor(s.time)?.let { n++; s.copy(eventId = it) } ?: s else s
        }
        if (n > 0) saveSales(list)
        return n
    }
    fun currentEvent(): ShowEvent? = if (pickedToday()) event(currentEventId()) else null

    fun salesFor(eventId: String) = _sales.value.filter { it.eventId == eventId }.sortedBy { it.time }

    fun dailyTotals(eventId: String): List<DayTotal> =
        salesFor(eventId).groupBy { dayKey(it.time) }.map { (day, list) ->
            DayTotal(
                day = dayLabel(list.first().time), dayStart = list.first().time,
                cashCents = list.filter { it.method == "cash" }.sumOf { it.totalCents },
                cardCents = list.filter { it.method != "cash" }.sumOf { it.totalCents },
                items = list.sumOf { it.itemCount }, sales = list.size,
            )
        }.sortedBy { it.dayStart }

    // ---- export ----
    /** Writes one spreadsheet (CSV) per event and opens the share sheet. */
    fun export(ctx: Context, events: List<ShowEvent>) {
        if (events.isEmpty()) return
        val out = File(ctx.cacheDir, "exports").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val uris = ArrayList<Uri>()
        events.forEach { e ->
            val f = File(out, safeName("${e.name} ${dayKey(e.createdAt)}") + ".csv")
            f.writeText(csv(e))
            uris += FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        }
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        i.type = "text/csv"
        i.putExtra(Intent.EXTRA_SUBJECT, if (events.size == 1) "Sales report: ${events[0].name}" else "Show sales reports")
        i.clipData = ClipData.newUri(ctx.contentResolver, "reports", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, "Export sales report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** What you paid for the items sold (only items with a cost filled in). Returns cents and how many units had a cost. */
    fun goodsCost(sales: List<SaleRecord>): Pair<Long, Int> {
        val items = Store.get(appCtx).items.value.associateBy { it.id }
        var cents = 0L; var known = 0
        for (l in sales.flatMap { it.lines }) {
            val c = l.itemId?.let { items[it]?.costCents } ?: continue
            cents += c * l.qty; known += l.qty
        }
        return cents to known
    }

    fun csv(e: ShowEvent): String {
        val sales = salesFor(e.id)
        val days = dailyTotals(e.id)
        val cash = sales.filter { it.method == "cash" }.sumOf { it.totalCents }
        val card = sales.filter { it.method != "cash" }.sumOf { it.totalCents }
        val tax = sales.sumOf { it.taxCents }
        val exp = e.expenses.sumOf { it.amountCents }
        val sb = StringBuilder()
        fun row(vararg v: Any?) { sb.append(v.joinToString(",") { q(it?.toString() ?: "") }).append("\n") }
        row("Event", e.name); row("Location", e.location)
        if (days.isNotEmpty()) row("Dates", days.first().day + if (days.size > 1) " to " + days.last().day else "")
        row()
        row("SUMMARY"); row("Cash sales", m(cash)); row("Card sales", m(card)); row("Total sales", m(cash + card))
        row("Sales tax collected", m(tax)); row("Items sold", sales.sumOf { it.itemCount }); row("Expenses", m(exp))
        row("Profit (sales - expenses)", m(cash + card - exp))
        val (cogs, known) = goodsCost(sales)
        if (known > 0) {
            row("What you paid for items sold", m(cogs), "($known of ${sales.sumOf { it.itemCount }} items had a cost)")
            row("Profit after item costs", m(cash + card - exp - cogs))
        }
        row()
        row("SALES BY DAY"); row("Day", "Cash", "Card", "Total", "Sales", "Items")
        days.forEach { row(it.day, m(it.cashCents), m(it.cardCents), m(it.totalCents), it.sales, it.items) }
        row()
        row("EXPENSES"); row("Date", "Category", "Amount", "Note")
        e.expenses.forEach { row(dayLabel(it.date), it.category, m(it.amountCents), it.note) }
        row()
        row("EVERY SALE"); row("Date", "Time", "Method", "Item", "Qty", "Price each", "Sale subtotal", "Sale tax", "Sale total")
        sales.forEach { s ->
            s.lines.forEachIndexed { k, l ->
                row(
                    dayLabel(s.time), timeLabel(s.time), if (s.method == "cash") "Cash" else "Card", l.name, l.qty, m(l.priceCents),
                    if (k == 0) m(s.subtotalCents) else "", if (k == 0) m(s.taxCents) else "", if (k == 0) m(s.totalCents) else "",
                )
            }
        }
        return sb.toString()
    }

    companion object {
        private const val CUR = "current_event"
        private const val CUR_DAY = "current_event_day"
        private const val DAYS = "event_by_day"
        @Volatile private var inst: EventStore? = null
        fun get(ctx: Context): EventStore = inst ?: synchronized(this) { inst ?: EventStore(ctx.applicationContext).also { inst = it } }

        fun today() = dayKey(System.currentTimeMillis())
        fun dayKey(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))
        fun dayLabel(t: Long): String = SimpleDateFormat("EEE, MMM d, yyyy", Locale.US).format(Date(t))
        fun timeLabel(t: Long): String = SimpleDateFormat("h:mm a", Locale.US).format(Date(t))
        fun m(c: Long) = "%.2f".format(c / 100.0)
        fun money(c: Long) = "$" + "%,.2f".format(c / 100.0)
        private fun q(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
        private fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifBlank { "event" }.take(60)
    }
}
