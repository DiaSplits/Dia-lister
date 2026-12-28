package shop.diasplits.lister

import android.content.Context
import java.util.Properties
import javax.mail.Folder
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.search.AndTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.ReceivedDateTerm

/**
 * Reads UNiTY invoice emails straight from your Gmail (read-only, over IMAP with a Gmail app password
 * that stays on this phone), and puts each invoice PDF through the same reader as "Add shipment invoice".
 */
object InvoiceMail {
    const val K_ADDRESS = "gmail_address"
    const val K_PASSWORD = "gmail_app_password" // never backed up (Backup skips anything named password)
    /** A second Gmail (where Vinted emails go). */
    const val K_ADDRESS2 = "gmail2_address"
    const val K_PASSWORD2 = "gmail2_app_password"
    private const val K_SEEN = "gmail_invoices_seen"
    private const val K_LAST = "gmail_invoices_last"

    fun configured(s: Store) = s.str(K_PASSWORD).isNotBlank() || configured2(s)
    fun configured2(s: Store) = s.str(K_PASSWORD2).isNotBlank() && s.str(K_ADDRESS2).isNotBlank()
    fun address(s: Store) = s.str(K_ADDRESS).ifBlank { "dia.splits@gmail.com" }

    private fun pdfs(p: Part, out: MutableList<Pair<String, ByteArray>>) {
        when {
            p.isMimeType("multipart/*") -> { val mp = p.content as Multipart; for (i in 0 until mp.count) pdfs(mp.getBodyPart(i), out) }
            p.isMimeType("application/pdf") || (p.fileName?.endsWith(".pdf", true) == true) ->
                out += (p.fileName ?: "invoice.pdf") to p.inputStream.use { it.readBytes() }
        }
    }

