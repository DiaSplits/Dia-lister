package shop.diasplits.lister

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONArray
import org.json.JSONObject
import javax.mail.search.AndTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.ReceivedDateTerm

/**
 * Online sales pay out once the package arrives, so when a platform says an order was delivered the app
 * celebrates: a pop-up with a cha-ching and what you made. Delivery comes from the platforms' emails
 * (Mercari "Your package has arrived", Vinted on the second Gmail) and from their app notifications (Depop).
 */
object Delivery {
    /** One delivered order, waiting to be shown in the pop-up. */
    data class Arrived(val platform: String, val title: String, val netCents: Long, val profitCents: Long?, val estimate: Boolean, val itemId: String) {
        fun toJson() = JSONObject().put("p", platform).put("t", title).put("n", netCents).put("pr", profitCents ?: Long.MIN_VALUE)
            .put("e", estimate).put("i", itemId)
        companion object {
            fun from(o: JSONObject) = Arrived(o.optString("p"), o.optString("t"), o.optLong("n", -1),
                o.optLong("pr", Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }, o.optBoolean("e"), o.optString("i"))
        }
    }

    private const val K_QUEUE = "delivered_queue"
    /** Tells an open app to show the pop-up now. */
    val events = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    private val ONLINE = setOf("Mercari", "Depop", "Vinted")

    /** Orders that haven't been delivered yet (last 30 days). */
    fun waiting(s: Store): List<ShipTask> {
        val cutoff = System.currentTimeMillis() - 30L * 86_400_000
        return Shipping.load(s).filter { it.delivered == 0L && it.platform in ONLINE && it.soldAt > cutoff }
    }

