package shop.diasplits.lister.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shop.diasplits.lister.Barcodes
import shop.diasplits.lister.K
import shop.diasplits.lister.Store
import shop.diasplits.lister.StripeSync
import shop.diasplits.lister.StripeTerminal
import shop.diasplits.lister.SyncEngine
import java.io.File
import kotlin.math.roundToLong

/** One line in the market cart. itemId is null for a custom amount. */
data class CartLine(val itemId: String?, val name: String, val priceCents: Long, val qty: Int, val photo: String?)

/** Keeps the cart while you step away from the checkout screen. */
object MarketCart {
    val lines = mutableStateListOf<CartLine>()
}

private fun money(c: Long) = "$" + "%.2f".format(c / 100.0)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckoutScreen(store: Store, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by store.items.collectAsState()
    val cart = MarketCart.lines

    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var charging by remember { mutableStateOf(false) }
    var paidMsg by remember { mutableStateOf<String?>(null) }
    var pendingPi by remember { mutableStateOf<String?>(null) }
    var readerId by remember { mutableStateOf<String?>(null) }
    var readerName by remember { mutableStateOf("") }
    var customDialog by remember { mutableStateOf(false) }
    var cashDialog by remember { mutableStateOf(false) }
    var cancelRequested by remember { mutableStateOf(false) }
    val es = remember { shop.diasplits.lister.EventStore.get(ctx) }
    var eventPrompt by remember { mutableStateOf(!es.pickedToday()) }
    var eventName by remember { mutableStateOf(es.currentEvent()?.name) }

    val taxPct = store.str(K.SALES_TAX).toDoubleOrNull() ?: 0.0
    val subtotal = cart.sumOf { it.priceCents * it.qty }
    val tax = (subtotal * taxPct / 100.0).roundToLong()
    val total = subtotal + tax
    val count = cart.sumOf { it.qty }

    BackHandler(enabled = !charging) { onBack() }

    // Find the reader once.
    LaunchedEffect(Unit) {
        if (!StripeSync.configured(store)) { error = "Add your Stripe key in Settings first."; return@LaunchedEffect }
        runCatching { withContext(Dispatchers.IO) { StripeTerminal.findReader(store) } }
            .onSuccess { readerId = it.id; readerName = it.label.ifBlank { it.serial } + if (it.online) "" else " (offline)" }
            .onFailure { error = "Couldn't find your card reader: ${it.message}" }
    }

    // Mirror the cart on the reader's screen.
    LaunchedEffect(cart.toList(), readerId) {
        val rid = readerId ?: return@LaunchedEffect
        if (charging) return@LaunchedEffect
        delay(400)
        withContext(Dispatchers.IO) {
            runCatching {
                if (cart.isEmpty()) StripeTerminal.clearDisplay(store, rid)
                else StripeTerminal.showCart(
                    store, rid, cart.map { StripeTerminal.Line(it.name, it.priceCents, it.qty) }, tax, total,
                )
            }
        }
    }

    fun addItem(code: String) {
        paidMsg = null
        val item = Barcodes.find(items, code)
        if (item == null) { error = "No item has the code $code."; return }
        if (item.sold || item.quantity <= 0) { error = "${item.title.take(40)} is sold out."; return }
        val cents = ((item.price.toDoubleOrNull() ?: 0.0) * 100).roundToLong()
        val i = cart.indexOfFirst { it.itemId == item.id }
        if (i >= 0) {
            val l = cart[i]
            if (l.qty >= item.quantity) { error = "Only ${item.quantity} of that in stock."; return }
            cart[i] = l.copy(qty = l.qty + 1)
        } else {
            cart.add(CartLine(item.id, item.tagName.ifBlank { item.title }, cents, 1, item.photos.firstOrNull()))
        }
        error = null
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { r -> r.contents?.let { addItem(it) } }
    fun scan() = scanner.launch(
        ScanOptions().setDesiredBarcodeFormats(ScanOptions.CODE_128, ScanOptions.QR_CODE, ScanOptions.EAN_13, ScanOptions.UPC_A, ScanOptions.EAN_8)
            .setPrompt("Scan a tag").setBeepEnabled(true).setOrientationLocked(false),
    )

    suspend fun recordSale(label: String, method: String, paymentId: String? = null) {
        val sold = cart.toList()
        val sub = sold.sumOf { it.priceCents * it.qty }
        val t = (sub * taxPct / 100.0).roundToLong()
        // Save the sale under today's event for daily cash/card totals and reports.
        val record = shop.diasplits.lister.SaleRecord(
            eventId = if (es.pickedToday()) es.currentEventId() else null,
            method = method, subtotalCents = sub, taxCents = t, totalCents = sub + t,
            lines = sold.map { shop.diasplits.lister.SaleLine(it.itemId, it.name, it.qty, it.priceCents) },
            paymentId = paymentId,
        )
        es.addSale(record)
        shop.diasplits.lister.DiscordFeed.sale(ctx, record)
        for (l in sold) {
            val id = l.itemId ?: continue
            runCatching { SyncEngine.markSold(ctx, id, null, "%.2f".format(l.priceCents / 100.0), l.qty) }
        }
        cart.clear()
        paidMsg = "✓ $label ${money(sub + t)} · ${sold.sumOf { it.qty }} item(s) updated everywhere"
        Celebrate.fire(ctx, "Sold! ✿ ${money(sub + t)}")
        shop.diasplits.lister.DiaWidget.refresh(ctx)
    }

    fun charge() {
        val rid = readerId ?: run { error = "No card reader found."; return }
        charging = true; cancelRequested = false; error = null; paidMsg = null
        status = "Sending ${money(total)} to $readerName…"
        scope.launch {
            try {
                val desc = cart.joinToString(", ") { "${it.qty}× ${it.name}" }
                val meta = cart.filter { it.itemId != null }.joinToString(",") { "${Barcodes.code(store.get(it.itemId!!) ?: return@joinToString "")}:${it.qty}" }
                val pi = withContext(Dispatchers.IO) { StripeTerminal.startCharge(store, rid, total, desc, meta) }
                pendingPi = pi
                status = "Waiting for the card on $readerName…"
                val until = System.currentTimeMillis() + 3 * 60_000
                while (true) {
                    if (cancelRequested) {
                        withContext(Dispatchers.IO) { StripeTerminal.cancel(store, rid, pi) }
                        error = "Cancelled."; break
                    }
                    when (val st = withContext(Dispatchers.IO) { runCatching { StripeTerminal.status(store, rid, pi) }.getOrDefault(StripeTerminal.ChargeStatus.Waiting) }) {
                        StripeTerminal.ChargeStatus.Paid -> { status = "Updating stock…"; recordSale("Paid", "card", pi); break }
                        is StripeTerminal.ChargeStatus.Failed -> { error = st.message + " Try again or use another card."; break }
                        StripeTerminal.ChargeStatus.Waiting -> {}
                    }
                    if (System.currentTimeMillis() > until) {
                        withContext(Dispatchers.IO) { StripeTerminal.cancel(store, rid, pi) }
                        error = "Timed out waiting for the card."; break
                    }
                    delay(1500)
                }
            } catch (e: Exception) {
                error = "Couldn't start the payment: ${e.message}"
            } finally {
                charging = false; status = null; pendingPi = null
            }
        }
    }

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            TopAppBar(
                colors = diaBarColors(),
                title = {
                    Column {
                        Text("Market checkout")
                        Text(
                            (eventName?.let { "$it · " } ?: "") + if (readerName.isNotBlank()) "Reader: $readerName" else "Finding your reader…",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = onBack, enabled = !charging) { Icon(Icons.Filled.ArrowBack, "Back") } },
                actions = {
                    if (!charging) TextButton(onClick = { eventPrompt = true }) { Text(if (eventName == null) "Event" else "Change") }
                    if (cart.isNotEmpty() && !charging) TextButton(onClick = { cart.clear(); paidMsg = null }) { Text("Clear") }
                },
            )
        },
    ) { pad ->
        var online by remember { mutableStateOf(shop.diasplits.lister.Offline.online(ctx)) }
        var offlineCard by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            while (true) { online = shop.diasplits.lister.Offline.online(ctx); kotlinx.coroutines.delay(3000) }
        }
        if (offlineCard) AlertDialog(
            onDismissRequest = { offlineCard = false },
            title = { Text("No internet right now") },
            text = { Text("The card reader needs internet to take a card. You can take cash (it's saved and syncs later), or try the card again once the signal comes back.") },
            confirmButton = { TextButton(onClick = { offlineCard = false; charge() }) { Text("Try card anyway") } },
            dismissButton = { TextButton(onClick = { offlineCard = false; cashDialog = true }) { Text("Take cash") } },
        )
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            if (!online) Surface(
                color = Color(0xFFFFF4C2), shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Text(
                    "📶 Offline — cash sales are saved and will update your sites when you're back online.",
                    color = Color(0xFF713F12), style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            // Big scan button
            Button(
                onClick = { scan() }, enabled = !charging,
                modifier = Modifier.fillMaxWidth().height(64.dp),
                shape = RoundedCornerShape(24.dp),
            ) { Text("Scan item", style = MaterialTheme.typography.titleLarge) }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { customDialog = true }, enabled = !charging) { Text("+ Custom amount") }
            }

            paidMsg?.let {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(it, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(14.dp))
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 4.dp)) }

            // Cart
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (cart.isEmpty() && paidMsg == null) {
                    item {
                        Text(
                            "Scan tags to add them. The cart shows on your card reader as you go.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp),
                        )
                    }
                }
                itemsIndexed(cart, key = { i, l -> (l.itemId ?: "custom") + i }) { i, l ->
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                        elevation = CardDefaults.cardElevation(0.dp),
                    ) {
                        Row(Modifier.padding(10.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            if (l.photo != null) {
                                AsyncImage(
                                    model = File(l.photo), contentDescription = null, contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)),
                                )
                            } else {
                                Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.secondaryContainer))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(l.name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(money(l.priceCents) + if (l.qty > 1) " each" else "", style = MaterialTheme.typography.bodySmall)
                            }
                            QtyButton("−", !charging) {
                                if (l.qty <= 1) cart.removeAt(i) else cart[i] = l.copy(qty = l.qty - 1)
                            }
                            Text("${l.qty}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 8.dp))
                            QtyButton("+", !charging) {
                                val max = l.itemId?.let { store.get(it)?.quantity } ?: 99
                                if (l.qty < max) cart[i] = l.copy(qty = l.qty + 1) else error = "Only $max in stock."
                            }
                        }
                    }
                }
            }

            // Totals + pay
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(26.dp),
                modifier = Modifier.padding(top = 6.dp, bottom = 12.dp).fillMaxWidth().doodleCard(variant = 2, corner = 26.dp, seed = 31),
            ) {
                Column(Modifier.padding(16.dp)) {
                    if (tax > 0) {
                        Row { Text("Subtotal", Modifier.weight(1f)); Text(money(subtotal)) }
                        Row { Text("Tax (${"%.3f".format(taxPct).trimEnd('0').trimEnd('.')}%)", Modifier.weight(1f)); Text(money(tax)) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Total · $count item(s)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text(money(total), style = MaterialTheme.typography.headlineMedium)
                    }
                    if (charging) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(CircleShape))
                        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        OutlinedButton(onClick = { cancelRequested = true }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) { Text("Cancel payment") }
                    } else {
                        Button(
                            onClick = { if (!online) offlineCard = true else charge() },
                            enabled = cart.isNotEmpty() && readerId != null,
                            modifier = Modifier.fillMaxWidth().height(58.dp).padding(top = 8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        ) { Text("Charge ${money(total)} on reader", style = MaterialTheme.typography.titleMedium) }
                        OutlinedButton(
                            onClick = { cashDialog = true }, enabled = cart.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        ) { Text("Paid in cash") }
                    }
                }
            }
        }
    }

    if (eventPrompt) {
        EventPickerDialog(
            onPicked = { id -> eventName = es.event(id)?.name; eventPrompt = false },
            onDismiss = { eventPrompt = false },
        )
    }

    if (customDialog) {
        var amt by remember { mutableStateOf("") }
        var label by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { customDialog = false },
            title = { Text("Custom amount") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(amt, { v -> amt = v.filter { it.isDigit() || it == '.' } }, label = { Text("Amount $") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                    OutlinedTextField(label, { label = it }, label = { Text("What it's for (optional)") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val c = ((amt.toDoubleOrNull() ?: 0.0) * 100).roundToLong()
                    if (c > 0) cart.add(CartLine(null, label.ifBlank { "Custom item" }, c, 1, null))
                    customDialog = false
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { customDialog = false }) { Text("Cancel") } },
        )
    }

    if (cashDialog) {
        AlertDialog(
            onDismissRequest = { cashDialog = false },
            title = { Text("Paid in cash: ${money(total)}?") },
            text = { Text("This marks the items as sold and updates your stock everywhere. No card is charged.") },
            confirmButton = {
                Button(onClick = {
                    cashDialog = false
                    scope.launch {
                        readerId?.let { rid -> withContext(Dispatchers.IO) { StripeTerminal.clearDisplay(store, rid) } }
                        recordSale("Cash", "cash")
                    }
                }) { Text("Yes, record sale") }
            },
            dismissButton = { TextButton(onClick = { cashDialog = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun QtyButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick, enabled = enabled, shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(36.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.titleMedium) }
    }
}
