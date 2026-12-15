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
    private const val K_SEEN = "gmail_invoices_seen"
    private const val K_LAST = "gmail_invoices_last"

    fun configured(s: Store) = s.str(K_PASSWORD).isNotBlank()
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
        if (!configured(s)) throw Exception("Add your Gmail app password in Settings first.")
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
            return msg
        } finally { runCatching { store.close() } }
    }

    /** From the background check, a few times a day. */
    fun automatic(ctx: Context) {
        val s = Store.get(ctx)
        if (!configured(s) || System.currentTimeMillis() - s.long(K_LAST, 0) < 6L * 3600_000) return
        runCatching { check(ctx) }.onFailure { ActivityLog.add("error", "Invoice emails: ${it.message}") }
    }
}