    /** Checks for new UNiTY invoice emails. [days] = how far back to look the first time. */
    fun check(ctx: Context, days: Int = 30): String {
        val s = Store.get(ctx)
        if (s.str(K_PASSWORD).isBlank()) {
            if (configured2(s)) return "Matched ${runCatching { matchSaleEmails(ctx) }.getOrDefault(0)} sale email(s) to To ship."
            throw Exception("Add your Gmail app password in Settings first.")
        }
        val props = Properties().apply {
            put("mail.store.protocol", "imaps"); put("mail.imaps.host", "imap.gmail.com"); put("mail.imaps.port", "993")
            put("mail.imaps.ssl.enable", "true"); put("mail.imaps.connectiontimeout", "20000"); put("mail.imaps.timeout", "60000")
        }
        val store = Session.getInstance(props).getStore("imaps")
        try {
            store.connect("imap.gmail.com", address(s), s.str(K_PASSWORD).replace(" ", ""))
        } catch (e: Exception) {
            throw Exception("Gmail didn't accept the sign-in. Check the app password (and that IMAP is on in Gmail settings).")
        }
        try {
            val folder = runCatching { store.getFolder("[Gmail]/All Mail").also { it.open(Folder.READ_ONLY) } }
                .getOrElse { store.getFolder("INBOX").also { it.open(Folder.READ_ONLY) } }
            val last = s.long(K_LAST, 0)
            val since = java.util.Date(if (last > 0) last - 3L * 86_400_000 else System.currentTimeMillis() - days * 86_400_000L)
            val found = folder.search(AndTerm(FromStringTerm("unityb2b.com"), ReceivedDateTerm(ComparisonTerm.GE, since)))
            val seen = s.str(K_SEEN).split(",").filter { it.isNotBlank() }.toMutableList()
            val results = mutableListOf<String>()
            var read = 0
            for (m in found.sortedBy { it.receivedDate }) {
                val subject = m.subject.orEmpty()
                if (!Regex("invoic", RegexOption.IGNORE_CASE).containsMatchIn(subject)) continue
                val id = (m.getHeader("Message-ID")?.firstOrNull() ?: (subject + m.receivedDate?.time)).hashCode().toString()
                if (id in seen) continue
                val files = mutableListOf<Pair<String, ByteArray>>()
                runCatching { pdfs(m, files) }
                if (files.isEmpty()) { seen += id; continue }
                val day = java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.US).format(m.receivedDate ?: java.util.Date())
                for ((name, bytes) in files) {
                    val r = runCatching { Unity.applyInvoiceBytes(ctx, bytes, "Emailed invoice $day") }
                    results += r.getOrElse { "$name: ${it.message}" }
                }
                seen += id; read++
            }
            s.setStr(K_SEEN, seen.takeLast(300).joinToString(","))
            s.setLong(K_LAST, System.currentTimeMillis())
            folder.close(false)
            val msg = if (read == 0) "No new UNiTY invoice emails." else "Read $read invoice email(s). " + results.joinToString(" ")
            ActivityLog.add("unity", msg)
            if (read > 0) Notifier.notify(ctx, "inv-mail".hashCode(), "🧾 UNiTY invoice read", results.joinToString(" ").take(300), null, null)
            val labels = runCatching { matchSaleEmails(ctx) }.getOrDefault(0)
            return msg + if (labels > 0) " Matched $labels sale email(s) to To ship." else ""
        } finally { runCatching { store.close() } }
    }

    /** From the background check: invoices a few times a day, sale emails whenever something is waiting to ship. */
    fun automatic(ctx: Context) {
        val s = Store.get(ctx)
        if (!configured(s)) return
        val recent = System.currentTimeMillis() - 4L * 86_400_000
        val since = System.currentTimeMillis() - s.long("sale_mail_last", 0)
        val needs = Shipping.open(s).any { it.soldAt > recent && (it.buyer.isBlank() || it.labelUrl.isBlank()) && it.platform != "In person" }
        if ((needs && since > 40L * 60_000) || since > 3L * 3600_000) {
            s.setLong("sale_mail_last", System.currentTimeMillis())
            runCatching { matchSaleEmails(ctx) }.onFailure { ActivityLog.add("error", "Sale emails: ${it.message}") }
        }
        // Shipped orders waiting to arrive: look for "delivered" emails every 2 hours.
        if (Delivery.waiting(s).isNotEmpty() && System.currentTimeMillis() - s.long("delivered_mail_last", 0) > 2L * 3600_000) {
            s.setLong("delivered_mail_last", System.currentTimeMillis())
            runCatching { Delivery.checkEmails(ctx) }.onFailure { ActivityLog.add("error", "Delivered emails: ${it.message}") }
        }
        if (System.currentTimeMillis() - s.long(K_LAST, 0) < 6L * 3600_000) return
        runCatching { check(ctx) }.onFailure { ActivityLog.add("error", "Invoice emails: ${it.message}") }
    }

    internal fun connect(s: Store): javax.mail.Store = connect(address(s), s.str(K_PASSWORD))

    internal fun connect(address: String, password: String): javax.mail.Store {
        val props = Properties().apply {
            put("mail.store.protocol", "imaps"); put("mail.imaps.host", "imap.gmail.com"); put("mail.imaps.port", "993")
            put("mail.imaps.ssl.enable", "true"); put("mail.imaps.connectiontimeout", "20000"); put("mail.imaps.timeout", "60000")
        }
        val store = Session.getInstance(props).getStore("imaps")
        try { store.connect("imap.gmail.com", address, password.replace(" ", "")) }
        catch (e: Exception) { throw Exception("Gmail ($address) didn't accept the sign-in. Check the app password (and that IMAP is on in Gmail settings).") }
        return store
    }

    internal fun bodyText(p: Part): String = when {
        p.isMimeType("text/plain") -> p.content.toString()
        p.isMimeType("multipart/*") -> {
            val mp = p.content as Multipart
            val parts = (0 until mp.count).map { mp.getBodyPart(it) }
            parts.firstOrNull { it.isMimeType("text/plain") }?.let { bodyText(it) }
                ?: parts.joinToString("\n") { bodyText(it) }
        }
        p.isMimeType("text/html") -> android.text.Html.fromHtml(p.content.toString(), android.text.Html.FROM_HTML_MODE_LEGACY).toString()
        else -> ""
    }

    data class SaleMail(val platform: String, val listingId: String, val title: String, val buyer: String, val place: String,
                        val labelUrl: String = "", val labelPdf: ByteArray? = null, val time: Long = 0,
                        /** Other items in the same order (a Depop bundle: one buyer, several items, one label). */
                        val more: List<String> = emptyList())

    private fun link(raw: String, label: String): String =
        Regex(Regex.escape(label) + "\\s*\\(\\s*(https?://[^\\s)]+)", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)
            ?: Regex("href=['\"](https?://[^'\"]+)['\"][^>]*>\\s*" + Regex.escape(label), RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1).orEmpty()

    /** Pulls who it's going to out of a Mercari or Depop "you made a sale" email. */
    fun parseSale(subject: String, from: String, raw: String): SaleMail? {
        val text = raw.replace(Regex("<[^>]+>"), " ").replace("\u00ad", "").replace("\u034f", "")
            .lines().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("(") && !it.startsWith("http") }
        fun after(label: String) = text.indexOfFirst { it.equals(label, true) }.takeIf { it >= 0 }
        return when {
            "mercari" in from -> {
                val title = subject.substringAfter("made a sale:", "").trim()
                val id = Regex("ID:\\s*(m\\d+)").find(raw)?.groupValues?.get(1).orEmpty()
                val i = after("Shipping to") ?: return null
                val user = text.getOrNull(i + 1).orEmpty()
                val place = text.drop(i + 2).take(2).joinToString(" ").replace(Regex(",\\s*"), ", ").trim()
                SaleMail("Mercari", id, title, user, place, link(raw, "Print shipping label"))
            }
            "depop" in from -> {
                val handle = subject.substringAfterLast("@", "").trim()
                val s = after("Sale details")
                val title = s?.let { text.getOrNull(it + 1) }.orEmpty().replace(Regex("\\s*\\$\\s?[\\d.,]+$"), "").removeSuffix("...").removeSuffix("…")
                val i = after("Ship to") ?: return null
                val block = text.drop(i + 1).takeWhile { !it.equals("Buyer info", true) && !it.equals("US", true) }
                val name = block.firstOrNull().orEmpty()
                // Name, street, (street 2), city, "ST zip"
                val stZip = block.lastOrNull().orEmpty()
                val city = block.getOrNull(block.size - 2).orEmpty()
                // A bundle lists every item under "Sale details", each followed by its price: keep the other names too.
                // The list ends at "Ship to" (look only below "Sale details": the top of the email talks about shipping too).
                val end = if (s == null) text.size else text.drop(s + 1)
                    .indexOfFirst { Regex("^(Ship to|Buyer info|Payment details|Item price|Subtotal|What you)", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                    .let { if (it < 0) text.size else s + 1 + it }
                val more = if (s == null || end <= s + 2) emptyList() else text.subList(s + 2, end)
                    .filter { it.length > 10 && !it.startsWith("$") && !Regex("^(size|qty|quantity|x\\s*\\d)", RegexOption.IGNORE_CASE).containsMatchIn(it) &&
                        !Regex("^[\\d.,$ ]+$").matches(it) }
                    .map { it.replace(Regex("\\s*\\$\\s?[\\d.,]+$"), "").removeSuffix("...").removeSuffix("…").trim() }
                    .filter { it.length > 10 && it != title }.distinct()
                SaleMail("Depop", "", title, name + if (handle.isNotBlank()) " (@$handle)" else "", "$city, $stZip".trim(',', ' '),
                    link(raw, "Download shipping label"), more = more)
            }
            else -> null
        }
    }

    internal fun openAll(store: javax.mail.Store): Folder =
        runCatching { store.getFolder("[Gmail]/All Mail").also { it.open(Folder.READ_ONLY) } }
            .getOrElse { store.getFolder("INBOX").also { it.open(Folder.READ_ONLY) } }

    /** Vinted emails: their format varies, so the AI reads them. */
    /**
     * Vinted's label emails: subject "<item> shipping label – use by …", the label PDF attached,
     * and a tracking code in the body. Vinted hides the buyer's name, so the tracking code is shown instead.
     */
    private fun vintedSales(ctx: Context, since: java.util.Date): List<SaleMail> {
        val s = Store.get(ctx)
        if (!configured2(s)) return emptyList()
        val store = connect(s.str(K_ADDRESS2), s.str(K_PASSWORD2))
        val out = mutableListOf<SaleMail>()
        try {
            val folder = openAll(store)
            val found = folder.search(AndTerm(FromStringTerm("vinted"), ReceivedDateTerm(ComparisonTerm.GE, since)))
            for (m in found.sortedByDescending { it.receivedDate }.take(25)) {
                val subject = m.subject.orEmpty()
                // "<item> shipping label – use by …" (drop-off), or another label email (e.g. carrier pickup).
                val title = Regex("^(.+?)\\s+shipping label", RegexOption.IGNORE_CASE).find(subject)?.groupValues?.get(1)?.trim()
                    ?: subject.takeIf { Regex("label", RegexOption.IGNORE_CASE).containsMatchIn(it) }?.trim() ?: continue
                runCatching {
                    val body = bodyText(m).replace(Regex("<[^>]+>"), " ")
                    val item = Regex("Item:\\s*(.+)").find(body)?.groupValues?.get(1)?.trim()?.takeIf { it.length > 3 } ?: title
                    val tracking = Regex("Tracking (?:code|number)[:#]?\\s*([A-Z0-9]{8,}?)(?=Shipping|Package|Transaction|[^A-Z0-9]|$)").find(body)?.groupValues?.get(1).orEmpty()
                    val files = mutableListOf<Pair<String, ByteArray>>(); runCatching { pdfs(m, files) }
                    out += SaleMail("Vinted", "", item, "Vinted buyer", if (tracking.isNotBlank()) "tracking $tracking" else "", "", files.firstOrNull()?.second,
                        m.receivedDate?.time ?: 0L)
                }
            }
            folder.close(false)
        } finally { runCatching { store.close() } }
        ActivityLog.add("check", "Vinted emails: found ${out.size} shipping label(s)")
        return out
    }

    private fun norm(x: String) = x.lowercase().replace(Regex("[^a-z0-9]"), "")

    /** Same item? Same start of the title, or most of the words of one title in the other. */
    internal fun similar(a0: String, b0: String): Boolean {
        if (sameTitle(a0, b0)) return true
        fun words(x: String) = x.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 && it !in setOf("the", "and", "ver", "figure", "size") }.toSet()
        val a = words(a0); val b = words(b0)
        if (a.isEmpty() || b.isEmpty()) return false
        val small = if (a.size <= b.size) a else b; val big = if (small === a) b else a
        return small.size >= 2 && small.count { it in big } >= maxOf(2, (small.size * 0.6).toInt())
    }
    private fun sameTitle(a0: String, b0: String): Boolean {
        val a = norm(a0).take(24); val b = norm(b0)
        // (Both need real text: a blank or very short title would otherwise "match" every email.)
        return a.length >= 10 && b.length >= 10 && (b.contains(a) || a.contains(b.take(24)))
    }

    /**
     * A sale email for something that isn't a listing in the app (posted straight on the marketplace):
     * adds it to To ship with the buyer and label, so nothing gets missed.
     */
    /** One Depop sale from its "you made a sale" email: who bought it and exactly what you'll receive. */
    data class DepopEarning(val handle: String, val title: String, val priceCents: Long, val netCents: Long, val time: Long)

    /** Depop sale emails from the last [days] days, newest first (null if Gmail isn't set up or couldn't be read). */
    fun depopEarnings(ctx: Context, days: Int = 30): List<DepopEarning>? {
        val s = Store.get(ctx)
        if (s.str(K_PASSWORD).isBlank()) return null
        val since = java.util.Date(System.currentTimeMillis() - days * 86_400_000L)
        fun cents(x: String?) = x?.replace(",", "")?.toDoubleOrNull()?.let { Math.round(it * 100) } ?: -1L
        return runCatching {
            val store = connect(s)
            try {
                val folder = openAll(store)
                val found = folder.search(AndTerm(FromStringTerm("depop.com"), ReceivedDateTerm(ComparisonTerm.GE, since)))
                val out = found.filter { Regex("made a sale", RegexOption.IGNORE_CASE).containsMatchIn(it.subject.orEmpty()) }.mapNotNull { m ->
                    runCatching {
                        val raw = bodyText(m)
                        val body = raw.replace(Regex("<[^>]+>"), " ").replace("\u00ad", "").replace("\u034f", "")
                        val sale = parseSale(m.subject.orEmpty(), "depop", raw)
                        val net = cents(Regex("What you.{1,3}ll receive\\s*\\$\\s?([\\d,]+\\.\\d{2})", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1))
                        val price = cents(Regex("Item price\\s*\\$\\s?([\\d,]+\\.\\d{2})", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1))
                        DepopEarning(m.subject.orEmpty().substringAfterLast("@", "").trim().lowercase(), sale?.title.orEmpty(), price, net,
                            m.receivedDate?.time ?: 0L)
                    }.getOrNull()
                }.sortedByDescending { it.time }
                folder.close(false)
                out
            } finally { runCatching { store.close() } }
        }.onFailure { ActivityLog.add("error", "Depop sale emails: ${it.message}") }.getOrNull()
    }

    /** Depop sends its "you made a sale" email (with the label) only once the buyer has paid: remembered for a week. */
    private fun rememberDepopPaid(s: Store, mails: List<SaleMail>) {
        val now = System.currentTimeMillis()
        val a = runCatching { org.json.JSONArray(s.str("depop_paid")) }.getOrDefault(org.json.JSONArray())
        val keep = org.json.JSONArray()
        val have = mutableSetOf<String>()
        for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue
            if (now - o.optLong("at") < 7L * 86_400_000) { keep.put(o); have += o.optString("t") + "|" + o.optString("b") } }
        for (m in mails) if (m.platform == "Depop" && m.title.isNotBlank() && (m.title + "|" + m.buyer) !in have) {
            keep.put(org.json.JSONObject().put("t", m.title).put("b", m.buyer).put("at", now)); have += m.title + "|" + m.buyer }
        s.setStr("depop_paid", keep.toString())
    }

    /** How well an email's (often cut-off) title fits an item: share of its words found in the item's title or first description line. */
    private fun fit(title: String, item: Item): Double {
        fun words(x: String) = x.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }
        val w = words(title.removeSuffix("...").removeSuffix("…")).let { if (it.size > 3) it.dropLast(1) else it } // last word may be cut off
        if (w.size < 2) return 0.0
        val have = (words(item.title) + words(item.description.lineSequence().take(2).joinToString(" "))).toSet()
        return w.count { it in have }.toDouble() / w.size
    }

    /** The one item an email is about, or null if none fits well or two fit equally (e.g. two versions of a figure). */
    private fun itemFor(title: String, items: List<Item>): Item? {
        val scored = items.map { it to fit(title, it) }.filter { it.second >= 0.75 }.sortedByDescending { it.second }
        if (scored.isEmpty()) return null
        // Two items fit about as well (e.g. two versions of the same figure): don't guess.
        if (scored.size > 1 && scored[1].second >= scored[0].second - 0.1) return null
        return scored[0].first
    }

    /** Is there a paid-sale email from Depop for this item in the last week? */
    fun depopPaid(s: Store, item: Item): Boolean {
        val a = runCatching { org.json.JSONArray(s.str("depop_paid")) }.getOrDefault(org.json.JSONArray())
        return (0 until a.length()).any { i -> a.optJSONObject(i)?.optString("t")?.let { itemFor(it, s.items.value)?.id == item.id } == true }
    }

    /**
     * A Depop sale email for something in the app that the app hasn't counted yet (e.g. the Depop listing isn't
     * linked, or the check missed it): the email means it's paid, so mark it sold and put it on To ship.
     */
    private fun markDepopFromEmails(ctx: Context, mails: List<SaleMail>): Int {
        val s = Store.get(ctx)
        val now = System.currentTimeMillis()
        val ledger = Ledger.load(ctx)
        var n = 0
        // Each item of a bundle order is its own sale (same buyer and label); they're joined into one package below.
        val each = mails.flatMap { m -> listOf(m) + m.more.map { t -> m.copy(title = t, more = emptyList()) } }
        for (m in each.filter { it.platform == "Depop" && it.title.isNotBlank() }.distinctBy { it.title + it.buyer }) {
            val name = m.title.take(40)
            // Each sale email is acted on once (so undoing it yourself afterwards sticks).
            // (Emails from Dec 16 on use a new key: 1.10 wrongly marked a repeat sale of a multi-stock item as done.)
            val mailKey = (if (m.time >= 1797397200000L) "depop_sale_" else "depop_mail_") + (m.title + "|" + m.buyer).hashCode().toUInt().toString(16)
            if (s.long(mailKey, 0) > 0) continue
            val item = itemFor(m.title, s.items.value)
            if (item == null) {
                // Depop cuts long names short ("… - Itsuki"), so two listings can fit. Don't lose the sale: put it on
                // To ship with the buyer and label, and let you pick the listing (⋯ → Pick the item that sold).
                val fits = s.items.value.count { fit(m.title, it) >= 0.75 }
                Shipping.addExternal(s, "ext-depop-" + mailKey.substringAfterLast('_'), m.title.take(80), "Depop", m.buyer, m.place, m.labelUrl)
                s.setLong(mailKey, now)
                ActivityLog.add("sale", "Depop sale email \"$name\" (${m.buyer.take(30)}): " +
                    (if (fits > 1) "$fits listings could be this one" else "no listing in the app fits") +
                    " — added to To ship. Tap ⋯ → Pick the item that sold.")
                n++
                continue
            }
            // Is THIS sale (this buyer) already recorded? Listings can have several in stock, so another
            // recent sale of the same item doesn't count — only one to the same buyer, or one recorded
            // around the time of this email that has no buyer of its own yet.
            val handle = Regex("@([A-Za-z0-9_.\\-]+)").find(m.buyer)?.groupValues?.get(1)?.lowercase().orEmpty()
            val tasks = Shipping.load(s).filter { it.itemId == item.id && it.platform == "Depop" }
            val day = 24L * 3600_000
            if (handle.isNotBlank() && tasks.any { it.buyer.lowercase().contains("@$handle") }) {
                ActivityLog.add("check", "Depop sale email \"$name\" (@$handle): already on To ship"); s.setLong(mailKey, now); continue }
            val when0 = if (m.time > 0) m.time else now
            val unnamed = tasks.filter { it.buyer.isBlank() && kotlin.math.abs(it.soldAt - when0) < day }.minByOrNull { kotlin.math.abs(it.soldAt - when0) }
            if (unnamed != null) {
                // That's this sale: give it this buyer and label so the next email doesn't claim it too.
                Shipping.update(s, unnamed.soldAt, unnamed.itemId) { it.copy(buyer = m.buyer.take(60), place = it.place.ifBlank { m.place.take(60) }, labelUrl = it.labelUrl.ifBlank { m.labelUrl }) }
                s.setLong(mailKey, now); continue
            }
            // A Depop sale of this item recorded since this email came (less those that belong to other named buyers):
            // that's this one, just not on To ship any more.
            val since = when0 - 3600_000
            val namedSince = tasks.count { it.buyer.isNotBlank() && it.soldAt >= since }
            val ledgerSince = ledger.count { it.itemId == item.id && it.channel == "Depop" && it.time >= since }
            if (ledgerSince > namedSince) {
                ActivityLog.add("check", "Depop sale email \"$name\" (@$handle): already counted as a sale"); s.setLong(mailKey, now); continue }
            // A paid-sale email beats an earlier undo (unpaid offers never send one).
            s.setLong("undo_${item.id}_DEPOP", 0)
            s.setLong(mailKey, now)
            val msg = runCatching { kotlinx.coroutines.runBlocking { SyncEngine.markSold(ctx, item.id, Platform.DEPOP, "") } }.getOrDefault("")
            s.setLong("depop_qty_" + item.id, -1)
            Shipping.load(s).filter { it.itemId == item.id && it.platform == "Depop" }.maxByOrNull { it.soldAt }?.let { t ->
                Shipping.update(s, t.soldAt, t.itemId) { it.copy(buyer = it.buyer.ifBlank { m.buyer.take(60) }, place = it.place.ifBlank { m.place.take(60) }, labelUrl = it.labelUrl.ifBlank { m.labelUrl }) }
            }
            ActivityLog.add("sale", "Depop sale email: ${item.title.take(50)} — counted as sold. $msg".trim())
            n++
        }
        // Same Depop buyer, several items not shipped yet: one package (one label), like Mercari bundles.
        val open = Shipping.open(s).filter { it.platform == "Depop" && it.buyer.isNotBlank() }
        // Same order = same buyer and same label (a repeat buyer's separate order has its own label).
        open.groupBy { (Regex("@([A-Za-z0-9_.\\-]+)").find(it.buyer)?.groupValues?.get(1)?.lowercase() ?: it.buyer.lowercase()) + "|" + it.labelUrl }
            .values.filter { g -> g.size > 1 && (g.first().labelUrl.isNotBlank() || g.maxOf { it.soldAt } - g.minOf { it.soldAt } < 2 * 3600_000L) }.forEach { g ->
                val sorted = g.sortedBy { it.soldAt }
                var keep = sorted.first()
                for (o in sorted.drop(1)) {
                    Shipping.combine(s, keep, o)
                    keep = Shipping.open(s).firstOrNull { it.itemId == keep.itemId || it.itemId == o.itemId } ?: break
                }
            }
        return n
    }

    private fun addUnknown(ctx: Context, mails: List<SaleMail>): Int {
        val s = Store.get(ctx)
        val all = Shipping.load(s)
        var n = 0
        for (m in mails.distinctBy { it.platform + norm(it.title) + it.buyer }) {
            if (m.title.isBlank()) continue
            val id = "ext-" + (m.platform + (m.listingId.ifBlank { norm(m.title) }) + m.buyer).hashCode().toUInt().toString(16)
            if (all.any { it.itemId == id }) continue
            // Already a To ship entry for it (shipped or not)?
            if (all.any { it.platform == m.platform && (it.buyer.isNotBlank() && it.buyer == m.buyer.take(60) || sameTitle(m.title, s.get(it.itemId)?.title ?: it.name)) }) continue
            // In the app: the sale check handles it (and takes it down elsewhere).
            val inApp = (m.platform == "Depop" && itemFor(m.title, s.items.value) != null) || s.items.value.any { item ->
                (m.listingId.isNotBlank() && item.listing(Platform.MERCARI).listingId.let { it.isNotBlank() && m.listingId.contains(it.removePrefix("m")) }) ||
                    sameTitle(m.title, item.title)
            }
            if (inApp) continue
            val p = Platform.values().firstOrNull { it.label == m.platform }
            Shipping.addExternal(s, id, m.title.take(80), m.platform, m.buyer.take(60), m.place.take(60), m.labelUrl)
            if (m.listingId.isNotBlank()) s.setStr("bundle_id_$id", m.listingId)
            m.labelPdf?.let { pdf -> Shipping.open(s).firstOrNull { it.itemId == id }?.let { t -> Labels.save(ctx, t, pdf) } }
            ActivityLog.add("sale", "Sold on ${p?.label ?: m.platform} (not in the app): ${m.title.take(60)} — added to To ship")
            n++
        }
        if (n > 0) Notifier.notify(ctx, "ext-sale".hashCode(), "📦 $n sale(s) added to To ship", "From your sale emails — these weren't listings in the app.", null, null)
        return n
    }

    /** Reads recent sale emails (Mercari/Depop here, Vinted from your other Gmail) and puts the buyer's name and town on the matching To ship item. */
    fun matchSaleEmails(ctx: Context): Int {
        val s = Store.get(ctx)
        // Two sales of the same item can't share one label: keep it on the older sale and read the newer one again.
        Shipping.load(s).filter { it.place.startsWith("tracking ") }.groupBy { it.platform to it.place }.values
            .filter { it.size > 1 }.forEach { same ->
                same.sortedBy { it.soldAt }.drop(1).filter { !it.shipped }.forEach { t ->
                    Labels.clear(ctx, t)
                    Shipping.update(s, t.soldAt, t.itemId) { it.copy(buyer = "", place = "", labelUrl = "") }
                    ActivityLog.add("check", "${t.platform}: ${t.name.take(40)} had another sale's label (${t.place}) — cleared it to find the right one")
                }
            }
        val waiting = Shipping.open(s).filter { it.buyer.isBlank() || (it.labelUrl.isBlank() && !Labels.fileFor(ctx, it).exists()) }
        // Also look back a few days for sales of things that aren't in the app at all.
        val lookBack = System.currentTimeMillis() - 5L * 86_400_000
        val since = java.util.Date(minOf(lookBack, (waiting.minOfOrNull { it.soldAt } ?: lookBack) - 2L * 86_400_000))
        val mails = mutableListOf<SaleMail>()
        if (s.str(K_PASSWORD).isNotBlank()) {
            val store = connect(s)
            try {
                val folder = openAll(store)
                val terms = javax.mail.search.OrTerm(arrayOf(FromStringTerm("mercari.com"), FromStringTerm("depop.com")))
                val found = folder.search(AndTerm(terms, ReceivedDateTerm(ComparisonTerm.GE, since)))
                mails += found.filter { Regex("made a sale", RegexOption.IGNORE_CASE).containsMatchIn(it.subject.orEmpty()) }
                    .mapNotNull { m -> runCatching { parseSale(m.subject.orEmpty(), m.from?.firstOrNull()?.toString().orEmpty().lowercase(), bodyText(m))
                        ?.copy(time = m.receivedDate?.time ?: 0L) }.getOrNull() }
                folder.close(false)
            } finally { runCatching { store.close() } }
        }
        if (configured2(s) && (waiting.any { it.platform == "Vinted" } || System.currentTimeMillis() - s.long("vinted_mail_last", 0) > 3L * 3600_000)) mails += runCatching {
            s.setLong("vinted_mail_last", System.currentTimeMillis()); vintedSales(ctx, since) }
            .onFailure { ActivityLog.add("error", "Vinted emails: ${it.message}") }.getOrDefault(emptyList())
        var n = 0
        run {
            fun norm(x: String) = x.lowercase().replace(Regex("[^a-z0-9]"), "")
            val used = mutableSetOf<SaleMail>()
            for (t in waiting.sortedBy { it.soldAt }) {
                val item = s.get(t.itemId)
                // A tracking code already on another package belongs to that sale, not this one.
                val taken = Shipping.load(s).filter { !(it.soldAt == t.soldAt && it.itemId == t.itemId) && it.place.startsWith("tracking ") }
                    .map { it.platform to it.place }.toSet()
                val mine = mails.filter { it.platform == t.platform && it !in used && (t.platform to it.place) !in taken }
                    .sortedBy { if (it.time > 0) kotlin.math.abs(it.time - t.soldAt) else Long.MAX_VALUE }
                val hit = mine.firstOrNull { it.listingId.isNotBlank() && item?.listing(Platform.MERCARI)?.listingId?.let { id -> id.isNotBlank() && it.listingId.contains(id.removePrefix("m")) } == true }
                    ?: mine.firstOrNull { m -> similar(m.title, item?.title ?: t.name) || similar(m.title, t.name) }
                    ?: continue
                used += hit
                Shipping.update(s, t.soldAt, t.itemId) {
                    it.copy(buyer = it.buyer.ifBlank { hit.buyer.take(60) }, place = it.place.ifBlank { hit.place.take(60) },
                        labelUrl = if (hit.labelPdf != null) "" else it.labelUrl.ifBlank { hit.labelUrl })
                }
                hit.labelPdf?.let { Labels.save(ctx, t, it) }
                n++
            }
        }
        rememberDepopPaid(s, mails)
        n += runCatching { markDepopFromEmails(ctx, mails) }.onFailure { ActivityLog.add("error", "Depop sale emails: ${it.message}") }.getOrDefault(0)
        n += addUnknown(ctx, mails)
        // Mercari bundles: split into the items they contain (marks them sold in the app).
        n += runCatching { kotlinx.coroutines.runBlocking { Bundles.resolvePending(ctx) } }.getOrDefault(0)
        if (n > 0) ActivityLog.add("info", "Matched $n sale email(s) to To ship (buyer name and town for your labels)")
        return n
    }
}
