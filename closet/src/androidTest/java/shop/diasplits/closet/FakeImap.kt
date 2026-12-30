package shop.diasplits.closet

import java.net.InetAddress
import java.net.ServerSocket

/** Just enough of a mail server for one scan: any sign-in works, every search finds everything. */
class FakeImap(private val mails: List<Mail>) {
    data class Mail(val subject: String, val from: String, val html: String)
    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    val port get() = server.localPort
    /** Bodies handed out, by subject. */
    val opened: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    fun close() = server.close()

    private fun numbers(s: String) = s.split(",").flatMap { r -> r.split(":").map { it.toInt() }.let { it.first()..it.last() } }

    init {
        Thread { while (!server.isClosed) runCatching { val s = server.accept(); Thread { runCatching { s.use {
            val r = s.getInputStream().bufferedReader(); val o = s.getOutputStream()
            fun say(t: String) = o.write((t + "\r\n").toByteArray())
            say("* OK ready"); o.flush()
            while (true) {
                val line = r.readLine() ?: break; val tag = line.substringBefore(" "); val cmd = line.substringAfter(" ").uppercase()
                when {
                    cmd.startsWith("CAPABILITY") -> say("* CAPABILITY IMAP4rev1")
                    cmd.startsWith("EXAMINE") -> { say("* ${mails.size} EXISTS"); say("* 0 RECENT"); say("* FLAGS ()"); say("* OK [UIDVALIDITY 1] ok") }
                    cmd.startsWith("SEARCH") -> say("* SEARCH " + mails.indices.joinToString(" ") { "${it + 1}" })
                    cmd.startsWith("FETCH") -> for (n in numbers(cmd.split(" ")[1])) {
                        val m = mails[n - 1]; val body = m.html.toByteArray(); val (name, host) = m.from.split("@"); val a = "((NIL NIL \"$name\" \"$host\"))"
                        val day = "%02d-Dec-2026 10:%02d:00 +0000".format(1 + n / 60, n % 60)
                        val parts = mutableListOf<String>()
                        if ("ENVELOPE" in cmd) parts += "ENVELOPE (\"Tue, 01 Dec 2026 10:00:00 +0000\" \"${m.subject.replace("\"", "\\\"")}\" $a $a $a $a NIL NIL NIL \"<m$n@example.com>\")"
                        if ("INTERNALDATE" in cmd) parts += "INTERNALDATE \"$day\""
                        if ("RFC822.SIZE" in cmd) parts += "RFC822.SIZE ${body.size}"
                        if ("BODYSTRUCTURE" in cmd) parts += "BODYSTRUCTURE (\"TEXT\" \"HTML\" (\"CHARSET\" \"utf-8\") NIL NIL \"8BIT\" ${body.size} 10 NIL NIL NIL)"
                        if ("BODY[" in cmd || "BODY.PEEK[" in cmd) {
                            opened += m.subject
                            val at = Regex("<(\\d+)\\.(\\d+)>").find(cmd); val from = at?.groupValues?.get(1)?.toInt() ?: 0
                            val part = if (at == null) body else body.copyOfRange(minOf(from, body.size), minOf(from + at.groupValues[2].toInt(), body.size))
                            o.write(("* $n FETCH (BODY[TEXT]" + (if (at == null) "" else "<$from>") + " {${part.size}}\r\n").toByteArray()); o.write(part); say(")")
                        } else say("* $n FETCH (${parts.joinToString(" ")})")
                    }
                }
                if (cmd.startsWith("LOGOUT")) { say("* BYE bye"); say("$tag OK done"); o.flush(); break }
                say("$tag OK ${if (cmd.startsWith("EXAMINE")) "[READ-ONLY] " else ""}done"); o.flush()
            }
        } } }.start() } }.start()
    }
}
