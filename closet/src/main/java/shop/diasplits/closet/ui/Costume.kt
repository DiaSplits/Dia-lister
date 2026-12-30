package shop.diasplits.closet.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import shop.diasplits.closet.*

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CostumeScreen(store: Store, closet: Closet, c: Costume, onBack: () -> Unit, push: (Screen) -> Unit) {
    val landed = remember(closet) { Costs.landed(closet) }
    val pieces = closet.pieces(c.id)
    val total = Costs.of(closet, c.id, landed)
    val kinds = Costs.byKind(closet, c.id, landed)
    val bought = pieces.filter { it.counts }
    Page(c.name.ifBlank { "Costume" }, onBack, actions = { TextButton({ push(Screen.CostumeEdit(c.id)) }) { Text("Edit") } }) {
        if (c.photos.isNotEmpty()) {
            val pager = rememberPagerState { c.photos.size }
            HorizontalPager(pager, Modifier.fillMaxWidth().height(400.dp), pageSpacing = 8.dp) { i ->
                AsyncImage(store.file(c.photos.getOrElse(i) { "" }), "Photo ${i + 1} of ${c.photos.size}", Modifier.fillMaxSize().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Fit)
            }
            if (c.photos.size > 1) Hint("${pager.currentPage + 1} of ${c.photos.size}", Modifier.align(Alignment.CenterHorizontally))
        }
        listOf(c.character, c.series).filter { it.isNotBlank() }.joinToString(", ").takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.titleMedium) }

        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.primaryContainer).pawCorner(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = .55f)).padding(16.dp)) {
            val on = MaterialTheme.colorScheme.onPrimaryContainer
            Text(cost(total), style = MaterialTheme.typography.displaySmall, color = on)
            Text(if (total.missing) "so far, some pieces need an exchange rate" else "all in, with shipping and fees", style = MaterialTheme.typography.bodyMedium, color = on)
            if (kinds.size > 1) {
                Spacer(Modifier.height(12.dp))
                kinds.forEach { (k, v) -> Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) { Text(k.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = on); Text(Money.usd(v), style = MaterialTheme.typography.titleSmall, color = on) } }
            }
            val toBuy = pieces.filter { it.stage == Stage.TO_BUY }
            if (toBuy.isNotEmpty()) Text("${toBuy.size} still to buy" + (toBuy.filter { it.currency == "USD" }.sumOf { it.total }.takeIf { it > 0 }?.let { ", about ${Money.usd(it)}" } ?: ""), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = on)
            if (c.status == Status.SOLD && c.soldPrice > 0) Text("Sold for ${Money.usd(c.soldPrice)}${if (c.soldOn.isNotBlank()) " on ${c.soldOn}" else ""} ${day(c.soldAt)}. ${(c.soldPrice - total.cents).let { if (it >= 0) "${Money.usd(it)} more than it cost." else "${Money.usd(-it)} less than it cost." }}", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = on)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ push(Screen.Label(c.id)) }, Modifier.weight(1f)) { Text("Bag label") }
            FilledTonalButton({ push(Screen.Sell(c.id)) }, Modifier.weight(1f)) { Text("Sell it") }
        }

        // Where, when and how, straight from the purchases.
        val where = bought.map { it.store }.filter { it.isNotBlank() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.joinToString(", ") { it.key }
        val dates = bought.map { it.date }.filter { it > 0 }
        val how = bought.filter { it.kind != Kind.SHIPPING }.groupingBy { it.how }.eachCount().entries.sortedByDescending { it.value }.joinToString(", ") { "${it.value} ${it.key.label.lowercase()}" }
        val facts = listOf(
            "Where" to where, "When" to if (dates.isEmpty()) "" else listOf(day(dates.min()), day(dates.max())).distinct().joinToString(" to "), "How" to how,
            "Hangs in" to c.location, "Size" to c.size, "Condition" to c.condition, "Worn" to c.worn, "Status" to c.status.label, "Notes" to c.notes,
        ).filter { it.second.isNotBlank() }
        Column { facts.forEach { (k, v) -> Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) { Hint(k, Modifier.width(96.dp)); Text(v, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge) } } }

        Heading("Pieces")
        if (pieces.isEmpty()) Hint("Nothing here yet. Add a piece, or sort one from the Purchases tab.")
        pieces.forEach { p -> PurchaseRow(store, p, landed[p.id], { push(Screen.PurchaseEdit(p.id)) }) }
        Button({ Purchase(costumeId = c.id, date = System.currentTimeMillis()).let { push(Screen.PurchaseEdit(it.id, it)) } }) { Text("Add piece") }
    }
}

