package shop.diasplits.closet.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import shop.diasplits.closet.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PurchaseScreen(store: Store, closet: Closet, id: String, draft: Purchase?, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val old = closet.purchase(id)
    val start = remember { old ?: draft ?: Purchase(id = id) }
    var p by remember { mutableStateOf(start) }
    var price by remember { mutableStateOf(Money.plain(start.price)) }
    var ship by remember { mutableStateOf(Money.plain(start.shipping)) }
    var fees by remember { mutableStateOf(Money.plain(start.fees)) }
    var rate by remember { mutableStateOf(if (start.rate > 0) start.rate.toString() else "") }
    var qty by remember { mutableStateOf(start.qty.toString()) }
    var ask by remember { mutableStateOf<String?>(null) }
    val job = rememberJob()
    var grab by remember { mutableStateOf(false) }
    fun now() = p.copy(price = Money.parse(price) ?: 0L, shipping = Money.parse(ship) ?: 0L, fees = Money.parse(fees) ?: 0L,
        rate = rate.replace(",", ".").toDoubleOrNull() ?: 0.0, qty = qty.toIntOrNull()?.coerceAtLeast(1) ?: 1)
    fun save() {
        val n = now().copy(name = p.name.trim(), store = p.store.trim(), orderNo = p.orderNo.trim(), url = p.url.trim(), currency = p.currency.trim().uppercase().ifBlank { "USD" }, flag = "")
        if (n.name.isBlank()) { job.note = "Give it a name first."; return }
        runCatching { store.update { it.put(n) } }.onFailure { job.note = it.message; return }
        if (n.currency != "USD" && n.rate <= 0) Thread { runCatching { Rates.fill(store) } }.start()
        onBack()
    }
    val back = { if (now() != start) ask = "leave" else onBack() }
    BackHandler { back() }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { us ->
        if (us.isNotEmpty()) job.run("Saving receipt…") { val n = us.map { Media.addReceipt(store, Media.read(ctx, it)) }; p = p.copy(receipts = p.receipts + n); null }
    }
    Page(if (old == null) "New purchase" else "Purchase", back, actions = { TextButton({ save() }) { Text("Save") } }) {
        JobLine(job)
        if (p.flag.isNotBlank()) Notice(p.flag)
        Field("What is it?", p.name) { p = p.copy(name = it) }
        Chips(Kind.values().toList(), p.kind, { it.label }) { p = p.copy(kind = it, splitTo = if (it == Kind.SHIPPING) p.splitTo else emptyList()) }
        if (p.splitTo.isEmpty()) OutlinedCard({ ask = "costume" }, Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) { Hint("Costume"); Text(closet.costume(p.costumeId)?.name ?: "Not sorted yet", style = MaterialTheme.typography.titleMedium) }
        }
        if (p.kind == Kind.SHIPPING) {
            Hint("One parcel, several pieces? Share its cost between them, by price.")
            FilledTonalButton({ ask = "split" }) { Text(if (p.splitTo.isEmpty()) "Share between pieces" else "Shared between ${p.splitTo.size} pieces") }
        }

        Heading("What it cost")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Price", price, Modifier.weight(2f), number = true) { price = it }
            Field("Currency", p.currency, Modifier.weight(1f)) { v -> p = p.copy(currency = v.uppercase().filter { it.isLetter() }.take(3)); rate = "" }
            Field("Qty", qty, Modifier.weight(0.8f), number = true) { qty = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Shipping", ship, Modifier.weight(1f), number = true) { ship = it }
            Field("Tax, fees, discount", fees, Modifier.weight(1f), number = true) { fees = it }
        }
        if (p.currency != "USD") Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("1 ${p.currency} in US dollars", rate, Modifier.weight(1f), number = true) { rate = it }
            OutlinedButton({ job.run("Looking up the rate…") { val r = Rates.usd(p.currency, p.date); rate = r.toString(); null } }, enabled = p.currency.length == 3) { Text("Look up") }
        }
        val n = now()
        Text(Costs.own(n.copy(stage = Stage.ARRIVED))?.let { "Total ${Money.usd(it)}" } ?: "Total ${Money.show(n.total, n.currency)}", style = MaterialTheme.typography.headlineSmall)
        Hint("Price is for all units together. Write a discount with a minus sign.")

        Heading("Where, when and how")
        Field("Shop", p.store, hint = "AliExpress") { p = p.copy(store = it) }
        Chips(How.values().toList(), p.how, { it.label }) { p = p.copy(how = it) }
        Chips(Stage.values().toList(), p.stage, { it.label }) { p = p.copy(stage = it) }
        OutlinedButton({ ask = "date" }) { Text(if (p.date > 0) "Bought ${day(p.date)}" else "Set the date") }
        Field("Listing link", p.url) { p = p.copy(url = it) }
        if (p.url.startsWith("http")) TextButton({ openUrl(ctx, p.url) }) { Text("Open listing") }
        Field("Order number", p.orderNo) { p = p.copy(orderNo = it) }
        Field("Seller", p.seller) { p = p.copy(seller = it) }
        Field("Tracking number", p.tracking) { p = p.copy(tracking = it) }
        if (p.tracking.isNotBlank()) TextButton({ openUrl(ctx, "https://t.17track.net/en#nums=" + android.net.Uri.encode(p.tracking.trim())) }) { Text("Track parcel") }
        Field("Notes", p.note, lines = 2, hint = "Size, colour, what you'd do differently") { p = p.copy(note = it) }

        if (p.kind !in listOf(Kind.SHIPPING, Kind.MATERIAL, Kind.MAKEUP)) {
            Heading("Size chart")
            Field("Size you bought", p.size, hint = "M") { p = p.copy(size = it) }
            if (p.charts.isEmpty()) Hint("Save the chart from the listing now, before the listing disappears.")
            PhotoStrip(store, p.charts, chart = true) { p = p.copy(charts = it) }
            if (p.url.startsWith("http")) FilledTonalButton({ grab = true }) { Text("Get it from the listing") }
            if (p.charts.isNotEmpty() && p.size.isNotBlank()) OutlinedButton({
                val chart = p.charts.last(); val size = p.size.trim()
                job.run("Reading the chart…") { val m = SizeChart.read(store, chart, size); p = p.copy(measures = m); null }
            }, enabled = job.busy == null) { Text("Read my measurements") }
            if (p.charts.isNotEmpty() || p.measures.isNotBlank()) Field("Measurements for your size", p.measures, lines = 3, hint = "Bust: 94-98 cm") { p = p.copy(measures = it) }
            JobLine(job)
        }

        Heading("Photos"); PhotoStrip(store, p.photos) { p = p.copy(photos = it) }
        Heading("Receipts")
        p.receipts.forEachIndexed { i, r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ openFile(ctx, store.file(r)) }, Modifier.weight(1f)) { Text("Receipt ${i + 1} (${if (r.endsWith("txt")) "email" else if (r.endsWith("pdf")) "PDF" else "picture"})", Modifier.fillMaxWidth()) }
                TextButton({ p = p.copy(receipts = p.receipts - r) }) { Text("Remove") }
            }
        }
        OutlinedButton({ files.launch("*/*") }) { Text("Attach receipt") }
        Button({ save() }, Modifier.fillMaxWidth().padding(top = 12.dp)) { Text("Save purchase") }
        if (old != null) TextButton({ ask = "delete" }) { Text("Delete purchase", color = MaterialTheme.colorScheme.error) }
    }
    when (ask) {
        "costume" -> CostumePicker(closet, "Which costume is this for?", "Not sorted yet", { ask = null }) { p = p.copy(costumeId = it); ask = null }
        "delete" -> Confirm("Delete this purchase?", "Its photos and receipts go too, and the costume's total goes down.", "Delete", { ask = null }) { store.update { it.dropPurchase(id) }; onBack() }
        "leave" -> Confirm("Leave without saving?", "Your changes to this purchase will be lost.", "Leave", { ask = null }) { onBack() }
        "date" -> {
            val st = rememberDatePickerState(initialSelectedDateMillis = p.date.takeIf { it > 0 } ?: System.currentTimeMillis())
            // Noon keeps the day the same in every time zone.
            DatePickerDialog({ ask = null }, { TextButton({ st.selectedDateMillis?.let { p = p.copy(date = it + 12 * 3_600_000L) }; ask = null }) { Text("Set date") } }) { DatePicker(st) }
        }
        "split" -> {
            var chosen by remember { mutableStateOf(p.splitTo.toSet()) }
            val options = closet.purchases.filter { it.id != p.id && it.kind != Kind.SHIPPING && it.counts }.sortedByDescending { it.date }
            AlertDialog({ ask = null }, title = { Text("Which pieces came in this parcel?") },
                confirmButton = { TextButton({ p = p.copy(splitTo = chosen.toList(), costumeId = if (chosen.isEmpty()) p.costumeId else ""); ask = null }) { Text("Share cost") } },
                dismissButton = { TextButton({ ask = null }) { Text("Cancel") } },
                text = {
                    androidx.compose.foundation.lazy.LazyColumn {
                        if (options.isEmpty()) item { Hint("Add the pieces first.") }
                        items(options.size) { i ->
                            val o = options[i]
                            Row(Modifier.fillMaxWidth().clickable { chosen = if (o.id in chosen) chosen - o.id else chosen + o.id }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(o.id in chosen, null, Modifier.padding(12.dp))
                                Column { Text(o.name, style = MaterialTheme.typography.titleSmall, maxLines = 2); Hint(listOf(o.store, day(o.date), closet.costume(o.costumeId)?.name.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")) }
                            }
                        }
                    }
                })
        }
    }
    // On top of the form, so it's exactly where you left it when the chart comes back.
    if (grab) Surface(Modifier.fillMaxSize()) {
        ShopScreen(store, p.store, p.url.trim(), onClose = { grab = false }, onDone = { grab = false }, onChart = { f -> p = p.copy(charts = p.charts + f); grab = false })
    }
}
