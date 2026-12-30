package shop.diasplits.closet.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import shop.diasplits.closet.*

@Composable
fun SellScreen(store: Store, closet: Closet, c: Costume, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val job = rememberJob()
    val pieces = closet.pieces(c.id)
    val sellable = remember(closet) { Resale.included(pieces) }
    var picked by remember { mutableStateOf(sellable.map { it.id }.toSet()) }
    var showCost by rememberSaveable { mutableStateOf(true) }
    var price by rememberSaveable { mutableStateOf(Money.plain(c.askPrice)) }
    val all = picked.size == sellable.size
    // Selling everything: shipping, fabric and makeup count as part of what it cost.
    val chosen = if (all) pieces else sellable.filter { it.id in picked }
    val inSet = sellable.filter { it.id in picked }
    val lines = remember(closet, picked) { Resale.costLines(closet, chosen) }
    val total = lines.sumOf { it.second }
    var title by remember(picked) { mutableStateOf(Resale.title(c, all, inSet)) }
    var desc by remember(picked, showCost) { mutableStateOf(Resale.description(c, inSet, lines, showCost)) }
    val charts = inSet.flatMap { it.charts.take(1) }
    val photos = ((if (all) c.photos else emptyList()) + inSet.flatMap { it.photos }).ifEmpty { c.photos }.distinct()

    fun send() {
        val ask = Money.parse(price) ?: 0L
        job.run("Sending to DiaLister…") {
            val files = photos.map { store.file(it) }.filter { it.exists() }.take(12 - charts.size.coerceAtMost(4) - (if (showCost && total > 0) 1 else 0)).toMutableList()
            // Size charts and the cost record go inside the first eight, because that's all Depop takes.
            charts.take(4).map { store.file(it) }.filter { it.exists() }.forEachIndexed { i, f -> files.add(minOf(files.size, 3 + i), f) }
            // Depop only takes 8 photos, so the cost record goes no later than eighth.
            if (showCost && total > 0) files.add(minOf(files.size, 7), Handoff.costCard(ctx, c.name, lines, costFrom(pieces.filter { it.id in chosen.map { x -> x.id } })))
            val id = Resale.listingId(c, all, inSet)
            val problem = Handoff.send(ctx, Resale.payload(id, title.trim(), desc.trim(), ask, total, c.condition, c.series.ifBlank { c.name }), files)
            if (problem == null) store.update { x -> x.costume(c.id)?.let { x.put(it.copy(askPrice = if (all) ask else it.askPrice, status = if (all) Status.SELLING else it.status)) } ?: x }
            problem
        }
    }

    Page("Sell ${c.name}", onBack) {
        if (sellable.isNotEmpty()) {
            Heading("What's in the sale")
            Column { sellable.forEach { p ->
                Row(Modifier.fillMaxWidth().clickable { picked = if (p.id in picked) picked - p.id else picked + p.id }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(p.id in picked, null, Modifier.padding(12.dp)); Text(p.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                }
            } }
        }
        Heading("Price")
        Text("You paid ${Money.usd(total)}", style = MaterialTheme.typography.titleMedium)
        Field("Asking price ($)", price, number = true) { price = it }
        (Money.parse(price) ?: 0L).takeIf { it > 0 }?.let { ask ->
            Column { Resale.afterFees(ask).forEach { (m, left) ->
                val d = left - total
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) { Hint("After $m's fee", Modifier.weight(1f)); Text("${Money.usd(left)}  (${if (d >= 0) "+" else ""}${Money.usd(d)})", style = MaterialTheme.typography.titleSmall) }
            } }
            Hint("Fees are estimates. In brackets: compared with what you paid.")
        }
        Row(Modifier.fillMaxWidth().clickable { showCost = !showCost }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Show buyers what I paid", style = MaterialTheme.typography.titleMedium); Hint("Adds your costs to the description and a cost record picture. Shop names, order numbers and receipts stay private.") }
            Switch(showCost, { showCost = it })
        }
        Heading("Listing")
        Field("Title", title) { title = it.take(80) }
        Field("Description", desc, lines = 6) { desc = it }
        Hint(if (photos.isEmpty()) "No photos yet. Add some to the costume first, or in DiaLister." else "${photos.size} photo${if (photos.size == 1) "" else "s"}${if (charts.isEmpty()) "" else if (charts.size == 1) " and the size chart" else " and ${charts.size} size charts"} go with it.")
        JobLine(job)
        Button({ send() }, Modifier.fillMaxWidth(), enabled = job.busy == null && title.isNotBlank() && (sellable.isEmpty() || picked.isNotEmpty())) { Text("Send to DiaLister") }
        Hint("DiaLister opens with everything filled in and Vinted, Depop and Mercari ticked. Nothing is posted until you post it there.")
        if (c.status == Status.SELLING) Hint("When it sells, edit the costume, set it to Sold and add the price.")
    }
}

private fun costFrom(p: List<Purchase>): String {
    val d = p.map { it.date }.filter { it > 0 }
    return if (d.isEmpty()) "" else "Bought " + listOf(day(d.min()), day(d.max())).distinct().joinToString(" to ")
}