@Composable
fun CostumeEditScreen(store: Store, closet: Closet, id: String, onBack: () -> Unit, onSaved: (Boolean) -> Unit, onDeleted: () -> Unit) {
    val old = closet.costume(id)
    var c by remember { mutableStateOf(old ?: Costume(id = id)) }
    var ask by remember { mutableStateOf<String?>(null) }
    var sold by rememberSaveable { mutableStateOf(Money.plain(c.soldPrice)) }
    var problem by remember { mutableStateOf<String?>(null) }
    fun save() {
        if (c.name.isBlank() && c.character.isBlank()) { problem = "Give it a name or a character first."; return }
        val done = c.copy(name = c.name.trim().ifBlank { c.character.trim() }, character = c.character.trim(), series = c.series.trim(), soldPrice = Money.parse(sold) ?: 0L,
            soldAt = if (c.status == Status.SOLD && c.soldAt == 0L) System.currentTimeMillis() else c.soldAt)
        runCatching { store.update { it.put(done) } }.onFailure { problem = it.message; return }
        onSaved(old == null)
    }
    val back = { if (c != (old ?: Costume(id = id, createdAt = c.createdAt)) || sold != Money.plain(c.soldPrice)) ask = "leave" else onBack() }
    androidx.activity.compose.BackHandler { back() }
    Page(if (old == null) "New costume" else "Edit costume", back, actions = { TextButton({ save() }) { Text("Save") } }) {
        problem?.let { Notice(it) }
        PhotoStrip(store, c.photos) { c = c.copy(photos = it) }
        Field("Costume name", c.name, hint = "Princess Serenity gown") { c = c.copy(name = it) }
        Field("Character", c.character) { c = c.copy(character = it) }
        Field("Series", c.series) { c = c.copy(series = it) }
        Chips(Status.values().toList(), c.status, { it.label }) { c = c.copy(status = it) }
        if (c.status == Status.SOLD) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Sold for ($)", sold, Modifier.weight(1f), number = true) { sold = it }
            Field("Sold on", c.soldOn, Modifier.weight(1f), hint = "Vinted") { c = c.copy(soldOn = it) }
        }
        Field("Where it hangs", c.location, hint = "Hall closet, bag 4") { c = c.copy(location = it) }
        Field("Size", c.size) { c = c.copy(size = it) }
        Heading("Condition"); Chips(CONDITIONS, c.condition, { it }) { c = c.copy(condition = it) }
        Field("Worn", c.worn, hint = "Twice, at Tekko 2026") { c = c.copy(worn = it) }
        Field("Notes", c.notes, lines = 3, hint = "How it was made, repairs, care") { c = c.copy(notes = it) }
        Button({ save() }, Modifier.fillMaxWidth()) { Text("Save costume") }
        if (old != null) TextButton({ ask = "delete" }) { Text("Delete costume", color = MaterialTheme.colorScheme.error) }
    }
    if (ask == "delete") Confirm("Delete this costume?", "Its photos go too. Its purchases and receipts are kept, back in Unsorted.", "Delete", { ask = null }) { store.update { it.dropCostume(id) }; onDeleted() }
    if (ask == "leave") Confirm("Leave without saving?", "Your changes to this costume will be lost.", "Leave", { ask = null }) { onBack() }
}

@Composable
fun LabelScreen(store: Store, closet: Closet, c: Costume, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var size by remember { mutableStateOf(pick(store.str(Keys.LABEL), Labels.Size.SMALL)) }
    var note by remember { mutableStateOf<String?>(null) }
    val bmp = remember(size, closet, c) { Labels.draw(c, closet.pieces(c.id), size) }
    Page("Bag label", onBack) {
        Chips(Labels.Size.values().toList(), size, { it.label }) { size = it; store.setStr(Keys.LABEL, it.name) }
        Image(bmp.asImageBitmap(), "Label for ${c.name}", Modifier.fillMaxWidth(if (size == Labels.Size.SMALL) 1f else 0.72f).align(Alignment.CenterHorizontally).aspectRatio(size.w.toFloat() / size.h).border(1.dp, MaterialTheme.colorScheme.outlineVariant), filterQuality = FilterQuality.None)
        Button({ note = Labels.print(ctx, bmp, c.name) }, Modifier.fillMaxWidth()) { Text("Print with Phomemo") }
        note?.let { Notice(it) }
        Hint("In Print Master, pick the same label size as above. Scan it here to open this costume. Any phone's camera shows the costume's name.")
    }
}
