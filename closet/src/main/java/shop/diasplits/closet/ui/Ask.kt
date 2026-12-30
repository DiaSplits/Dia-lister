package shop.diasplits.closet.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import shop.diasplits.closet.*

/** "Is this a new costume?", shown on the home screen while there's something to ask. */
@Composable
fun AskCard(asks: List<Cosplays.Ask>, modifier: Modifier = Modifier, onOpen: () -> Unit) = Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Puppy(48.dp)
        Column(Modifier.weight(1f)) {
            Text(if (asks.size == 1) "I sniffed out a cosplay" else "I sniffed out ${asks.size} cosplays", style = MaterialTheme.typography.titleMedium)
            asks.map { it.series }.filter { it.isNotBlank() }.distinct().take(3).joinToString(", ").takeIf { it.isNotBlank() }?.let { Hint(it) }
        }
        Button(onOpen) { Text("Take a look") }
    }
}

/** Goes through the finds one at a time. */
@Composable
fun AskScreen(store: Store, closet: Closet, onBack: () -> Unit) {
    var later by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var done by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val asks = Cosplays.asks(closet).filter { a -> a.pieces.none { it.id in later } }
    val a = asks.firstOrNull()
    if (a == null) {
        Page("New cosplays", onBack) {
            PuppySays("Good job!", if (done.isEmpty()) "Nothing left to ask about." else "Sorted: ${done.distinct().joinToString(", ")}.")
            Button(onBack, Modifier.align(Alignment.CenterHorizontally)) { Text("Done") }
        }
    } else key(a.pieces.joinToString { it.id }) { Question(store, closet, a, asks.size, onBack, { later = ArrayList(later + it) }) { done = ArrayList(done + it) } }
}

@Composable
private fun Question(store: Store, closet: Closet, a: Cosplays.Ask, left: Int, onBack: () -> Unit, onLater: (List<String>) -> Unit, onDone: (String) -> Unit) {
    val landed = remember(closet) { Costs.landed(closet) }
    var off by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var series by rememberSaveable { mutableStateOf(a.series) }
    var who by rememberSaveable { mutableStateOf(a.character) }
    var cast by rememberSaveable { mutableStateOf(ArrayList(a.cast)) }
    var castFor by rememberSaveable { mutableStateOf(a.series) }
    var picking by remember { mutableStateOf(false) }
    val job = rememberJob()
    val ids = a.pieces.map { it.id }.filter { it !in off }.toSet()
    fun act(f: () -> Unit) { runCatching(f).onFailure { job.note = it.message } }
    fun put(costume: Costume) = act { store.update { Cosplays.addTo(it, ids, costume.id) }; onDone(costume.name) }

    Page("New cosplays", onBack, actions = { if (left > 1) Hint("$left to go", Modifier.padding(end = 16.dp)) }) {
        Text(if (a.series.isBlank()) "Is this for a cosplay?" else "Is this a ${a.series} cosplay?", style = MaterialTheme.typography.headlineSmall)
        a.pieces.forEach { p ->
            val toggle = { if (a.pieces.size > 1) off = ArrayList(if (p.id in off) off - p.id else off + p.id) }
            PurchaseRow(store, p, landed[p.id], toggle) {
                if (a.pieces.size > 1) Row(Modifier.clickable(onClick = toggle), verticalAlignment = Alignment.CenterVertically) { Checkbox(p.id !in off, { toggle() }); Text("Part of this costume") }
            }
        }
        JobLine(job)
        Field("Series", series) { series = it }
        if (cast.isNotEmpty() && series.trim().equals(castFor.trim(), true)) { Text("Who is it?", style = MaterialTheme.typography.titleMedium); Chips(cast, who, { it }) { who = it } }
        else if (series.isNotBlank() && Gemini.ready(store)) TextButton({
            val want = series.trim()
            job.run("Looking up characters…") { val l = Cosplays.cast(store, want, a.pieces[0].name); cast = ArrayList(l); castFor = want; if (l.isEmpty()) "No characters found for $want. Type the name below." else null }
        }, enabled = job.busy == null) { Text("Suggest characters") }
        Field("Character", who) { who = it }
        val same = Cosplays.match(closet, series, who)
        val on = ids.isNotEmpty() && job.busy == null
        Button({ act { var made: Costume? = null; store.update { c -> Cosplays.create(c, ids, series, who).also { made = it.second }.first }; onDone(made!!.name) } }, Modifier.fillMaxWidth(), enabled = on) { Text("Yes, make a new costume") }
        same?.let { c -> FilledTonalButton({ put(c) }, Modifier.fillMaxWidth(), enabled = on) { Text("Add to ${c.name}") } }
        if (closet.costumes.any { it.id != same?.id }) OutlinedButton({ picking = true }, Modifier.fillMaxWidth(), enabled = on) { Text(if (same == null) "Add to a costume I have" else "Add to another costume") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ act { store.update { Cosplays.notCosplay(it, ids) } } }, enabled = on) { Text("Not cosplay") }
            TextButton({ onLater(a.pieces.map { it.id }) }) { Text("Ask me later") }
        }
    }
    if (picking) CostumePicker(closet, "Which costume is this for?", null, { picking = false }) { id -> picking = false; closet.costume(id)?.let { put(it) } }
}
