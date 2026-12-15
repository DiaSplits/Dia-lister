package shop.diasplits.lister.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shop.diasplits.lister.EventStore
import shop.diasplits.lister.Item
import shop.diasplits.lister.K
import shop.diasplits.lister.Store
import shop.diasplits.lister.SupplyLine
import shop.diasplits.lister.SupplyStore
import shop.diasplits.lister.Unity

/** A shared invoice waiting to be read when this screen opens. */
object IncomingShare { var pendingInvoice by mutableStateOf<Uri?>(null) }

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun IncomingScreen(store: Store, onBack: () -> Unit, onLogin: () -> Unit, onOpenItem: (String) -> Unit, onBuyeeLogin: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ss = remember { SupplyStore.get(ctx) }
    val lines by ss.lines.collectAsState()
    var busy by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var setMonthFor by remember { mutableStateOf<List<SupplyLine>?>(null) }
    var showArrived by remember { mutableStateOf(false) }
    val connected = store.bool(K.UNITY_CONNECTED, false)

    fun sync(full: Boolean) {
        if (busy != null) return
        busy = "Starting…"; msg = null
        scope.launch {
            msg = try { Unity.sync(ctx, full) { p -> busy = p } } catch (e: Unity.NotLoggedIn) { "${e.message}" } catch (e: Exception) { "Sync stopped: ${e.message}" }
            busy = null
        }
    }
    fun readInvoice(u: Uri) {
        busy = "Reading the invoice…"; msg = null
        scope.launch {
            msg = withContext(Dispatchers.IO) { runCatching { Unity.applyInvoice(ctx, u) }.getOrElse { "Couldn't read it: ${it.message}" } }
            busy = null
        }
    }
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { readInvoice(it) } }
    var fileShipments by remember { mutableStateOf<List<Unity.FileShipment>?>(null) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        u?.let { msg = null; fileShipments = runCatching { Unity.readInvoicesFile(ctx, it) }.getOrElse { e -> msg = e.message; null } }
    }
    LaunchedEffect(IncomingShare.pendingInvoice) {
        IncomingShare.pendingInvoice?.let { u -> IncomingShare.pendingInvoice = null; readInvoice(u) }
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val code = r.contents?.filter { it.isDigit() } ?: return@rememberLauncherForActivityResult
        val hits = lines.filter { it.sku == code || it.sku.trimStart('0') == code.trimStart('0') }
        msg = if (hits.isEmpty()) "No UNiTY order has barcode $code." else hits.joinToString("\n") { h ->
            "${h.qty}× ${h.name.removeSuffix(" Pre Order")}: " + when (h.status) {
                "arrived" -> "✓ on a paid invoice, received"
                "shipped" -> "invoiced, waiting for payment / pickup"
                else -> "ordered, not invoiced yet"
            }
        }
    }

    fun makeListing(l: SupplyLine) {
        val unit = if (l.landedCents > 0) l.landedCents else l.unitCents
        // Already listed (same box barcode)? Add these to that listing instead of making a new one.
        val existing = store.items.value.filter { it.barcode.isNotBlank() && it.barcode == l.sku }.maxByOrNull { it.createdAt }
        if (existing != null) {
            scope.launch {
                val units = (if (l.arrivedQty > 0) l.arrivedQty else l.qty).coerceAtLeast(1)
                msg = shop.diasplits.lister.Restock.add(ctx, existing.id, units, unit)
                ss.update(l.key) { it.copy(itemId = existing.id) }
                onOpenItem(existing.id)
            }
            return
        }
        val item = Item(
            title = l.name.removeSuffix(" Pre Order").trim(),
            price = if (l.srpCents > 0) "%.2f".format(l.srpCents / 100.0) else "",
            brand = l.manufacturer,
            quantity = (if (l.arrivedQty > 0) l.arrivedQty else l.qty).coerceAtLeast(1),
            cost = "%.2f".format(unit / 100.0),
            searchQuery = l.name.removeSuffix(" Pre Order").take(80),
            barcode = l.sku,
        )
        store.upsert(item)
        ss.update(l.key) { it.copy(itemId = item.id) }
        onOpenItem(item.id)
    }

    // Maki lots: make one listing at a time as you unpack, or the rest as one bulk listing.
    fun unpackOne(l: SupplyLine) {
        val unit = if (l.landedCents > 0) l.landedCents else l.unitCents
        val item = Item(searchQuery = "${l.series.ifBlank { l.name }} merch, from Maki's lot", quantity = 1, cost = "%.2f".format(unit / 100.0))
        store.upsert(item)
        ss.update(l.key) { it.copy(listed = it.listed + 1) }
        onOpenItem(item.id)
    }
    fun restAsBulk(l: SupplyLine) {
        val left = (l.qty - l.listed).coerceAtLeast(1)
        val unit = if (l.landedCents > 0) l.landedCents else l.unitCents
        val item = Item(title = "${l.series.ifBlank { l.name }} merch (assorted)", quantity = left, cost = "%.2f".format(unit / 100.0),
            searchQuery = "${l.series} assorted merch, from Maki's lot")
        store.upsert(item)
        ss.update(l.key) { it.copy(listed = it.qty, itemId = item.id) }
        onOpenItem(item.id)
    }
    @Composable
    fun OrderLine(l: SupplyLine) = when (l.source) {
        "UNiTY" -> LineCard(l, onArrived = null, onList = { makeListing(l) }, onSetMonth = { setMonthFor = listOf(l) })
        "Maki" -> LineCard(l,
            onArrived = if (l.status != "arrived") ({ ss.update(l.key) { it.copy(status = "arrived", arrivedQty = it.qty) } }) else null,
            onList = null, onSetMonth = { setMonthFor = listOf(l) },
            extra = if (l.status == "arrived" && l.listed < l.qty) listOf(
                "Unpack one (${l.qty - l.listed} left)" to { unpackOne(l) },
                "Rest as one listing" to { restAsBulk(l) },
            ) else emptyList())
        else -> LineCard(l,
            onArrived = if (l.status != "arrived") ({ ss.update(l.key) { it.copy(status = "arrived", arrivedQty = 1) } }) else null,
            onList = { makeListing(l) }, onSetMonth = null)
    }

    val open = lines.filter { it.status != "arrived" }
    val needMonth = open.filter { it.source == "UNiTY" && it.month.isBlank() }
    // Group items that share a release so you only set the month once.
    val needGroups = remember(needMonth) {
        val groups = mutableListOf<MutableList<SupplyLine>>()
        needMonth.forEach { l -> groups.firstOrNull { g -> SupplyStore.sameRelease(g[0], l) }?.add(l) ?: groups.add(mutableListOf(l)) }
        groups
    }
    val byMonth = open.filter { it.month.isNotBlank() }.groupBy { it.month }.toSortedMap()
    val shipments by ss.shipments.collectAsState()
    var picks by remember { mutableStateOf(shop.diasplits.lister.Picks.load(store)) }
    var editSources by remember { mutableStateOf<String?>(null) }
    fun findIdeas(shots: List<android.net.Uri>) {
        busy = "Looking for buy ideas…"; msg = null
        scope.launch {
            msg = runCatching { shop.diasplits.lister.Picks.run(ctx, shots) { busy = it } }.getOrElse { "Buy ideas: ${it.message}" }
            picks = shop.diasplits.lister.Picks.load(store); busy = null
        }
    }
    val pickShots = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> if (uris.isNotEmpty()) findIdeas(uris) }
    var lotRows by remember { mutableStateOf<List<shop.diasplits.lister.Suppliers.LotRow>?>(null) }
    val pickLot = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            busy = "Reading Maki's list…"; msg = null
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { shop.diasplits.lister.Suppliers.readLot(ctx, uris) } }
                r.onSuccess { lotRows = it }.onFailure { msg = "Couldn't read it: ${it.message}" }
                busy = null
            }
        }
    }
    var tariffText by remember { mutableStateOf(store.str(K.TARIFF_PCT)) }
    var editTariff by remember { mutableStateOf(false) }
    // Tariff rate: yours if you set one, otherwise learned from the shipment invoices you've added.
    val learned = remember(shipments, lines) {
        val byKey = lines.associateBy { it.key }
        val value = shipments.sumOf { s -> s.keys.sumOf { k -> byKey[k]?.let { it.unitCents * it.qty } ?: 0L } }
        val tariff = shipments.sumOf { it.tariffCents }
        if (value > 0 && tariff > 0) tariff * 100.0 / value else null
    }
    val tariffPct = tariffText.toDoubleOrNull() ?: learned
    // Next shipment: anything past its month that hasn't come yet, plus the earliest upcoming month.
    val now = SupplyStore.thisMonth()
    val nextMonth = byMonth.keys.firstOrNull { it >= now }
    val nextLines = open.filter { it.source == "UNiTY" && it.status == "ordered" && it.month.isNotBlank() && (it.month < now || it.month == nextMonth) }
    val arrived = lines.filter { it.status == "arrived" }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = diaBarColors(),
                title = { Text("On the way") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.padding(top = 6.dp).fillMaxWidth().doodleCard(variant = 1, seed = 71),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("UNiTY orders", style = MaterialTheme.typography.titleMedium)
                        if (!connected) {
                            Text("Log in to UNiTY once and the app imports your orders and looks up each item's release and US arrival month.", style = MaterialTheme.typography.bodySmall)
                            Button(onClick = onLogin, modifier = Modifier.fillMaxWidth()) { Text("Log in to UNiTY") }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { sync(full = lines.isEmpty()) }, enabled = busy == null, modifier = Modifier.weight(1f)) { Text("Sync orders") }
                                OutlinedButton(onClick = { scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.PRODUCT_CODE_TYPES).setPrompt("Scan the box barcode").setBeepEnabled(true).setOrientationLocked(false)) }, modifier = Modifier.weight(1f)) { Text("Check in") }
                            }
                            OutlinedButton(onClick = { pickPdf.launch(arrayOf("application/pdf")) }, enabled = busy == null, modifier = Modifier.fillMaxWidth()) {
                                Text("Add shipment invoice (PDF)")
                            }
                            OutlinedButton(onClick = { pickFile.launch(arrayOf("application/json", "text/plain", "*/*")) }, enabled = busy == null, modifier = Modifier.fillMaxWidth()) {
                                Text("Import invoices file")
                            }
                            Text(
                                "Only items on a UNiTY invoice you've paid and picked up count as arrived. In Gmail, open the \"Your Orders has been invoiced\" email, tap the PDF → Share → DiaLister, then tap Paid & picked up below once you have it.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row {
                                TextButton(onClick = { sync(full = true) }, enabled = busy == null) { Text("Re-read all orders") }
                                TextButton(onClick = {
                                    busy = "Looking for photos…"; msg = null
                                    scope.launch { msg = runCatching { Unity.findImages(ctx) { p -> busy = p } }.getOrElse { "Photo search stopped: ${it.message}" }; busy = null }
                                }, enabled = busy == null) { Text("🖼️ Find missing photos") }
                            }
                        }
                        busy?.let {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                        msg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    }
                }
            }

            item {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("🛒 Buy ideas", style = MaterialTheme.typography.titleMedium)
                        val last = shop.diasplits.lister.Picks.lastRun(store)
                        Text(
                            if (last == 0L) "Each week the app reads what your suppliers are offering and picks what matches the series that sell for you."
                            else "Updated ${shop.diasplits.lister.EventStore.dayLabel(last)} · refreshes weekly",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        picks.forEach { p ->
                            Column(Modifier.fillMaxWidth().clickable(enabled = p.url.startsWith("http")) {
                                runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(p.url))) }
                            }.padding(vertical = 4.dp)) {
                                Text((if (p.strength == "high") "⭐ " else "") + p.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(listOf(p.supplier, p.price).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                Text(p.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        shop.diasplits.lister.Picks.skipped(store).takeIf { it.isNotBlank() && picks.isNotEmpty() }?.let {
                            Text("🙅 $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { findIdeas(emptyList()) }, enabled = busy == null) { Text("Find ideas now") }
                            OutlinedButton(onClick = { pickShots.launch("image/*") }, enabled = busy == null) { Text("📷 From promo emails") }
                            TextButton(onClick = { editSources = shop.diasplits.lister.Picks.sourcesText(store) }) { Text("Suppliers…") }
                        }
                    }
                }
            }
            item {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Other suppliers", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = { pickLot.launch("image/*") }, enabled = busy == null, modifier = Modifier.fillMaxWidth()) { Text("＋ Add Maki order (screenshot of her list)") }
                        if (store.bool(K.BUYEE_CONNECTED, false)) OutlinedButton(onClick = {
                            busy = "Opening Buyee…"; msg = null
                            scope.launch { msg = runCatching { shop.diasplits.lister.Suppliers.syncBuyee(ctx) { busy = it } }.getOrElse { "Buyee: ${it.message}" }; busy = null }
                        }, enabled = busy == null, modifier = Modifier.fillMaxWidth()) { Text("Sync Buyee") }
                        else OutlinedButton(onClick = onBuyeeLogin, modifier = Modifier.fillMaxWidth()) { Text("Log in to Buyee") }
                    }
                }
            }

            // Maki lots that arrived but aren't all listed yet.
            val toUnpack = lines.filter { it.source == "Maki" && it.status == "arrived" && it.listed < it.qty }
            if (toUnpack.isNotEmpty()) {
                item { Text("To unpack (${toUnpack.sumOf { it.qty - it.listed }} items)", style = MaterialTheme.typography.titleMedium) }
                items(toUnpack, key = { "u-" + it.key }) { l -> OrderLine(l) }
            }
            // Other orders without a month.
            val undated = open.filter { it.source != "UNiTY" && it.month.isBlank() }
            if (undated.isNotEmpty()) {
                item { Text("Ordered (no date yet)", style = MaterialTheme.typography.titleMedium) }
                items(undated, key = { "n-" + it.key }) { l -> OrderLine(l) }
            }

            if (nextLines.isNotEmpty()) item {
                val sub = nextLines.sumOf { it.unitCents * it.qty }
                val tariff = tariffPct?.let { Math.round(sub * it / 100.0) }
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.padding(top = 6.dp).fillMaxWidth().doodleCard(variant = 3, corner = 24.dp, seed = 91),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Next UNiTY shipment" + (nextMonth?.let { " · est. ${SupplyStore.monthLabel(it)}" } ?: ""), style = MaterialTheme.typography.titleMedium)
                        Text(EventStore.money(sub + (tariff ?: 0)), style = MaterialTheme.typography.displaySmall)
                        Text("${nextLines.sumOf { it.qty }} items · ${EventStore.money(sub)} wholesale", style = MaterialTheme.typography.bodySmall)
                        Text(
                            if (tariff != null) "+ ${EventStore.money(tariff)} tariff estimate (~${"%.1f".format(tariffPct)}%${if (tariffText.toDoubleOrNull() == null) ", from your past invoices" else ""}) · pick-up, no shipping"
                            else "+ tariff surcharge (set an estimate below) · pick-up, no shipping",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (nextLines.any { it.month < now }) Text("Includes items past their estimated month that haven't come yet.", style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = { editTariff = true }) { Text(if (tariffText.isBlank()) "Set tariff estimate %" else "Tariff estimate: $tariffText%") }
                    }
                }
            }

            if (shipments.isNotEmpty()) item {
                Text("Invoices", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    shipments.sortedByDescending { it.date }.take(if (showArrived) 50 else 4).forEach { sh ->
                        val its = lines.filter { it.shipment == sh.id }
                        Surface(color = if (sh.received) MaterialTheme.colorScheme.surfaceContainerHighest else Color(0xFFFFF0B3), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(sh.label.ifBlank { "Invoice" }, fontWeight = FontWeight.SemiBold, color = if (sh.received) Color.Unspecified else Color(0xFF5C3A00))
                                    Text("${its.sumOf { it.arrivedQty.takeIf { q -> q > 0 } ?: it.qty }} items · " + if (sh.received) "✓ paid & picked up" else "invoiced, not received yet",
                                        style = MaterialTheme.typography.labelSmall, color = if (sh.received) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF7A4B00))
                                }
                                TextButton(onClick = { Unity.setReceived(ctx, sh.id, !sh.received) }) { Text(if (sh.received) "Undo" else "Paid & picked up") }
                            }
                        }
                    }
                }
            }

            if (needGroups.isNotEmpty()) {
                item {
                    Text("Needs a month (${needGroups.size})", style = MaterialTheme.typography.titleMedium)
                    Text("UNiTY's page for these is gone. Set the month once per group; items from the same release are grouped together.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(
                        onClick = {
                            busy = "Searching online…"; msg = null
                            scope.launch {
                                msg = withContext(Dispatchers.IO) { Unity.webMonths(ctx) { p -> busy = p } }
                                busy = null
                            }
                        },
                        enabled = busy == null, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    ) { Text("✨ Find release months online") }
                }
                items(needGroups, key = { it.first().key + "-g" }) { g ->
                    Surface(color = Color(0xFFFFF0B3), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                g.take(4).forEach { Text("${it.qty}× ${it.name.removeSuffix(" Pre Order")}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF5C3A00), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                if (g.size > 4) Text("+ ${g.size - 4} more", style = MaterialTheme.typography.bodySmall, color = Color(0xFF5C3A00))
                                Text("Order #${g.first().orderNo}", style = MaterialTheme.typography.labelSmall, color = Color(0xFF7A4B00))
                            }
                            TextButton(onClick = { setMonthFor = g }) { Text("Set month") }
                        }
                    }
                }
            }

            if (byMonth.isEmpty() && needGroups.isEmpty() && connected && busy == null) item {
                CuteEmpty("Nothing on the way", "Tap Sync orders to bring in your UNiTY orders.")
            }

            byMonth.forEach { (month, ls) ->
                item(key = "h-$month") {
                    val units = ls.sumOf { it.qty }
                    val cost = ls.sumOf { l ->
                        if (l.landedCents > 0) l.landedCents * l.qty
                        else l.unitCents * l.qty + (tariffPct?.let { Math.round(l.unitCents * l.qty * it / 100.0) } ?: 0L)
                    }
                    val now = SupplyStore.thisMonth()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Text(
                            (if (month < now) "⏰ " else if (month == now) "📦 " else "") + SupplyStore.monthLabel(month),
                            style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                        )
                        Text("$units items · ${EventStore.money(cost)}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (month < now) Text("Past the estimate: these count as arrived once they're on an invoice you've paid and picked up.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(ls, key = { it.key }) { l -> OrderLine(l) }
            }

            if (arrived.isNotEmpty()) {
                item {
                    TextButton(onClick = { showArrived = !showArrived }) { Text((if (showArrived) "Hide" else "Show") + " arrived (${arrived.size})") }
                }
                if (showArrived) items(arrived, key = { it.key }) { l ->
                    if (l.source == "Maki") OrderLine(l)
                    else LineCard(l, onArrived = null, onList = if (l.itemId.isBlank()) ({ makeListing(l) }) else ({ onOpenItem(l.itemId) }), onSetMonth = null)
                }
            }
        }
    }

    editSources?.let { txt ->
        var t by remember { mutableStateOf(txt) }
        AlertDialog(
            onDismissRequest = { editSources = null },
            title = { Text("Supplier pages to check") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("One per line: Name | website. The app reads each site's front page and its new / pre-order / sale pages every week.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(t, { t = it }, minLines = 4, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { shop.diasplits.lister.Picks.setSources(store, t); editSources = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editSources = null }) { Text("Cancel") } },
        )
    }

    lotRows?.let { rows ->
        var extra by remember(rows) { mutableStateOf("") }
        var month by remember(rows) { mutableStateOf("") }
        var note by remember(rows) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { lotRows = null },
            title = { Text("Maki's order") },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rows.forEach { r -> Text("${r.series}: ${r.qty} × ${EventStore.money(r.eachCents)}", style = MaterialTheme.typography.bodySmall) }
                    Text("Total ${rows.sumOf { it.qty }} items · ${EventStore.money(rows.sumOf { it.qty * it.eachCents })}", fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(extra, { v -> extra = v.filter { it.isDigit() || it == '.' } }, label = { Text("Shipping + PayPal fees $ (optional)") }, singleLine = true)
                    OutlinedTextField(month, { month = it }, label = { Text("Expected (e.g. Feb 2027, optional)") }, singleLine = true)
                    OutlinedTextField(note, { note = it }, label = { Text("Note (optional)") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val m = SupplyStore.parseMonth(month)
                    msg = shop.diasplits.lister.Suppliers.addLot(ctx, rows, Math.round((extra.toDoubleOrNull() ?: 0.0) * 100), m, note.trim())
                    lotRows = null
                }) { Text("Save order") }
            },
            dismissButton = { TextButton(onClick = { lotRows = null }) { Text("Cancel") } },
        )
    }

    fileShipments?.let { list ->
        val chosen = remember(list) { androidx.compose.runtime.mutableStateListOf<String>().apply { addAll(list.filter { it.paid }.map { it.id }) } }
        var undo by remember(list) { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { fileShipments = null },
            title = { Text("Import ${list.size} invoices") },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Ticked = paid and picked up, so those items count as arrived. Unticked ones are saved as invoiced only.", style = MaterialTheme.typography.bodySmall)
                    list.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Checkbox(f.id in chosen, { on -> if (on) chosen.add(f.id) else chosen.remove(f.id) })
                            Column {
                                Text(f.label, fontWeight = FontWeight.SemiBold)
                                Text("${f.lines.sumOf { it.qty }} items" + (if (f.note.isNotBlank()) " · ${f.note}" else ""), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(undo, { undo = it })
                        Text("Also put back items marked arrived without an invoice", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val l = list; val c = chosen.toSet(); val u = undo
                    fileShipments = null
                    msg = runCatching { Unity.importInvoices(ctx, l, c, u) }.getOrElse { "Import failed: ${it.message}" }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { fileShipments = null }) { Text("Cancel") } },
        )
    }

    if (editTariff) AlertDialog(
        onDismissRequest = { editTariff = false },
        title = { Text("Tariff estimate") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Percent of the wholesale total that UNiTY adds as a tariff surcharge. " +
                        (learned?.let { "Your past invoices average about ${"%.1f".format(it)}%. " } ?: "") +
                        "Leave blank to use your invoices.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(tariffText, { v -> tariffText = v.filter { it.isDigit() || it == '.' }.take(5) }, singleLine = true, label = { Text("%") })
            }
        },
        confirmButton = { TextButton(onClick = { store.setStr(K.TARIFF_PCT, tariffText); editTariff = false }) { Text("Save") } },
    )

    setMonthFor?.let { group ->
        var text by remember(group) { mutableStateOf(group.first().month.ifBlank { SupplyStore.nextMonth() }) }
        AlertDialog(
            onDismissRequest = { setMonthFor = null },
            title = { Text("Arrival month") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("For ${group.size} item${if (group.size == 1) "" else "s"}. Type it like 2027-05 or May 2027.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val m = Regex("^(20\\d\\d)-(\\d{1,2})$").find(text.trim())?.let { "%s-%02d".format(it.groupValues[1], it.groupValues[2].toInt()) }
                        ?: SupplyStore.parseMonth(text)
                    if (m.isNotBlank()) {
                        val keys = group.map { it.key }.toSet()
                        ss.updateAll { l -> if (l.key in keys) l.copy(arrival = m, dateNote = "Set by you") else l }
                    }
                    setMonthFor = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { setMonthFor = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun LineCard(l: SupplyLine, onArrived: (() -> Unit)?, onList: (() -> Unit)?, onSetMonth: (() -> Unit)?, extra: List<Pair<String, () -> Unit>> = emptyList()) {
    val ctx = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                if (l.image.isNotBlank()) {
                    AsyncImage(l.image, null, contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)))
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("${l.qty}× ${l.name.removeSuffix(" Pre Order")}", fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val unit = if (l.landedCents > 0) l.landedCents else l.unitCents
                    Text(
                        "${EventStore.money(unit)} each" + (if (l.landedCents > 0) " with tariff + shipping" else "") +
                            (if (l.srpCents > 0) " · SRP ${EventStore.money(l.srpCents)}" else ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val info = listOfNotNull(
                        l.source.takeIf { it != "UNiTY" },
                        l.series.takeIf { it.isNotBlank() && l.source != "Maki" },
                        if (l.source == "Maki" && l.listed > 0) "${l.listed} of ${l.qty} listed" else null,
                        l.tracking.takeIf { it.isNotBlank() }?.let { "tracking $it" },
                        l.release.takeIf { it.isNotBlank() && l.arrival.isNotBlank() && it != l.arrival }?.let { "releases ${SupplyStore.monthLabel(it)}" },
                        l.dateNote.takeIf { it.isNotBlank() },
                        when (l.status) { "shipped" -> "🚚 shipped"; "arrived" -> "✓ arrived"; else -> null },
                    ).joinToString(" · ")
                    if (info.isNotBlank()) Text(info, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // Buttons wrap onto a second line instead of squeezing.
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            ) {
                onArrived?.let { TextButton(onClick = it) { Text("Received", maxLines = 1) } }
                extra.forEach { (label, act) -> TextButton(onClick = act) { Text(label, maxLines = 1) } }
                onList?.let { TextButton(onClick = it) { Text(if (l.itemId.isBlank()) "Make listing" else "Open listing", maxLines = 1) } }
                onSetMonth?.let { TextButton(onClick = it) { Text("Month", maxLines = 1) } }
                if (l.image.isNotBlank()) TextButton(onClick = { Unity.rejectImage(ctx, l.sku, l.image) }) { Text("✕ Wrong photo", maxLines = 1) }
            }
        }
    }
}
