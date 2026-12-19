package shop.diasplits.lister

import android.content.Context
import javax.mail.search.AndTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.ReceivedDateTerm

/**
 * When Mercari, Depop or Vinted says a package is in transit (the carrier scanned it), tick Shipped on the
 * matching To ship package if you haven't already. Comes from their app notifications and their emails
 * (Mercari and Depop on your main Gmail, Vinted on the second one).
 */
object Transit {
    private val ONLINE = setOf("Mercari", "Depop", "Vinted")

    /** "On its way", "in transit", "shipped"… */
    private val IN_TRANSIT = Regex(
        "in transit|on (?:its|it's|it\u2019s|the) way|\\bshipped\\b|picked up|dropped off|first scan|(?:been|was) scanned|" +
            "accepted by (?:the )?(?:carrier|usps|ups|fedex)|handed (?:in|over|off)|en route|shipping update|tracking update",
        RegexOption.IGNORE_CASE,
    )

    /** Sale emails, reminders and "not shipped yet" nudges also say "ship": not these. */
    private val NOT_YET = Regex(
        "ship (?:it |your |this |the )?by|ready to ship|time to ship|ship (?:it|your|this|now|soon)\\b|please ship|needs? to (?:be )?ship|" +
            "remember|reminder|hasn'?t|has not|haven'?t|not (?:yet )?(?:been )?shipped|shipping label|print (?:your|the) label|" +
            "made a sale|new sale|new order|just sold|offer",
        RegexOption.IGNORE_CASE,
    )

    /** Already arrived: the delivered check handles those. */
    private val ARRIVED = Regex("(?:was|been|is|got) delivered|delivered!|has arrived|package arrived|arrived at|out for delivery", RegexOption.IGNORE_CASE)

    /** Words that show it's about something you sold (not something you bought). */
    private val SELLER = Regex("buyer|you sold|your sale|you shipped|item you sold", RegexOption.IGNORE_CASE)

    fun isTransit(text: String): Boolean =
        IN_TRANSIT.containsMatchIn(text) && !NOT_YET.containsMatchIn(text) && !ARRIVED.containsMatchIn(text)

    /** Online orders on To ship that aren't marked shipped yet (last 30 days). */
    fun waiting(s: Store): List<ShipTask> {
        val cutoff = System.currentTimeMillis() - 30L * 86_400_000
        return Shipping.open(s).filter { it.platform in ONLINE && it.soldAt > cutoff }
    }

    /** Ticks Shipped (and Packed) once, and tells you. */
    fun markShipped(ctx: Context, t: ShipTask, how: String) {
        val s = Store.get(ctx)
        val fresh = Shipping.load(s).firstOrNull { it.soldAt == t.soldAt && it.itemId == t.itemId } ?: return
        if (fresh.shipped) return
        Shipping.update(s, t.soldAt, t.itemId) { it.copy(shipped = true, packed = true) }
        val title = s.get(t.itemId)?.title ?: t.name
        ActivityLog.add("sale", "${t.platform} says it's in transit: ${title.take(50)} \u2014 marked shipped ($how)")
        Notifier.notify(ctx, ("transit" + t.itemId + t.soldAt).hashCode(), "\uD83D\uDE9A Marked shipped",
            "${title.take(60)} (${t.platform} says it's on its way)", null, t.itemId)
    }

    /** Which To ship package a message is about: bundle buyer, item title, tracking code, @buyer, then the body. */
    private fun find(s: Store, w: List<ShipTask>, subject: String, body: String): ShipTask? {
        fun named(t: ShipTask) = s.get(t.itemId)?.title ?: t.name
        // Several sales of the same item (multi-stock): the oldest one is the one you'd ship first.
        fun one(c: List<ShipTask>): ShipTask? = when {
            c.size == 1 -> c[0]
            c.size > 1 && c.map { it.itemId }.distinct().size == 1 -> c.minByOrNull { it.soldAt }
            else -> null
        }
        val title = subject.substringAfter(":", "").trim()
        val text = "$subject $body"
        return (if (title.startsWith("Bundle for", true))
            w.firstOrNull { it.name.startsWith("Bundle") && it.buyer.isNotBlank() && title.contains(it.buyer.substringBefore(" (").trim(), true) }
        else null)
            ?: title.takeIf { it.isNotBlank() }?.let { tt -> one(w.filter { InvoiceMail.similar(tt, named(it)) }) }
            ?: w.firstOrNull { t -> t.place.startsWith("tracking ") && text.contains(t.place.removePrefix("tracking ").trim()) }
            ?: Regex("@([A-Za-z0-9_.\\-]+)").findAll(text).map { it.groupValues[1].lowercase().trimEnd('.') }
                .firstNotNullOfOrNull { h -> w.firstOrNull { it.buyer.lowercase().contains("@$h") } }
            // Vinted: "…on its way to the buyer! Estimated delivery is … for <item>"
            ?: Regex("\\bfor\\s+(.{4,})$").find(text.trim().trimEnd('.', '!'))?.groupValues?.get(1)?.let { tail ->
                fun n(x: String) = x.lowercase().replace(Regex("[^a-z0-9]"), "")
                val k = n(tail).take(30)
                if (k.length < 4) null else one(w.filter { n(named(it)).startsWith(k) || n(it.name).startsWith(k) || n(named(it)).contains(k) })
            }
            ?: one(w.filter { text.isNotBlank() && InvoiceMail.similar(named(it), text.take(3000)) })
    }

