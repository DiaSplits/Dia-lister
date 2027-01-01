package shop.diasplits.lister

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** What DiaLister posts to Discord: sales, sold-out alerts, daily recaps, show reports, packing lists. */
object DiscordFeed {
    private fun money(c: Long) = EventStore.money(c)
    private fun on(s: Store, key: String) = s.bool(key, true)

    // ---------------------------------------------------------------- live posts

    /** A market checkout sale, posted in the show's channel. */
    fun sale(ctx: Context, sale: SaleRecord) = Discord.later(ctx, "sale") { s ->
        if (!on(s, K.DISCORD_LIVE)) return@later
        val e = EventStore.get(ctx).event(sale.eventId) ?: return@later
        val items = sale.lines.joinToString(", ") { (if (it.qty > 1) "${it.qty}× " else "") + it.name }
        Discord.post(s, Discord.eventChannel(ctx, e), "💸 **${money(sale.totalCents)}** ${if (sale.method == "cash") "cash" else "card"} · $items")
    }

    /** The last one of something sold: in the show channel if you're at a show, otherwise #dialister. */
    fun soldOut(ctx: Context, item: Item, where: String, removed: List<Platform>, manual: List<Platform>) = Discord.later(ctx, "sold out") { s ->
        val name = item.tagName.ifBlank { item.title }
        val es = EventStore.get(ctx)
        val atShow = item.soldOn == null && es.currentEvent() != null
        if (atShow && !on(s, K.DISCORD_LIVE)) return@later
        if (!atShow && !on(s, K.DISCORD_ONLINE)) return@later
        val text = buildString {
            append("🔴 **Sold out:** $name")
            if (item.soldCount > 1) append(" (sold ${item.soldCount})")
            if (!atShow) append(" · sold $where")
            if (removed.isNotEmpty()) append("\nRemoved from ${removed.joinToString { it.label }}.")
            if (manual.isNotEmpty()) append("\n⚠️ Remove it by hand from **${manual.joinToString { it.label }}**.")
        }
        Discord.post(s, if (atShow) Discord.eventChannel(ctx, es.currentEvent()!!) else Discord.generalChannel(s), text)
    }

    /** An online sale with stock left, in #dialister. */
    fun onlineSale(ctx: Context, item: Item, where: Platform, units: Int) = Discord.later(ctx, "online sale") { s ->
        if (!on(s, K.DISCORD_ONLINE)) return@later
        Discord.post(s, Discord.generalChannel(s),
            "🛒 **Sold on ${where.label}:** ${units}× ${item.tagName.ifBlank { item.title }} · ${item.quantity} left" +
                if (where.isMarketplace && where != Platform.DEPOP && !(where == Platform.VINTED && Marketplaces.VintedPace.paused(ctx))) "\n🔁 Relist it on ${where.label} (tap the alert on your phone)." else "")
    }

    // ---------------------------------------------------------------- daily recap

    private fun dayKey(t: Long) = EventStore.dayKey(t)

    private data class Seller(val name: String, val qty: Int, val cents: Long, val itemId: String?)

    private fun sellers(sales: List<SaleRecord>): List<Seller> =
        sales.flatMap { it.lines }.groupBy { it.itemId ?: it.name }.map { (_, ls) ->
            Seller(ls.first().name, ls.sumOf { it.qty }, ls.sumOf { it.qty * it.priceCents }, ls.first().itemId)
        }.sortedWith(compareByDescending<Seller> { it.qty }.thenByDescending { it.cents })

    /** Stock lines for the AI: what's left of each in-stock item. */
    private fun stockLines(items: List<Item>, limit: Int = 90) = items.filter { !it.sold }.take(limit)
        .joinToString("\n") { "- ${it.tagName.ifBlank { it.title.take(60) }} (${it.category.ifBlank { "?" }}) · ${it.quantity} left · $${it.price}" }

