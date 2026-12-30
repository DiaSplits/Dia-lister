package shop.diasplits.closet

/** Decides from the subjects alone what has to be opened. A year of shopping is a thousand emails, but only a few say what was bought. */
object MailPlan {
    /** [name]: how an Amazon subject names the item, cut off. */
    data class Move(val orderNo: String, val name: String, val stage: Stage)

    /**
     * [open]: AliExpress emails with order details, newest first. [follow]: the other emails of those orders, done once theirs is read.
     * [moves]: what the unopened ones say about delivery. [unsure]: other shops' emails to sort out by subject. [skip]: nothing in them.
     */
    data class Plan(val open: List<Mailbox.Head>, val follow: Map<String, List<String>>, val moves: List<Move>, val ai: List<Mailbox.Head>, val unsure: List<Mailbox.Head>, val skip: List<String>)

    private val AD = Regex("\\d+ ?% ?off|[$€£] ?[\\d.]+ off|coupon|price drop|flash sale|wish ?list|just for you|you may (also )?like|pair with|rate your|leave a review", RegexOption.IGNORE_CASE)
    private val AMAZON_NO = Regex("\\b\\d{3}-\\d{7}-\\d{7}\\b")

    fun make(heads: List<Mailbox.Head>, seen: Set<String>, known: Set<String>): Plan {
        val fresh = heads.filter { it.id !in seen }.sortedByDescending { it.received }
        val open = mutableListOf<Mailbox.Head>(); val follow = HashMap<String, List<String>>(); val moves = mutableListOf<Move>()
        val ai = mutableListOf<Mailbox.Head>(); val unsure = mutableListOf<Mailbox.Head>(); val skip = mutableListOf<String>()

        val (ali, others) = fresh.partition { AliExpress.isFrom(it.from) }
        val read = heads.filter { it.id in seen && AliExpress.isFrom(it.from) }.mapNotNull { h -> AliExpress.orderIn(h.subject)?.takeIf { AliExpress.details(h.subject) } }.toSet()
        for ((order, mails) in ali.groupBy { AliExpress.orderIn(it.subject) }) {
            // Parcel tracking, coupons and ads: the order's own emails say the same or more.
            if (order == null) { skip += mails.map { it.id }; continue }
            val main = if (order in known || order in read) null
                else mails.firstOrNull { AliExpress.stage(it.subject) == Stage.ORDERED } ?: mails.firstOrNull { AliExpress.details(it.subject) } ?: mails.firstOrNull { AliExpress.stage(it.subject) != null }
            val refunds = mails.filter { it != main && Regex("refund", RegexOption.IGNORE_CASE).containsMatchIn(it.subject) }
            val rest = mails.filter { it != main && it !in refunds }
            rest.mapNotNull { if (AliExpress.cancelled(it.subject)) Stage.REFUNDED else AliExpress.stage(it.subject) }.maxOrNull()?.let { moves += Move(order, "", it) }
            ai += refunds
            if (main != null) { open += main; follow[main.id] = rest.map { it.id } } else skip += rest.map { it.id }
        }
        for (m in others) {
            val s = m.subject
            val amazon = Regex("@([\\w-]+\\.)*amazon\\.[a-z.]+", RegexOption.IGNORE_CASE).containsMatchIn(m.from)
            val moved = if (!amazon) null else if (Regex("^delivered", RegexOption.IGNORE_CASE).containsMatchIn(s)) Stage.ARRIVED else if (Regex("^(shipped|out for delivery|arriving|now arriving)|has shipped", RegexOption.IGNORE_CASE).containsMatchIn(s)) Stage.SHIPPED else null
            when {
                AD.containsMatchIn(s) -> skip += m.id
                moved != null -> { moves += Move(AMAZON_NO.find(s)?.value.orEmpty(), Regex("[\"“](.+?)(\\.{3}|…)?[\"”]").find(s)?.groupValues?.get(1).orEmpty(), moved); skip += m.id }
                else -> unsure += m
            }
        }
        return Plan(open.sortedByDescending { it.received }, follow, moves, ai, unsure, skip)
    }

    fun move(c: Closet, moves: List<Move>): Closet = moves.fold(c) { a, m ->
        if (m.orderNo.isNotBlank()) Orders.advance(a, m.orderNo, m.stage) else if (m.name.length >= 8) Orders.advanceNamed(a, "Amazon", m.name, m.stage) else a
    }

    /** Orders that already have their pieces here, or were marked "not cosplay". */
    fun known(c: Closet): Set<String> = (c.purchases.map { it.orderNo } + c.dismissed.mapNotNull { it.split("|").getOrNull(1) }).filter { it.isNotBlank() }.toSet()
}
