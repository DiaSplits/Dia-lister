package shop.diasplits.closet

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Date
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger
import javax.mail.Message
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage

/** Against a real mail server, through a connection that breaks. */
class MailboxTest {
    // This test server only knows whole addresses and one sender at a time; Gmail takes "aliexpress.com" and several.
    private val SHOP = listOf("shop@mail.aliexpress.com")
    private val local = InetAddress.getByName("127.0.0.1")
    private val login = { port: Int -> Mailbox.Login("me@example.com", "pw", "127.0.0.1", port, secure = false) }
    private val week = Date(System.currentTimeMillis() - 7 * 86_400_000L)

    /** Passes everything on, but hangs up in the middle of downloading, [cuts] times. */
    private fun shaky(to: Int, cuts: AtomicInteger): ServerSocket = ServerSocket(0, 20, local).also { s ->
        Thread { while (!s.isClosed) runCatching {
            val a = s.accept(); val b = Socket(local, to); var bodies = 0
            fun close() { runCatching { a.close() }; runCatching { b.close() } }
            Thread { runCatching { val buf = ByteArray(8192); while (true) { val n = b.getInputStream().read(buf); if (n < 0) break; a.getOutputStream().write(buf, 0, n) } }; close() }.start()
            Thread { runCatching { val buf = ByteArray(8192); while (true) {
                val n = a.getInputStream().read(buf); if (n < 0) break
                if ("BODY" in String(buf, 0, n) && ++bodies == 3 && cuts.getAndDecrement() > 0) break
                b.getOutputStream().write(buf, 0, n)
            } }; close() }.start()
        } }.apply { isDaemon = true }.start()
    }

    private fun server(test: (Int) -> Unit) {
        val g = GreenMail(ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAP).apply { serverStartupTimeout = 10_000 }); g.start()
        try {
            val u = g.setUser("me@example.com", "me@example.com", "pw")
            fun send(from: String, subject: String, body: String) = u.deliver(MimeMessage(Session.getInstance(Properties())).apply {
                setFrom(InternetAddress(from)); setRecipient(Message.RecipientType.TO, InternetAddress("me@example.com")); setSubject(subject); sentDate = Date(); setContent(body, "text/html; charset=utf-8"); saveChanges() })
            for (i in 1..6) send("shop@mail.aliexpress.com", "Order $i confirmed", "<p style=\"color: red\">Lucky Star uniform $i</p>")
            send("shop@mail.aliexpress.com", "Big sale today", "<p>ad</p>"); send("friend@example.org", "Your order", "<p>not a shop</p>")
            test(g.imap.port)
        } finally { g.stop() }
    }

    @Test fun listsAndOpensOnlyWhatIsWanted() = server { port ->
        val heads = Mailbox.fetch(login(port), SHOP, week); assertEquals(6, heads.size); assertTrue(heads.all { it.subject.startsWith("Order") && it.from == SHOP[0] })
        val want = heads.take(2); val got = mutableListOf<Mailbox.Letter>()
        Mailbox.fetch(login(port), SHOP, week, want.map { it.id }.toSet()) { got += it }
        assertEquals(want.map { it.subject }, got.map { it.subject }); assertTrue(got.all { "Lucky Star uniform" in it.html && "style" !in it.html })
    }

    @Test fun carriesOnWhenTheConnectionDrops() = server { port ->
        val want = Mailbox.fetch(login(port), SHOP, week).map { it.id }.toSet()
        val cuts = AtomicInteger(2); val s = shaky(port, cuts); val log = mutableListOf<String>(); val got = mutableListOf<Mailbox.Letter>()
        Mailbox.fetch(login(s.localPort), SHOP, week, want, log = { log += it }) { got += it }
        assertEquals((1..6).map { "Order $it confirmed" }, got.map { it.subject }.sorted()); assertTrue(got.all { "Lucky Star" in it.html })
        assertEquals(log.toString(), 2, log.count { "dropped" in it })
        // Trouble with what's in an email isn't a connection problem.
        assertThrows(AppError::class.java) { Mailbox.fetch(login(port), SHOP, week, want) { throw AppError("x") } }
        s.close()
    }

    @Test fun givesUpWithAClearMessage() = server { port ->
        val e = assertThrows(Blocked::class.java) { Mailbox.fetch(login(ServerSocket(0).let { s -> s.localPort.also { s.close() } }), listOf("a.com"), week) }
        assertTrue(e.message!!, "keeps dropping" in e.message!!)
        val bad = assertThrows(Blocked::class.java) { Mailbox.fetch(login(port).copy(password = "nope"), listOf("a.com"), week) }
        assertTrue(bad.message!!, "app password" in bad.message!!)
    }
}