    fun buildRecap(ctx: Context, e: ShowEvent, day: String, withAi: Boolean): String {
        val s = Store.get(ctx)
        val es = EventStore.get(ctx)
        val sales = es.salesFor(e.id).filter { dayKey(it.time) == day }
        if (sales.isEmpty()) return "No sales recorded on $day."
        val cash = sales.filter { it.method == "cash" }.sumOf { it.totalCents }
        val card = sales.filter { it.method != "cash" }.sumOf { it.totalCents }
        val best = sales.groupBy { Calendar.getInstance().apply { timeInMillis = it.time }.get(Calendar.HOUR_OF_DAY) }
            .maxByOrNull { (_, l) -> l.sumOf { it.totalCents } }
        val top = sellers(sales)
        val items = s.items.value
        val soldOut = top.mapNotNull { sl -> items.firstOrNull { it.id == sl.itemId && it.sold } }
        val dayLabel = EventStore.dayLabel(sales.first().time)
        val text = StringBuilder()
        text.append("🌸 **Day recap: ${e.name}, $dayLabel**\n")
        text.append("💵 Cash **${money(cash)}** · 💳 Card **${money(card)}** · Total **${money(cash + card)}**\n")
        text.append("🛍️ ${sales.sumOf { it.itemCount }} items in ${sales.size} sales")
        best?.let { (h, l) -> text.append(" · Best hour: ${hourLabel(h)} (${money(l.sumOf { it.totalCents })})") }
        text.append("\n\n**Top sellers**\n")
        top.take(5).forEachIndexed { i, sl -> text.append("${i + 1}. ${sl.name} ×${sl.qty} (${money(sl.cents)})\n") }
        if (soldOut.isNotEmpty()) text.append("\n🔴 **Sold out today:** ${soldOut.joinToString { it.tagName.ifBlank { it.title.take(40) } }}\n")
        if (withAi && Gemini.configured(s)) {
            runCatching {
                val prompt = """
                    You help a small anime merch seller at a convention. Using today's sales and what's still in stock,
                    write 2-4 short bullet points (one line each) about what's moving and what isn't, grouped by series/character
                    and product type where you can (e.g. "Madoka Magica: sold 9 of 11, nearly gone"). Suggest one practical
                    thing for tomorrow (e.g. move slow items to the front). Plain text bullets starting with "• ". No intro.

                    Sold today (name × qty):
                    ${top.take(40).joinToString("\n") { "- ${it.name} ×${it.qty}" }}

                    Still in stock:
                    ${stockLines(items)}
                """.trimIndent()
                val ai = Gemini.generate(s, JSONArray().put(JSONObject().put("text", prompt)), json = false, maxTokens = 400, lite = true).trim()
                if (ai.isNotBlank()) text.append("\n**What's moving**\n").append(ai).append("\n")
            }
        }
        return text.toString().trim()
    }

    private fun hourLabel(h: Int): String {
        fun f(x: Int) = when { x == 0 -> "12 AM"; x < 12 -> "$x AM"; x == 12 -> "12 PM"; else -> "${x - 12} PM" }
        return "${f(h)}–${f((h + 1) % 24)}"
    }

    fun postRecap(ctx: Context, e: ShowEvent, day: String) {
        val s = Store.get(ctx)
        Discord.post(s, Discord.eventChannel(ctx, e), buildRecap(ctx, e, day, withAi = true))
        markDone(s, K.DISCORD_RECAPPED, "${e.id}:$day")
    }

    // ---------------------------------------------------------------- show report

