package shop.diasplits.closet

import java.io.IOException
import java.util.Date
import java.util.Properties
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Folder
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.MimeMessage
import javax.mail.search.AndTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.OrTerm
import javax.mail.search.ReceivedDateTerm

/**
 * Downloads order emails, then hangs up. Phones cut idle connections (screen off, app in the background, Wi-Fi changing),
 * so nothing slow happens while connected, and a dropped connection picks up where it stopped.
 */
object Mailbox {
    data class Login(val user: String, val password: String, val host: String = "imap.gmail.com", val port: Int = 993, val secure: Boolean = true)
    data class Letter(val id: String, val subject: String, val received: Date?, val from: String, val html: String, val plain: String)
    /** [left] = matching emails beyond the ones downloaded now. */
    data class Found(val letters: List<Letter>, val left: Int)

    private val ORDERISH = Regex("order|receipt|invoice|payment|paid|purchase|ship|parcel|package|deliver|refund|bought|confirm", RegexOption.IGNORE_CASE)
    private const val TRIES = 5

    /** Blocking. [pause] is called before each new try with the number of drops in a row. */
    fun fetch(login: Login, shops: List<String>, since: Date, seen: Set<String>, max: Int, say: (String) -> Unit = {}, log: (String) -> Unit = {}, pause: (Int) -> Unit = {}): Found {
        val got = LinkedHashMap<String, Letter>()
        var drops = 0
        while (true) {
            val before = got.size
            try { return once(login, shops, since, seen, max, got, say, log) }
            catch (e: AuthenticationFailedException) { log("Gmail refused the sign-in: ${ActivityLog.why(e)}"); throw Blocked("Gmail didn't accept the sign-in. Check the address and app password in Settings.") }
            catch (e: Exception) {
                if (e !is IOException && e !is MessagingException && e !is IllegalStateException) throw e
                drops = if (got.size > before) 1 else drops + 1
                log("Gmail connection dropped (try $drops of $TRIES, ${got.size} emails so far): ${ActivityLog.why(e)}")
                if (drops >= TRIES) throw Blocked("The connection to Gmail keeps dropping. Check your internet, keep the closet open, and try again.")
                say("The connection dropped. Trying again…")
                pause(drops)
            }
        }
    }

    private fun once(login: Login, shops: List<String>, since: Date, seen: Set<String>, max: Int, got: LinkedHashMap<String, Letter>, say: (String) -> Unit, log: (String) -> Unit): Found {
        val kind = if (login.secure) "imaps" else "imap"
        val props = Properties().apply {
            put("mail.store.protocol", kind); put("mail.$kind.connectiontimeout", "20000"); put("mail.$kind.timeout", "60000"); put("mail.$kind.writetimeout", "20000")
            if (login.secure) { put("mail.imaps.ssl.enable", "true"); put("mail.imaps.ssl.checkserveridentity", "true") }
        }
        val box = Session.getInstance(props).getStore(kind)
        try {
            box.connect(login.host, login.port, login.user, login.password)
            val folder = runCatching { box.getFolder("[Gmail]/All Mail").also { it.open(Folder.READ_ONLY) } }.getOrElse { box.getFolder("INBOX").also { it.open(Folder.READ_ONLY) } }
            say("Looking for order emails…")
            val hits = folder.search(AndTerm(OrTerm(shops.map { FromStringTerm(it) }.toTypedArray()), ReceivedDateTerm(ComparisonTerm.GE, since)))
            // One request for all the subjects and dates instead of one for each email.
            folder.fetch(hits, FetchProfile().apply { add(FetchProfile.Item.ENVELOPE) })
            val todo = hits.filter { ORDERISH.containsMatchIn(it.subject.orEmpty()) }.sortedBy { it.receivedDate }.map { id(it) to it }.filter { it.first !in seen }.distinctBy { it.first }
            log("Found ${hits.size} shop emails, ${todo.size} new ones about orders")
            val batch = todo.take(max)
            for ((i, x) in batch.withIndex()) {
                val (id, m) = x
                if (id in got) continue
                say("Downloading email ${i + 1} of ${batch.size}…")
                got[id] = try { Letter(id, m.subject.orEmpty(), m.receivedDate, m.from?.firstOrNull()?.toString().orEmpty(), text(m, "text/html", ""), text(m, "text/plain", "\n")) }
                    catch (e: Exception) {
                        // A dropped connection is tried again; an email that can't be opened is passed over.
                        if (!folder.isOpen) throw e
                        log("Couldn't open \"${m.subject}\": ${ActivityLog.why(e)}")
                        Letter(id, m.subject.orEmpty(), null, "", "", "")
                    }
            }
            return Found(batch.mapNotNull { got[it.first] }, todo.size - batch.size)
        } finally { runCatching { box.close() } }
    }

    private fun id(m: Message) = ((m as? MimeMessage)?.messageID ?: (m.subject.orEmpty() + m.receivedDate?.time)).hashCode().toString()

    private fun text(p: Part, type: String, between: String): String = when {
        p.isMimeType(type) -> words(p)
        p.isMimeType("multipart/*") -> (p.content as Multipart).let { mp -> (0 until mp.count).joinToString(between) { text(mp.getBodyPart(it), type, between) } }
        else -> ""
    }

    /** Usually a String already. An unusual character set comes back as raw bytes instead. */
    private fun words(p: Part): String {
        val c = try { p.content } catch (e: java.io.UnsupportedEncodingException) { p.inputStream }
        if (c !is java.io.InputStream) return c.toString()
        val name = runCatching { javax.mail.internet.ContentType(p.contentType).getParameter("charset") }.getOrNull()
        return c.use { it.readBytes() }.toString(runCatching { charset(javax.mail.internet.MimeUtility.javaCharset(name)) }.getOrDefault(Charsets.UTF_8))
    }
}
