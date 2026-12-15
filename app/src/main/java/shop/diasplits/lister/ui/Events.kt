package shop.diasplits.lister.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shop.diasplits.lister.EventStore
import shop.diasplits.lister.EventStore.Companion.money
import shop.diasplits.lister.Expense
import shop.diasplits.lister.Gemini
import shop.diasplits.lister.Images
import shop.diasplits.lister.ShowEvent
import shop.diasplits.lister.Store
import java.io.File
import kotlin.math.roundToLong

// ---------------------------------------------------------------- list of shows

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventsScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val es = remember { EventStore.get(ctx) }
    val events by es.events.collectAsState()
    val sales by es.sales.collectAsState()
    var newDialog by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            TopAppBar(
                colors = diaBarColors(),
                title = { Text("Shows & events") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } },
                actions = {
                    if (shop.diasplits.lister.Discord.configured(shop.diasplits.lister.Store.get(ctx))) TextButton(onClick = {
                        android.widget.Toast.makeText(ctx, "Posting packing list to #dialister…", android.widget.Toast.LENGTH_SHORT).show()
                        Thread {
                            val r = runCatching { shop.diasplits.lister.DiscordFeed.postPackingList(ctx) }
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                android.widget.Toast.makeText(ctx, if (r.isSuccess) "Packing list posted ✓" else "Couldn't post: ${r.exceptionOrNull()?.message}", android.widget.Toast.LENGTH_LONG).show()
                            }
                        }.start()
                    }) { Text("Packing list") }
                    if (events.isNotEmpty()) IconButton(onClick = { es.export(ctx, events) }) { Icon(Icons.Filled.Share, "Export all") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { newDialog = true }, shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
                elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                icon = { Icon(Icons.Filled.Add, null) }, text = { Text("New event") },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                var importMsg by remember { mutableStateOf<String?>(null) }
                val scope2 = rememberCoroutineScope()
                OutlinedButton(onClick = {
                    importMsg = "Looking for Payment app sales…"
                    scope2.launch { importMsg = runCatching { shop.diasplits.lister.SyncEngine.importPastPayments(ctx) }.getOrElse { "Couldn't read Stripe: ${it.message}" } }
                }, modifier = Modifier.fillMaxWidth()) { Text("💳 Add Payment app sales (last 4 months)") }
                importMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }
            if (events.isEmpty()) item {
                Text(
                    "No events yet. When you make your first market sale of the day, the app asks which event you're at. " +
                        "You can also add one here and log hotel, gas and other costs ahead of time.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp),
                )
            }
            items(events, key = { it.id }) { e ->
                val s = sales.filter { it.eventId == e.id }
                val total = s.sumOf { it.totalCents }
                val exp = e.expenses.sumOf { it.amountCents }
                val days = s.map { EventStore.dayKey(it.time) }.distinct().sorted()
                Card(
                    onClick = { onOpen(e.id) }, shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                    elevation = CardDefaults.cardElevation(0.dp), modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(e.name, style = MaterialTheme.typography.titleLarge)
                        Text(
                            listOfNotNull(e.location.ifBlank { null }, if (days.isNotEmpty()) dateRange(s.minOf { it.time }, s.maxOf { it.time }) else null)
                                .joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Stat("Sales", money(total), Modifier.weight(1f))
                            Stat("Costs", money(exp), Modifier.weight(1f))
                            Stat("Profit", money(total - exp), Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }

    if (newDialog) {
        EventFormDialog(null, onDismiss = { newDialog = false }) { name, loc, start, end ->
            val e = ShowEvent(name = name, location = loc, startDay = start, endDay = end); es.upsertEvent(e); newDialog = false; onOpen(e.id)
        }
    }
}

// ---------------------------------------------------------------- one show

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventDetailScreen(store: Store, eventId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val es = remember { EventStore.get(ctx) }
    val scope = rememberCoroutineScope()
    val events by es.events.collectAsState()
    val allSales by es.sales.collectAsState()
    val e = events.firstOrNull { it.id == eventId }
    var editDialog by remember { mutableStateOf(false) }
    var expenseDialog by remember { mutableStateOf<Expense?>(null) }
    var newExpense by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var scanMsg by remember { mutableStateOf<String?>(null) }
    var discordMsg by remember { mutableStateOf<String?>(null) }
    val scanner = rememberReceiptScanner(store, { eventId }) { scanMsg = it }

    if (e == null) { onBack(); return }
    val sales = allSales.filter { it.eventId == eventId }.sortedByDescending { it.time }
    val cash = sales.filter { it.method == "cash" }.sumOf { it.totalCents }
    val card = sales.filter { it.method != "cash" }.sumOf { it.totalCents }
    val exp = e.expenses.sumOf { it.amountCents }
    val days = es.dailyTotals(eventId)

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            TopAppBar(
                colors = diaBarColors(),
                title = { Text(e.name, maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { es.export(ctx, listOf(e)) }) { Icon(Icons.Filled.Share, "Export") }
                    IconButton(onClick = { editDialog = true }) { Icon(Icons.Filled.Edit, "Edit") }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete") }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(e.location.ifBlank { "No location" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sales.isNotEmpty()) Text(dateRange(sales.minOf { it.time }, sales.maxOf { it.time }), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Summary
            item {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(28.dp), modifier = Modifier.padding(top = 4.dp).fillMaxWidth().doodleCard(variant = 0, corner = 28.dp, seed = 61)) {
                    Column(Modifier.padding(18.dp)) {
                        Text("Total sales", style = MaterialTheme.typography.titleMedium)
                        Text(money(cash + card), style = MaterialTheme.typography.displaySmall)
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Stat("Cash", money(cash), Modifier.weight(1f), light = true)
                            Stat("Card", money(card), Modifier.weight(1f), light = true)
                        }
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Stat("Costs", money(exp), Modifier.weight(1f), light = true)
                            Stat("Profit", money(cash + card - exp), Modifier.weight(1f), light = true)
                        }
                        val (cogs, known) = remember(sales) { es.goodsCost(sales) }
                        if (known > 0) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Stat("Paid for items", money(cogs), Modifier.weight(1f), light = true)
                            Stat("Real profit", money(cash + card - exp - cogs), Modifier.weight(1f), light = true)
                        }
                        if (known > 0 && known < sales.sumOf { it.itemCount }) Text(
                            "Item costs known for $known of ${sales.sumOf { it.itemCount }} items sold.",
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp),
                        )
                        Text(
                            "${sales.sumOf { it.itemCount }} items · ${sales.size} sales" +
                                (sales.sumOf { it.taxCents }.takeIf { it > 0 }?.let { " · ${money(it)} tax collected" } ?: ""),
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
            }
            // Discord
            if (shop.diasplits.lister.Discord.configured(store) && sales.isNotEmpty()) item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        discordMsg = "Posting today's recap…"
                        scope.launch {
                            discordMsg = withContext(Dispatchers.IO) {
                                runCatching { shop.diasplits.lister.DiscordFeed.postRecap(ctx, e, EventStore.dayKey(sales.first().time)); "Recap posted ✓" }
                                    .getOrElse { "Couldn't post: ${it.message}" }
                            }
                        }
                    }, modifier = Modifier.weight(1f)) { Text("Post recap") }
                    OutlinedButton(onClick = {
                        discordMsg = "Writing the show report…"
                        scope.launch {
                            discordMsg = withContext(Dispatchers.IO) {
                                runCatching { shop.diasplits.lister.DiscordFeed.postReport(ctx, e); "Show report posted ✓" }
                                    .getOrElse { "Couldn't post: ${it.message}" }
                            }
                        }
                    }, modifier = Modifier.weight(1f)) { Text("Post show report") }
                }
                discordMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }
            // By day
            if (days.isNotEmpty()) {
                item { SectionTitle("Sales by day") }
                items(days, key = { it.day }) { d ->
                    WhiteCard {
                        Text(d.day, fontWeight = FontWeight.Bold)
                        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Stat("Cash", money(d.cashCents), Modifier.weight(1f))
                            Stat("Card", money(d.cardCents), Modifier.weight(1f))
                            Stat("Total", money(d.totalCents), Modifier.weight(1f))
                        }
                        Text("${d.items} items · ${d.sales} sales", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            // Expenses
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Costs", Modifier.weight(1f))
                    TextButton(onClick = { newExpense = true }) { Text("+ Add cost") }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { scanner.camera() }, modifier = Modifier.weight(1f)) { Text("📷 Scan receipt") }
                    OutlinedButton(onClick = { scanner.gallery() }, modifier = Modifier.weight(1f)) { Text("Pick screenshots") }
                }
                scanMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp)) }
            }
            if (e.expenses.isEmpty()) item {
                Text("Scan receipts or pick booking screenshots and they're added here automatically, or tap + Add cost to type one in.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(e.expenses, key = { it.id }) { x ->
                Card(
                    onClick = { expenseDialog = x }, shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                    elevation = CardDefaults.cardElevation(0.dp), modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (x.receipt != null) {
                            AsyncImage(File(x.receipt), null, contentScale = ContentScale.Crop,
                                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)))
                            Spacer(Modifier.width(10.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(x.category, fontWeight = FontWeight.Bold)
                            Text(listOf(EventStore.dayLabel(x.date), x.note).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(money(x.amountCents), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            // Every sale
            if (sales.isNotEmpty()) {
                item { SectionTitle("Every sale") }
                items(sales, key = { it.id }) { s ->
                    WhiteCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${EventStore.dayLabel(s.time).substringBefore(",")} ${EventStore.timeLabel(s.time)} · ${if (s.method == "cash") "Cash" else "Card"}",
                                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                            )
                            Text(money(s.totalCents), style = MaterialTheme.typography.titleMedium)
                        }
                        s.lines.forEach { l ->
                            Text("${l.qty}× ${l.name} — ${money(l.priceCents)}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (s.taxCents > 0) Text("Tax ${money(s.taxCents)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    if (editDialog) {
        EventFormDialog(e, onDismiss = { editDialog = false }) { name, loc, start, end ->
            es.upsertEvent(e.copy(name = name, location = loc, startDay = start, endDay = end)); editDialog = false
        }
    }
    if (newExpense || expenseDialog != null) {
        ExpenseDialog(store, eventId, expenseDialog, onDismiss = { newExpense = false; expenseDialog = null })
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${e.name}?") },
            text = { Text("This deletes the event and its costs. Its sales stay in the app but won't belong to an event. Export first if you want a copy.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; es.deleteEvent(eventId); onBack() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------- dialogs

@Composable
fun EventFormDialog(existing: ShowEvent?, onDismiss: () -> Unit, onSave: (String, String, String, String) -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var loc by remember { mutableStateOf(existing?.location ?: "") }
    var start by remember { mutableStateOf(existing?.startDay ?: "") }
    var end by remember { mutableStateOf(existing?.endDay ?: "") }
    fun pick(current: String, set: (String) -> Unit) {
        val c = java.util.Calendar.getInstance()
        runCatching { c.time = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(current)!! }
        android.app.DatePickerDialog(ctx, { _, y, m, d -> set("%04d-%02d-%02d".format(y, m + 1, d)) }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
    }
    fun label(d: String) = runCatching {
        java.text.SimpleDateFormat("EEE, MMM d", java.util.Locale.US).format(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(d)!!)
    }.getOrDefault("Pick")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "New event" else "Edit event") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Event name") }, placeholder = { Text("e.g. Tekko 2027") }, singleLine = true)
                OutlinedTextField(loc, { loc = it }, label = { Text("Location") }, placeholder = { Text("e.g. Pittsburgh, PA") }, singleLine = true)
                Text("Show dates (optional): Payment app sales on these days are added to this show.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pick(start) { start = it; if (end.isBlank() || end < it) end = it } }, modifier = Modifier.weight(1f)) {
                        Text(if (start.isBlank()) "First day" else label(start), maxLines = 1)
                    }
                    OutlinedButton(onClick = { pick(end.ifBlank { start }) { end = it; if (start.isBlank() || start > it) start = it } }, modifier = Modifier.weight(1f)) {
                        Text(if (end.isBlank()) "Last day" else label(end), maxLines = 1)
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim(), loc.trim(), start, end) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Asked at the first market sale of the day: which event are you at? */
@Composable
fun EventPickerDialog(onPicked: (String?) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val es = remember { EventStore.get(ctx) }
    val recent = es.events.value.take(4)
    var name by remember { mutableStateOf("") }
    var loc by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What event are you selling at?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (recent.isNotEmpty()) {
                    Text("Continue an event (multi-day shows):", style = MaterialTheme.typography.bodySmall)
                    recent.forEach { e ->
                        OutlinedButton(onClick = { es.setCurrent(e.id); onPicked(e.id) }, modifier = Modifier.fillMaxWidth()) {
                            Text(e.name + if (e.location.isNotBlank()) " · ${e.location}" else "", maxLines = 1)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Text("Or start a new one:", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(name, { name = it }, label = { Text("Event name") }, placeholder = { Text("e.g. Tekko 2027") }, singleLine = true)
                OutlinedTextField(loc, { loc = it }, label = { Text("Location") }, placeholder = { Text("e.g. Pittsburgh, PA") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = {
                val e = ShowEvent(name = name.trim(), location = loc.trim()); es.upsertEvent(e); es.setCurrent(e.id); onPicked(e.id)
            }) { Text("Start event") }
        },
        dismissButton = { TextButton(onClick = { es.setCurrent(null); onPicked(null) }) { Text("Not at an event") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExpenseDialog(store: Store, eventId: String, existing: Expense?, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val es = remember { EventStore.get(ctx) }
    val scope = rememberCoroutineScope()
    var category by remember { mutableStateOf(existing?.category ?: "Hotel") }
    var amount by remember { mutableStateOf(existing?.let { "%.2f".format(it.amountCents / 100.0) } ?: "") }
    var note by remember { mutableStateOf(existing?.note ?: "") }
    var date by remember { mutableStateOf(existing?.date ?: System.currentTimeMillis()) }
    var receipt by remember { mutableStateOf(existing?.receipt) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; msg = "Reading the receipt…"
        scope.launch {
            val path = withContext(Dispatchers.IO) { Images.importUri(ctx, uri) }
            if (path == null) { busy = false; msg = "Couldn't open that image."; return@launch }
            receipt = path
            if (!Gemini.configured(store)) { busy = false; msg = "Saved the image. Add your Gemini key in Settings to read amounts automatically."; return@launch }
            val r = withContext(Dispatchers.IO) { runCatching { Gemini.readReceipt(store, path) } }
            r.onSuccess { info ->
                info.amountCents?.let { amount = "%.2f".format(it / 100.0) }
                category = info.category
                if (info.note.isNotBlank()) note = info.note
                info.date?.let { date = it }
                msg = if (info.amountCents != null) "Filled in from the receipt. Check it looks right." else "Couldn't find a total. Type it in."
            }.onFailure { msg = it.message }
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (existing == null) "Add a cost" else "Edit cost") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { picker.launch("image/*") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (receipt == null) "📷 Upload receipt / booking screenshot" else "📷 Replace receipt image")
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                msg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Expense.CATEGORIES.forEach { c -> Pill(c, category == c) { category = c } }
                }
                OutlinedTextField(amount, { v -> amount = v.filter { it.isDigit() || it == '.' } }, label = { Text("Amount $") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                OutlinedTextField(note, { note = it }, label = { Text("Note (optional)") }, singleLine = true)
                Text("Date: ${EventStore.dayLabel(date)}", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (amount.toDoubleOrNull() ?: 0.0) > 0, onClick = {
                val cents = ((amount.toDoubleOrNull() ?: 0.0) * 100).roundToLong()
                val x = Expense(existing?.id ?: java.util.UUID.randomUUID().toString(), category, cents, note.trim(), date, receipt)
                es.addExpense(eventId, x)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (existing != null) TextButton(onClick = { es.deleteExpense(eventId, existing.id); onDismiss() }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
            }
        },
    )
}

// ---------------------------------------------------------------- quick receipt scanning

/** Takes or picks receipt images and adds each one to the event's costs automatically. */
class ReceiptScanner(val camera: () -> Unit, val gallery: () -> Unit)

@Composable
fun rememberReceiptScanner(store: Store, eventId: () -> String?, onStatus: (String?) -> Unit): ReceiptScanner {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val es = remember { EventStore.get(ctx) }
    var camUri by remember { mutableStateOf<android.net.Uri?>(null) }

    fun process(uris: List<android.net.Uri>) {
        val id = eventId() ?: run { onStatus("Pick an event first."); return }
        if (uris.isEmpty()) return
        scope.launch {
            var added = 0; var unread = 0; var total = 0L
            uris.forEachIndexed { i, u ->
                onStatus("Reading receipt ${i + 1} of ${uris.size}…")
                val path = withContext(Dispatchers.IO) { Images.importUri(ctx, u) } ?: run { unread++; return@forEachIndexed }
                val info = if (Gemini.configured(store)) withContext(Dispatchers.IO) { runCatching { Gemini.readReceipt(store, path) }.getOrNull() } else null
                val x = if (info?.amountCents != null && info.amountCents > 0) {
                    added++; total += info.amountCents
                    Expense(category = info.category, amountCents = info.amountCents, note = info.note,
                        date = info.date ?: System.currentTimeMillis(), receipt = path)
                } else {
                    // Keep the image as a $0 cost so nothing is lost; tap it to type the amount.
                    unread++
                    Expense(category = info?.category ?: "Other", amountCents = 0,
                        note = (info?.note?.ifBlank { null } ?: "Receipt") + " (check amount)", receipt = path)
                }
                es.addExpense(id, x)
            }
            onStatus(
                buildString {
                    if (added > 0) append("Added $added receipt(s) · ${money(total)}. ")
                    if (unread > 0) append("$unread couldn't be read — they're saved at $0, tap to type the amount.")
                }.trim(),
            )
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { process(it) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = camUri
        if (ok && u != null) process(listOf(u))
    }
    return remember {
        ReceiptScanner(
            camera = {
                val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
                val f = File(dir, "receipt_${System.currentTimeMillis()}.jpg")
                val u = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                camUri = u
                camera.launch(u)
            },
            gallery = {
                gallery.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
        )
    }
}

// ---------------------------------------------------------------- small pieces

private fun dateRange(a: Long, b: Long): String {
    val da = EventStore.dayLabel(a); val db = EventStore.dayLabel(b)
    return if (da == db) da else "$da – $db"
}

@Composable
private fun SectionTitle(t: String, modifier: Modifier = Modifier) {
    Text(t, style = MaterialTheme.typography.titleLarge, modifier = modifier.padding(top = 8.dp))
}

@Composable
private fun WhiteCard(content: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) { content() }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier, light: Boolean = false) {
    Surface(
        color = if (light) Color.White.copy(alpha = 0.55f) else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
        shape = RoundedCornerShape(16.dp), modifier = modifier,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(value, style = MaterialTheme.typography.titleMedium)
        }
    }
}