    fun buildReport(ctx: Context, e: ShowEvent): String {
        val s = Store.get(ctx)
        val es = EventStore.get(ctx)
        val sales = es.salesFor(e.id)
        val cash = sales.filter { it.method == "cash" }.sumOf { it.totalCents }
        val card = sales.filter { it.method != "cash" }.sumOf { it.totalCents }
        val costs = e.expenses.sumOf { it.amountCents }
        val top = sellers(sales)
        val items = s.items.value
        val soldOut = top.mapNotNull { sl -> items.firstOrNull { it.id == sl.itemId && it.sold } }
        val t = StringBuilder()
        t.append("📊 **Show report: ${e.name}**").append(if (e.location.isNotBlank()) " · ${e.location}" else "").append("\n")
        es.dailyTotals(e.id).forEach { d -> t.append("• ${d.day}: ${money(d.totalCents)} (cash ${money(d.cashCents)}, card ${money(d.cardCents)})\n") }
        t.append("\n💰 Sales **${money(cash + card)}** · Costs **${money(costs)}** · Profit **${money(cash + card - costs)}**\n")
        val (cogs, known) = es.goodsCost(sales)
        if (known > 0) t.append("🧾 Paid for items sold ${money(cogs)} ($known of ${sales.sumOf { it.itemCount }} had a cost) · **Real profit ${money(cash + card - costs - cogs)}**\n")
        if (e.expenses.isNotEmpty()) {
            t.append("Costs: " + e.expenses.groupBy { it.category }.map { (c, l) -> "$c ${money(l.sumOf { it.amountCents })}" }.joinToString(" · ") + "\n")
        }
        t.append("🛍️ ${sales.sumOf { it.itemCount }} items in ${sales.size} sales\n")
        t.append("\n**Top 10**\n")
        top.take(10).forEachIndexed { i, sl -> t.append("${i + 1}. ${sl.name} ×${sl.qty} (${money(sl.cents)})\n") }
        if (soldOut.isNotEmpty()) t.append("\n🔴 **Sold out:** ${soldOut.joinToString { it.tagName.ifBlank { it.title.take(40) } }}\n")

        if (Gemini.configured(s)) runCatching {
            val past = es.events.value.filter { it.id != e.id }.take(5).mapNotNull { pe ->
                val ps = es.salesFor(pe.id); if (ps.isEmpty()) null
                else "- ${pe.name}: ${money(ps.sumOf { it.totalCents })}, top: " + sellers(ps).take(8).joinToString("; ") { "${it.name} ×${it.qty}" }
            }
            val prompt = """
                You help a small anime/idol merch seller plan their next convention. From this show's sales, what's left in stock,
                and past shows, write:
                1) "Bring more next time:" 2-4 bullets (series/characters/product types that sold out or sold fast; say why with numbers)
                2) "Bring less:" 1-2 bullets (what barely moved)
                3) "Compared with past shows:" 1-2 bullets (only if past shows are given)
                Keep each bullet to one line, start bullets with "• ". Use the section names exactly. No intro.

                This show: ${e.name}. Total ${money(cash + card)}.
                Sold (name × qty, $):
                ${top.take(50).joinToString("\n") { "- ${it.name} ×${it.qty} ${money(it.cents)}" }}
                Sold out: ${soldOut.joinToString { it.tagName.ifBlank { it.title } }.ifBlank { "none" }}

                Still in stock:
                ${stockLines(items)}

                Past shows:
                ${past.joinToString("\n").ifBlank { "none" }}
            """.trimIndent()
            val ai = Gemini.generate(s, JSONArray().put(JSONObject().put("text", prompt)), json = false, maxTokens = 600, lite = true).trim()
            if (ai.isNotBlank()) t.append("\n🧠 **Plan for next time**\n").append(ai).append("\n")
        }
        return t.toString().trim()
    }

    fun postReport(ctx: Context, e: ShowEvent) {
        val s = Store.get(ctx)
        val text = buildReport(ctx, e)
        val f = File(File(ctx.cacheDir, "exports").apply { mkdirs() }, Discord.slug(e.name) + "-report.csv")
        f.writeText(EventStore.get(ctx).csv(e))
        Discord.postFile(s, Discord.eventChannel(ctx, e), text, f, f.name)
        markDone(s, K.DISCORD_REPORTED, e.id)
    }

    // ---------------------------------------------------------------- packing list

    fun postPackingList(ctx: Context) {
        val s = Store.get(ctx)
        val es = EventStore.get(ctx)
        val items = s.items.value.filter { !it.sold }
        val last = es.events.value.firstOrNull { es.salesFor(it.id).isNotEmpty() }
        val lastSoldOut = last?.let { le ->
            sellers(es.salesFor(le.id)).mapNotNull { sl -> s.items.value.firstOrNull { it.id == sl.itemId && it.sold } }
        }.orEmpty()
        val t = StringBuilder("🧳 **Packing list** · ${items.sumOf { it.quantity }} pieces in stock (${items.size} items)\n")
        var grouped: String? = null
        if (Gemini.configured(s) && items.isNotEmpty()) grouped = runCatching {
            val prompt = """
                Group this anime merch inventory by series (franchise), then list each item with its count.
                Format for Discord: a bold series line with the total pieces, then "  • name ×qty" lines. Biggest series first.
                Put items you can't place under **Other**. No intro.

                ${items.take(150).joinToString("\n") { "- ${it.tagName.ifBlank { it.title.take(60) }} ×${it.quantity}" }}
            """.trimIndent()
            Gemini.generate(s, JSONArray().put(JSONObject().put("text", prompt)), json = false, maxTokens = 1500, lite = true).trim()
        }.getOrNull()
        t.append(grouped ?: items.sortedBy { it.tagName.ifBlank { it.title } }.joinToString("\n") { "• ${it.tagName.ifBlank { it.title.take(60) }} ×${it.quantity}" })
        if (last != null && lastSoldOut.isNotEmpty()) {
            t.append("\n\n🔁 **Sold out at ${last.name}** (restock if you can): ${lastSoldOut.joinToString { it.tagName.ifBlank { it.title.take(40) } }}")
        }
        Discord.post(s, Discord.generalChannel(s), t.toString())
    }

    // ---------------------------------------------------------------- automatic (hourly)

    private fun done(s: Store, key: String) = s.str(key).split(",").filter { it.isNotBlank() }.toSet()
    private fun markDone(s: Store, key: String, v: String) {
        val l = (s.str(key).split(",").filter { it.isNotBlank() } + v).distinct().takeLast(300)
        s.setStr(key, l.joinToString(","))
    }