    fun queue(s: Store): List<Arrived> = runCatching {
        val a = JSONArray(s.str(K_QUEUE)); (0 until a.length()).map { Arrived.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun dismissFirst(s: Store) {
        val q = queue(s).drop(1)
        s.setStr(K_QUEUE, JSONArray().apply { q.forEach { put(it.toJson()) } }.toString())
    }

    /** What you get from this sale after the platform's fee, and your profit if the item's cost is known. */
    private fun money(ctx: Context, t: ShipTask): Triple<Long, Long?, Boolean> {
        val s = Store.get(ctx)
        val ids = listOf(t.itemId) + t.alsoItems
        val ledger = Ledger.load(ctx)
        var price = 0L; var cost = 0L; var costKnown = true
        for (id in ids) {
            val e = ledger.filter { it.itemId == id && it.channel == t.platform }.minByOrNull { kotlin.math.abs(it.time - t.soldAt) }
            val item = s.get(id)
            val units = e?.units ?: t.units
            val each = e?.priceCents ?: item?.price?.toDoubleOrNull()?.let { Math.round(it * 100) } ?: continue
            price += each * units
            item?.costCents?.let { cost += it * units } ?: run { costKnown = false }
        }
        if (price <= 0) return Triple(-1, null, true)
        val fee = when (t.platform) {
            "Mercari" -> Math.round(price * 0.10)          // 10% selling fee
            "Depop" -> Math.round(price * 0.033) + 45      // payment fee (a little more on buyer-paid shipping)
            else -> 0L                                      // Vinted: the buyer pays the fees
        }
        val net = price - fee
        return Triple(net, if (costKnown) net - cost else null, t.platform == "Depop")
    }

    /** Marks an order delivered (once) and queues the celebration. */
    fun markDelivered(ctx: Context, t: ShipTask, how: String) {
        val s = Store.get(ctx)
        val fresh = Shipping.load(s).firstOrNull { it.soldAt == t.soldAt && it.itemId == t.itemId } ?: return
        if (fresh.delivered != 0L) return
        Shipping.update(s, t.soldAt, t.itemId) { it.copy(delivered = System.currentTimeMillis(), shipped = true) }
        val title = s.get(t.itemId)?.title ?: t.name
        val (net, profit, est) = money(ctx, t)
        val a = Arrived(t.platform, title, net, profit, est, t.itemId)
        val q = queue(s) + a
        s.setStr(K_QUEUE, JSONArray().apply { q.takeLast(20).forEach { put(it.toJson()) } }.toString())
        val made = if (net > 0) " You made ${if (est) "about " else ""}${cents(net)}." else ""
        ActivityLog.add("sale", "${t.platform} order delivered: ${title.take(50)}.$made ($how)")
        Notifier.notify(ctx, ("delivered" + t.itemId + t.soldAt).hashCode(), "📦 ${t.platform} order delivered! Cha-ching!",
            "${title.take(60)}.$made", null, t.itemId)
        events.tryEmit(Unit)
    }

    private fun cents(c: Long) = "$" + String.format(java.util.Locale.US, "%,.2f", c / 100.0)

    private val DELIVERED = Regex("deliver|has arrived|package arrived|was received|order (?:is )?complete", RegexOption.IGNORE_CASE)

    /** An app notification said something was delivered: find which order. */
    fun fromNotification(ctx: Context, platform: String, text: String) {
        if (!DELIVERED.containsMatchIn(text)) return
        val s = Store.get(ctx)
        val w = waiting(s).filter { it.platform == platform }
        if (w.isEmpty()) return
        val handle = Regex("@([A-Za-z0-9_.\\-]+)").find(text)?.groupValues?.get(1)?.lowercase()
        val t = handle?.let { h -> w.firstOrNull { it.buyer.lowercase().contains("@$h") } }
            ?: w.filter { InvoiceMail.similar(text, s.get(it.itemId)?.title ?: it.name) }.singleOrNull()
            ?: w.filter { it.shipped }.singleOrNull()
        if (t == null) { ActivityLog.add("check", "$platform said an order was delivered, but I couldn't tell which one"); return }
        markDelivered(ctx, t, "$platform notification")
    }

    /** Reads "delivered" emails: Mercari on your main Gmail, Vinted on the second one, Depop if it sends any. */
    fun checkEmails(ctx: Context) {
        val s = Store.get(ctx)
        if (waiting(s).isEmpty() || !InvoiceMail.configured(s)) return
        val since = java.util.Date(System.currentTimeMillis() - 21L * 86_400_000)
        fun read(store: javax.mail.Store, from: String) {
            try {
                val folder = InvoiceMail.openAll(store)
                val found = folder.search(AndTerm(FromStringTerm(from), ReceivedDateTerm(ComparisonTerm.GE, since)))
                for (m in found.sortedBy { it.receivedDate }) {
                    val subject = m.subject.orEmpty()
                    if (!DELIVERED.containsMatchIn(subject)) continue
                    val key = "delivered_mail_" + (subject + (m.receivedDate?.time ?: 0)).hashCode().toUInt().toString(16)
                    if (s.long(key, 0) > 0) continue
                    s.setLong(key, System.currentTimeMillis())
                    val platform = when { from.contains("mercari") -> "Mercari"; from.contains("vinted") -> "Vinted"; else -> "Depop" }
                    val w = waiting(s).filter { it.platform == platform }
                    if (w.isEmpty()) continue
                    val title = subject.substringAfter(":", "").trim()
                    val body by lazy { runCatching { InvoiceMail.bodyText(m).replace(Regex("<[^>]+>"), " ") }.getOrDefault("") }
                    fun named(t: ShipTask) = s.get(t.itemId)?.title ?: t.name
                    val t = when {
                        title.startsWith("Bundle for", true) ->
                            w.firstOrNull { it.name.startsWith("Bundle") && it.buyer.isNotBlank() && title.contains(it.buyer.substringBefore(" (").trim(), true) }
                                ?: w.filter { it.name.startsWith("Bundle") }.singleOrNull()
                        title.isNotBlank() -> w.filter { InvoiceMail.similar(title, named(it)) }.singleOrNull()
                        else -> null
                    } ?: w.firstOrNull { t -> t.place.startsWith("tracking ") && body.contains(t.place.removePrefix("tracking ")) }
                        ?: Regex("@([A-Za-z0-9_.\\-]+)").find(body)?.groupValues?.get(1)?.lowercase()?.let { h -> w.firstOrNull { it.buyer.lowercase().contains("@$h") } }
                        ?: w.filter { body.isNotBlank() && InvoiceMail.similar(named(it), body.take(3000)) }.singleOrNull()
                    if (t != null) markDelivered(ctx, t, "$platform email")
                    else ActivityLog.add("check", "$platform delivered email \"${subject.take(60)}\" — couldn't tell which order")
                }
                folder.close(false)
            } finally { runCatching { store.close() } }
        }
        if (waiting(s).any { it.platform == "Mercari" || it.platform == "Depop" } && s.str(InvoiceMail.K_PASSWORD).isNotBlank()) {
            runCatching { read(InvoiceMail.connect(s), "mercari") }.onFailure { ActivityLog.add("error", "Delivered emails: ${it.message}") }
            runCatching { read(InvoiceMail.connect(s), "depop") }
        }
        if (waiting(s).any { it.platform == "Vinted" } && InvoiceMail.configured2(s))
            runCatching { read(InvoiceMail.connect(s.str(InvoiceMail.K_ADDRESS2), s.str(InvoiceMail.K_PASSWORD2)), "vinted") }
                .onFailure { ActivityLog.add("error", "Vinted delivered emails: ${it.message}") }
    }
}
