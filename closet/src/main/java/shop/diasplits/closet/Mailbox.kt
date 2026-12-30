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
    data class Head(val id: String, val subject: String, val received: Long, val from: String)
    data class Letter(val id: String, val subject: String, val received: Date?, val from: String, val html: String, val plain: String)

    private val ORDERISH = Regex("order|receipt|invoice|payment|paid|purchase|ship|parcel|package|deliver|refund|bought|confirm", RegexOption.IGNORE_CASE)
    private const val TRIES = 5

    /**
     * Blocking. Lists the shops' order emails, and downloads the ones in [want] (newest first), handing each to [take] as it comes.
     * [pause] is called before each new try with the number of drops in a row.
     */
    fun fetch(login: Login, shops: List<String>, since: Date, want: Set<String> = emptySet(), say: (String) -> Unit = {}, log: (String) -> Unit = {}, pause: (Int) -> Unit = {}, take: (Letter) -> Unit = {}): List<Head> {
        val got = HashSet<String>()
        var drops = 0
        while (true) {
            val before = got.size
            try { return once(login, shops, since, want, got, say, log, take) }
            catch (e: Stop) { throw e.why }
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

    /** Keeps trouble in [take] apart from trouble with the connection. */
    private class Stop(val why: Exception) : RuntimeException(why)

    private fun once(login: Login, shops: List<String>, since: Date, want: Set<String>, got: HashSet<String>, say: (String) -> Unit, log: (String) -> Unit, take: (Letter) -> Unit): List<Head> {
        val kind = if (login.secure) "imaps" else "imap"
        val props = Properties().apply {
            put("mail.store.protocol", kind); put("mail.$kind.connectiontimeout", "20000"); put("mail.$kind.timeout", "60000"); put("mail.$kind.writetimeout", "20000")
            put("mail.$kind.fetchsize", "1048576") // whole emails at once, not 16 KB at a time
            if (login.secure) { put("mail.imaps.ssl.enable", "true"); put("mail.imaps.ssl.checkserveridentity", "true") }
        }
        val box = Session.getInstance(props).getStore(kind)
        try {
            box.connect(login.host, login.port, login.user, login.password)
            val folder = runCatching { box.getFolder("[Gmail]/All Mail").also { it.open(Folder.READ_ONLY) } }.getOrElse { box.getFolder("INBOX").also { it.open(Folder.READ_ONLY) } }
            if (got.isEmpty()) say("Looking for order emails…")
            val hits = folder.search(AndTerm(OrTerm(shops.map { FromStringTerm(it) }.toTypedArray()), ReceivedDateTerm(ComparisonTerm.GE, since)))
            // One request for all the subjects and dates instead of one for each email.
            folder.fetch(hits, FetchProfile().apply { add(FetchProfile.Item.ENVELOPE) })
            val orders = hits.filter { ORDERISH.containsMatchIn(it.subject.orEmpty()) }.map { id(it) to it }.distinctBy { it.first }.sortedByDescending { it.second.receivedDate }
            val batch = orders.filter { it.first in want && it.first !in got }
            if (batch.isNotEmpty()) folder.fetch(batch.map { it.second }.toTypedArray(), FetchProfile().apply { add(FetchProfile.Item.CONTENT_INFO) })
            for ((id, m) in batch) {
                say("Reading email ${got.size + 1} of ${want.size}…")
                val letter = try { text(m, "text/html", "").let { h -> Letter(id, m.subject.orEmpty(), m.receivedDate, sender(m), h.replace(STYLE, ""), if (h.isBlank()) text(m, "text/plain", "\n") else "") } }
                    catch (e: Exception) {
                        // A dropped connection is tried again; an email that can't be opened is passed over.
                        if (!folder.isOpen) throw e
                        log("Couldn't open \"${m.subject}\": ${ActivityLog.why(e)}")
                        Letter(id, m.subject.orEmpty(), m.receivedDate, sender(m), "", "")
                    }
                try { take(letter) } catch (e: Exception) { throw Stop(e) }
                got += id
            }
            return orders.map { (id, m) -> Head(id, m.subject.orEmpty(), m.receivedDate?.time ?: 0L, sender(m)) }
        } finally { runCatching { box.close() } }
    }

    /** Most of a shop email's size, and none of its content. */
    private val STYLE = Regex(" style=\"[^\"]*\"")
    private fun sender(m: Message) = m.from?.firstOrNull()?.toString().orEmpty()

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