    /** Fridays (from 9 AM): a summary of the week in #dialister. */
    fun weekly(ctx: Context) {
        val s = Store.get(ctx)
        if (!Discord.configured(s) || !s.bool(K.DISCORD_WEEKLY, true)) return
        val cal = Calendar.getInstance()
        if (cal.get(Calendar.DAY_OF_WEEK) != Calendar.FRIDAY || cal.get(Calendar.HOUR_OF_DAY) < 9) return
        val week = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.WEEK_OF_YEAR)}"
        if (s.str("discord_weekly_done") == week) return
        val since = System.currentTimeMillis() - 7L * 86_400_000
        val sales = Ledger.load(ctx).filter { it.time >= since }
        val t = StringBuilder("🌸 **Weekly summary** · week ending ${EventStore.dayLabel(System.currentTimeMillis())}\n")
        val total = sales.sumOf { it.priceCents * it.units }
        t.append("\n💸 **Sold ${money(total)}** · ${sales.sumOf { it.units }} items\n")
        sales.groupBy { it.channel }.toList().sortedByDescending { (_, l) -> l.sumOf { it.priceCents * it.units } }.forEach { (ch, l) ->
            t.append("• $ch: ${money(l.sumOf { it.priceCents * it.units })} (${l.sumOf { it.units }})\n")
        }
        val top = sales.groupBy { it.title }.toList().sortedByDescending { (_, l) -> l.sumOf { it.units } }.take(5)
        if (top.isNotEmpty()) {
            t.append("\n**Top sellers**\n")
            top.forEachIndexed { i, (title, l) -> t.append("${i + 1}. ${title.take(60)} ×${l.sumOf { it.units }}\n") }
        }
        Revenue.load(ctx).takeIf { it.isNotEmpty() }?.let { m ->
            val pend = m.filter { it.pendingCents > 0 }.sumOf { it.pendingCents }
            val ready = m.filter { it.availableCents > 0 }.sumOf { it.availableCents }
            t.append("\n💰 **Money:** ${money(pend)} on its way · ${money(ready)} ready to withdraw\n")
        }
        val ships = Shipping.open(s)
        if (ships.isNotEmpty()) t.append("📦 **To ship:** ${ships.size} (${ships.take(3).joinToString { it.name.take(30) }})\n")
        val supply = SupplyStore.get(ctx).lines.value.filter { it.status != "arrived" }
        val thisM = SupplyStore.thisMonth(); val nextM = SupplyStore.nextMonth()
        val soon = supply.filter { it.month == thisM || it.month == nextM }
        if (soon.isNotEmpty()) t.append("🚚 **UNiTY arriving soon:** ${soon.sumOf { it.qty }} items (${SupplyStore.monthLabel(thisM)} / ${SupplyStore.monthLabel(nextM)})\n")
        val days = s.str(K.STALE_DAYS).toIntOrNull() ?: 30
        val old = s.items.value.filter { !it.sold && days > 0 && it.ageDays >= days }.sortedByDescending { it.ageDays }
        if (old.isNotEmpty()) {
            t.append("\n🕰️ **Old listings to refresh** (${old.size}):\n")
            old.take(5).forEach { t.append("• ${it.title.take(50)} · ${it.ageDays}d · $${it.price}\n") }
        }
        Discord.post(s, Discord.generalChannel(s), t.toString())
        s.setStr("discord_weekly_done", week)
    }

    /** Posts recaps for finished days and reports for finished shows. Called by the hourly check. */
    fun automatic(ctx: Context) {
        val s = Store.get(ctx)
        if (!Discord.configured(s)) return
        runCatching { weekly(ctx) }
        val es = EventStore.get(ctx)
        val today = EventStore.today()
        val now = System.currentTimeMillis()
        for (e in es.events.value.take(10)) {
            val sales = es.salesFor(e.id)
            if (sales.isEmpty()) continue
            if (on(s, K.DISCORD_RECAP)) {
                val recapped = done(s, K.DISCORD_RECAPPED)
                sales.map { dayKey(it.time) }.distinct().filter { it < today && "${e.id}:$it" !in recapped }
                    .takeLast(3).forEach { d -> runCatching { postRecap(ctx, e, d) } }
            }
            // A show is over once there have been no sales for 36 hours.
            if (on(s, K.DISCORD_REPORT) && e.id !in done(s, K.DISCORD_REPORTED) && now - sales.maxOf { it.time } > 36L * 3600_000) {
                runCatching { postReport(ctx, e) }
            }
        }
    }
}
