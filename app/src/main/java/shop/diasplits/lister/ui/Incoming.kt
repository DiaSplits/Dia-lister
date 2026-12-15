package shop.diasplits.lister.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IncomingScreen(store: Store, onBack: () -> Unit, onLogin: () -> Unit, onOpenItem: (String) -> Unit) {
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
    LaunchedEffect(IncomingShare.pendingInvoice) {
        IncomingShare.pendingInvoice?.let { u -> IncomingShare.pendingInvoice = null; readInvoice(u) }
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val code = r.contents?.filter { it.isDigit() } ?: return@rememberLauncherForActivityResult
        val hit = lines.filter { it.status != "arrived" && (it.sku == code || it.sku.trimStart('0') == code.trimStart('0')) }.minByOrNull { it.orderDate }
        msg = if (hit == null) "No open order line has barcode $code." else {
            ss.update(hit.key) { it.copy(status = "arrived", arrivedQty = it.qty) }
            "✓ Checked in ${hit.qty}× ${hit.name.removeSuffix(" Pre Order")}"
        }
    }

    fun makeListing(l: SupplyLine) {
        val unit = if (l.landedCents > 0) l.landedCents else l.unitCents
        val item = Item(
            title = l.name.removeSuffix(" Pre Order").trim(),
            price = if (l.srpCents > 0) "%.2f".format(l.srpCents / 100.0) else "",
            brand = l.manufacturer,
            quantity = (if (l.arrivedQty > 0) l.arrivedQty else l.qty).coerceAtLeast(1),
            cost = "%.2f".format(unit / 100.0),
            searchQuery = l.name.removeSuffix(" Pre Order").take(80),
        )
        store.upsert(item)
        ss.update(l.key) { it.copy(itemId = item.id) }
        onOpenItem(item.id)
    }

    val open = lines.filter { it.status != "arrived" }
    val needMonth = open.filter { it.month.isBlank() }
    // Group items that share a release so you only set the month once.
    val needGroups = remember(needMonth) {
        val groups = mutableListOf<MutableList<SupplyLine>>()
        needMonth.forEach { l -> groups.firstOrNull { g -> SupplyStore.sameRelease(g[0], l) }?.add(l) ?: groups.add(mutableListOf(l)) }
        groups
    }
    val byMonth = open.filter { it.month.isNotBlank() }.groupBy { it.month }.toSortedMap()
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
                            Text(
                                "Tip: in Gmail, open a \"Ready for Shipment\" email, tap the invoice PDF → Share → DiaLister. The tariff + shipping get split over those items by price.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = { sync(full = true) }, enabled = busy == null) { Text("Re-read all orders") }
                        }
                        busy?.let {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                        msg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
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
                    val cost = ls.sumOf { (if (it.landedCents > 0) it.landedCents else it.unitCents) * it.qty }
                    val now = SupplyStore.thisMonth()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Text(
                            (if (month < now) "⏰ " else if (month == now) "📦 " else "") + SupplyStore.monthLabel(month),
                            style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                        )
                        Text("$units items · ${EventStore.money(cost)}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (month < now) Text("Past the estimate: scan these in when they arrive, or tap Arrived.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(ls, key = { it.key }) { l -> LineCard(l, onArrived = { ss.update(l.key) { it.copy(status = "arrived", arrivedQty = it.qty) } }, onList = { makeListing(l) }, onSetMonth = { setMonthFor = listOf(l) }) }
            }

            if (arrived.isNotEmpty()) {
                item {
                    TextButton(onClick = { showArrived = !showArrived }) { Text((if (showArrived) "Hide" else "Show") + " arrived (${arrived.size})") }
                }
                if (showArrived) items(arrived, key = { it.key }) { l ->
                    LineCard(l, onArrived = null, onList = if (l.itemId.isBlank()) ({ makeListing(l) }) else ({ onOpenItem(l.itemId) }), onSetMonth = null)
                }
            }
        }
    }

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

@Composable
private fun LineCard(l: SupplyLine, onArrived: (() -> Unit)?, onList: (() -> Unit)?, onSetMonth: (() -> Unit)?) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (l.image.isNotBlank()) {
                AsyncImage(l.image, null, contentScale = ContentScale.Crop, modifier = Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)))
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("${l.qty}× ${l.name.removeSuffix(" Pre Order")}", fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val unit = if (l.landedCents > 0) l.landedCents else l.unitCents
                Text(
                    "${EventStore.money(unit)} each" + (if (l.landedCents > 0) " with tariff + shipping" else "") +
                        (if (l.srpCents > 0) " · SRP ${EventStore.money(l.srpCents)}" else ""),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    listOfNotNull(
                        l.series.takeIf { it.isNotBlank() },
                        l.release.takeIf { it.isNotBlank() && l.arrival.isNotBlank() && it != l.arrival }?.let { "releases ${SupplyStore.monthLabel(it)}" },
                        l.dateNote.takeIf { it.isNotBlank() },
                        when (l.status) { "shipped" -> "🚚 shipped"; "arrived" -> "✓ arrived"; else -> null },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    onArrived?.let { TextButton(onClick = it) { Text("Arrived") } }
                    onList?.let { TextButton(onClick = it) { Text(if (l.itemId.isBlank()) "Make listing" else "Open listing") } }
                    onSetMonth?.let { TextButton(onClick = it) { Text("Month") } }
                }
            }
        }
    }
}
