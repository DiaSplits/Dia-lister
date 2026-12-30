package shop.diasplits.closet

import org.json.JSONObject
import java.util.UUID

/** Builds the resale listing that DiaLister receives. */
object Resale {
    fun title(c: Costume, all: Boolean, pieces: List<Purchase>): String {
        val who = c.character.ifBlank { c.name }
        val series = c.series.takeIf { it.isNotBlank() && !who.contains(it, true) }
        val what = if (all || pieces.isEmpty()) "Cosplay Costume" + (if (pieces.any { it.kind == Kind.WIG }) " with Wig" else "") else pieces.take(2).joinToString(" & ") { it.kind.label.takeIf { l -> l != "Other" } ?: it.name } + " Cosplay"
        return listOfNotNull(who, series, what, c.size.takeIf { it.isNotBlank() }?.let { "Size $it" }).joinToString(" ").take(80)
    }

    /** Pieces a buyer gets: shipping charges and refunded or not-yet-bought things aren't part of the set. */
    fun included(pieces: List<Purchase>) = pieces.filter { it.counts && it.kind !in listOf(Kind.SHIPPING, Kind.MATERIAL, Kind.MAKEUP) }

    /** Cost lines by kind for the chosen pieces. When the whole costume is sold, shared costs count too. */
    fun costLines(closet: Closet, chosen: List<Purchase>): List<Pair<Kind, Long>> {
        val landed = Costs.landed(closet)
        return chosen.groupBy { it.kind }.map { (k, l) -> k to l.sumOf { landed[it.id]?.cents ?: 0L } }.filter { it.second > 0 }.sortedByDescending { it.second }
    }

    fun description(c: Costume, include: List<Purchase>, lines: List<Pair<Kind, Long>>, showCost: Boolean): String = buildString {
        append(listOf(c.character.ifBlank { c.name }, c.series.takeIf { it.isNotBlank() }?.let { "from $it" }).filterNotNull().joinToString(" ")).append(" cosplay.\n")
        if (include.isNotEmpty()) {
            append("\nIncluded:\n")
            include.forEach { append("• ").append(it.name.ifBlank { it.kind.label }).append(if (it.qty > 1) " (x${it.qty})" else "").append("\n") }
        }
        append("\n")
        if (c.size.isNotBlank()) append("Size: ${c.size}\n")
        include.filter { it.measures.isNotBlank() }.forEach { p ->
            append("${p.name.ifBlank { p.kind.label }}${if (p.size.isNotBlank()) ", size ${p.size}" else ""} (from the maker's size chart):\n")
            p.measures.trim().lines().filter { it.isNotBlank() }.forEach { append("• ${it.trim()}\n") }
        }
        if (c.condition.isNotBlank()) append("Condition: ${c.condition}\n")
        if (c.worn.isNotBlank()) append("Worn: ${c.worn}\n")
        if (showCost && lines.isNotEmpty()) {
            append("\nWhat I paid to put it together:\n")
            lines.forEach { (k, v) -> append("• ${k.label}: ${Money.usd(v)}\n") }
            append("Total: ${Money.usd(lines.sumOf { it.second })}. I keep records of every purchase.\n")
        }
    }.trim()

    /** The same set of pieces always gets the same id, so sending it twice can't make two listings. */
    fun listingId(c: Costume, all: Boolean, pieces: List<Purchase>): String =
        if (all) c.id else UUID.nameUUIDFromBytes((c.id + pieces.map { it.id }.sorted().joinToString()).toByteArray()).toString()

    fun payload(id: String, title: String, description: String, price: Long, cost: Long, condition: String, series: String): JSONObject = JSONObject()
        .put("v", 1).put("id", id).put("title", title).put("description", description).put("price", Money.plain(price)).put("cost", Money.plain(cost))
        .put("condition", condition).put("category", "Cosplay costume").put("searchQuery", title).put("tagName", series)

    /** Roughly what's left after the marketplace's seller fee (the same estimates DiaLister uses). */
    fun afterFees(price: Long): List<Pair<String, Long>> = listOf(
        "Vinted" to price, "Depop" to price - Math.round(price * 0.033) - 45, "Mercari" to price - Math.round(price * 0.10),
    )
}