    /** An app notification said a package is on its way: find which order. */
    fun fromNotification(ctx: Context, platform: String, text: String, postedAt: Long = System.currentTimeMillis()) {
        if (!isTransit(text)) return
        val s = Store.get(ctx)
        // Only sales from before the notification: when the app restarts, Android hands back old notifications
        // still in the shade, and yesterday's "on its way" must not mark today's sale of the same item shipped.
        val w = waiting(s).filter { it.platform == platform && it.soldAt < postedAt }
        if (w.isEmpty()) return
        val t = find(s, w, "", text) ?: w.singleOrNull()?.takeIf { SELLER.containsMatchIn(text) }
        if (t == null) {
            ActivityLog.add("check", "$platform said a package is in transit, but I couldn't tell which one: ${text.replace(Regex("\\s+"), " ").take(100)}")
            return
        }
        markShipped(ctx, t, "$platform notification")
    }

    /** From the hourly check: read in-transit emails at most once an hour while something is waiting to ship. */
    fun automatic(ctx: Context) {
        val s = Store.get(ctx)
        if (waiting(s).isEmpty() || !InvoiceMail.configured(s)) return
        if (System.currentTimeMillis() - s.long("transit_mail_last", 0) < 60L * 60_000) return
        s.setLong("transit_mail_last", System.currentTimeMillis())
        runCatching { checkEmails(ctx) }.onFailure { ActivityLog.add("error", "In-transit emails: ${it.message}") }
    }

    /** Reads "in transit" / "on its way" emails from the last 2 weeks. */
    fun checkEmails(ctx: Context) {
        val s = Store.get(ctx)
        if (waiting(s).isEmpty() || !InvoiceMail.configured(s)) return
        val now = System.currentTimeMillis()
        val since = java.util.Date(now - 14L * 86_400_000)
        fun read(store: javax.mail.Store, from: String, platform: String) {
            try {
                val folder = InvoiceMail.openAll(store)
                val found = folder.search(AndTerm(FromStringTerm(from), ReceivedDateTerm(ComparisonTerm.GE, since)))
                for (m in found.sortedBy { it.receivedDate }) {
                    val subject = m.subject.orEmpty()
                    if (!isTransit(subject)) continue
                    val got = m.receivedDate?.time ?: now
                    val key = "transit_mail_" + (subject + got).hashCode().toUInt().toString(16)
                    if (s.long(key, 0) > 0) continue
                    // Only packages that sold before this email.
                    val w = waiting(s).filter { it.platform == platform && it.soldAt < got }
                    if (w.isEmpty()) continue
                    val body = runCatching { InvoiceMail.bodyText(m).replace(Regex("<[^>]+>"), " ") }.getOrDefault("")
                    val t = find(s, w, subject, body)
                    if (t != null) {
                        s.setLong(key, now)
                        markShipped(ctx, t, "$platform email")
                    } else if (now - got > 2L * 86_400_000) {
                        // Probably something you bought, not sold. Stop re-reading it after 2 days.
                        s.setLong(key, now)
                        ActivityLog.add("check", "$platform in-transit email \"${subject.take(60)}\" \u2014 couldn't tell which order")
                    }
                }
                folder.close(false)
            } finally { runCatching { store.close() } }
        }
        if (waiting(s).any { it.platform == "Mercari" || it.platform == "Depop" } && s.str(InvoiceMail.K_PASSWORD).isNotBlank()) {
            runCatching { read(InvoiceMail.connect(s), "mercari", "Mercari") }.onFailure { ActivityLog.add("error", "In-transit emails: ${it.message}") }
            runCatching { read(InvoiceMail.connect(s), "depop", "Depop") }
        }
        if (waiting(s).any { it.platform == "Vinted" } && InvoiceMail.configured2(s))
            runCatching { read(InvoiceMail.connect(s.str(InvoiceMail.K_ADDRESS2), s.str(InvoiceMail.K_PASSWORD2)), "vinted", "Vinted") }
                .onFailure { ActivityLog.add("error", "Vinted in-transit emails: ${it.message}") }
    }
}
