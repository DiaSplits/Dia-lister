package shop.diasplits.lister.ui

import androidx.compose.foundation.background
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import shop.diasplits.lister.Barcodes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import shop.diasplits.lister.R
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import shop.diasplits.lister.Item
import shop.diasplits.lister.K
import shop.diasplits.lister.ListingState
import shop.diasplits.lister.Platform
import shop.diasplits.lister.PlatformListing
import shop.diasplits.lister.Store
import shop.diasplits.lister.SyncEngine
import java.io.File

@Composable
fun InventoryScreen(
    store: Store, onNew: () -> Unit, onOpen: (String) -> Unit, onSettings: () -> Unit,
    onCheckout: () -> Unit = {}, onEvents: () -> Unit = {},
) {
    val allItems by store.items.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var syncing by remember { mutableStateOf(false) }
    var filter by remember { mutableIntStateOf(0) }
    var lastMsg by remember { mutableStateOf(store.str(K.LAST_SYNC_MSG)) }
    var scannedId by remember { mutableStateOf<String?>(null) }
    var scanMiss by remember { mutableStateOf<String?>(null) }
    var marketMsg by remember { mutableStateOf<String?>(null) }
    var marketBusy by remember { mutableStateOf(false) }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val code = r.contents ?: return@rememberLauncherForActivityResult
        val hit = Barcodes.find(store.items.value, code)
        marketMsg = null
        if (hit != null) scannedId = hit.id else scanMiss = code
    }
    fun scan() {
        scanner.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.CODE_128, ScanOptions.QR_CODE)
                .setPrompt("Scan an item's barcode")
                .setBeepEnabled(true)
                .setOrientationLocked(false),
        )
    }

    val live = allItems.count { !it.sold }
    val soldUnits = allItems.sumOf { it.soldCount }
    val needsAction = allItems.count { i -> i.platforms.values.any { it.state == ListingState.NEEDS_DELIST || it.state == ListingState.ERROR } }

    fun refresh() {
        if (syncing) return
        syncing = true
        scope.launch {
            lastMsg = try { SyncEngine.run(ctx) } catch (e: Exception) { "Check failed: ${e.message}" }
            syncing = false
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onNew,
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("New listing") },
            )
        },
    ) { pad ->
        val shown = allItems.filter { item ->
            when (filter) {
                0 -> !item.sold
                1 -> item.sold
                2 -> item.platforms.values.any { it.state == ListingState.NEEDS_DELIST || it.state == ListingState.ERROR }
                else -> true
            }
        }
        LazyColumn(
            modifier = Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 110.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header: logo, greeting, round buttons
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(R.drawable.ic_launcher_fg),
                        contentDescription = "DiaSplits",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(52.dp).clip(CircleShape).background(Color.White),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Hi, Dia", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            "Your DiaSplits shop",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    RoundButton(Icons.Filled.ShoppingCart, "Market checkout") { onCheckout() }
                    Spacer(Modifier.width(10.dp))
                    RoundButton(Icons.Filled.Refresh, "Check for sales now") { refresh() }
                    Spacer(Modifier.width(10.dp))
                    RoundButton(Icons.Filled.Settings, "Settings", onSettings)
                }
            }

            // Big pink summary card
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(20.dp)) {
                        Text("Live right now", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                        Text("$live", style = MaterialTheme.typography.displayMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                            MiniStat("Sold", "$soldUnits", Modifier.weight(1f))
                            MiniStat("Needs action", "$needsAction", Modifier.weight(1f))
                        }
                        if (syncing) {
                            LinearProgressIndicator(
                                Modifier.fillMaxWidth().padding(top = 12.dp).clip(CircleShape),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = Color.White.copy(alpha = 0.5f),
                            )
                        } else if (lastMsg.isNotBlank()) {
                            Text(
                                lastMsg,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                    }
                }
            }

            // Shows & events
            item {
                val es = remember { shop.diasplits.lister.EventStore.get(ctx) }
                val evs by es.events.collectAsState()
                val cur = es.currentEvent()
                var receiptMsg by remember { mutableStateOf<String?>(null) }
                val scanner = shop.diasplits.lister.ui.rememberReceiptScanner(store, { es.currentEvent()?.id }) { receiptMsg = it }
                Surface(
                    onClick = onEvents,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Shows & events", style = MaterialTheme.typography.titleMedium)
                            Text(
                                cur?.let { "Selling at ${it.name} today" } ?: if (evs.isEmpty()) "Sales, costs and reports for each show" else "${evs.size} event(s) · tap to see totals",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (cur != null) {
                            TextButton(onClick = { scanner.camera() }) { Text("📷 Receipt") }
                        }
                        Text("›", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
                receiptMsg?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
                }
            }

            // Section title + filter pills
            item {
                Text("Your listings", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
            }
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("Active", "Sold", "Needs action ($needsAction)", "All").forEachIndexed { i, l ->
                        Pill(l, filter == i) { filter = i }
                    }
                }
            }

            if (shown.isEmpty()) {
                item {
                    Text(
                        if (allItems.isEmpty()) "No listings yet. Tap New listing to snap or pick a photo." else "Nothing here yet.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            } else {
                items(shown, key = { it.id }) { item -> ItemCard(item) { onOpen(item.id) } }
            }
        }
    }
    scannedId?.let { id ->
        val item = allItems.firstOrNull { it.id == id }
        if (item == null) { scannedId = null; return@let }
        AlertDialog(
            onDismissRequest = { if (!marketBusy) scannedId = null },
            title = { Text(item.title.ifBlank { "Item" }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item.photos.firstOrNull()?.let {
                        AsyncImage(
                            model = File(it), contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(18.dp)),
                        )
                    }
                    Text(
                        (if (item.price.isNotBlank()) "$${item.price}" else "No price") +
                            if (item.sold) " · Sold out" else " · ${item.quantity} in stock",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (marketBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    marketMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                }
            },
            confirmButton = {
                if (marketMsg == null && !item.sold) {
                    Button(enabled = !marketBusy, onClick = {
                        marketBusy = true
                        scope.launch {
                            val r = try {
                                SyncEngine.notePendingInPerson(store, id)
                                SyncEngine.markSold(ctx, id, null, "")
                            } catch (e: Exception) { "Couldn't update: ${e.message}" }
                            marketMsg = "✓ Sold 1. " + r.substringAfter(" — ", r)
                            marketBusy = false
                        }
                    }) { Text("Sold 1") }
                } else {
                    Button(enabled = !marketBusy, onClick = { scannedId = null; marketMsg = null; scan() }) { Text("Scan next") }
                }
            },
            dismissButton = {
                TextButton(enabled = !marketBusy, onClick = { scannedId = null; marketMsg = null }) { Text("Close") }
            },
        )
    }

    scanMiss?.let { code ->
        AlertDialog(
            onDismissRequest = { scanMiss = null },
            title = { Text("Not found") },
            text = { Text("No item in DiaLister has the code $code.") },
            confirmButton = { Button(onClick = { scanMiss = null; scan() }) { Text("Scan again") } },
            dismissButton = { TextButton(onClick = { scanMiss = null }) { Text("Close") } },
        )
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.size(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = label) }
    }
}

@Composable
private fun MiniStat(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(color = Color.White.copy(alpha = 0.55f), shape = RoundedCornerShape(18.dp), modifier = modifier) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(value, style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) c.primary else Color.Transparent,
        contentColor = if (selected) c.onPrimary else c.primary,
        border = BorderStroke(1.5.dp, c.primary),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemCard(item: Item, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        elevation = CardDefaults.cardElevation(0.dp),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val photo = item.photos.firstOrNull()
            if (photo != null) {
                AsyncImage(
                    model = File(photo),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(76.dp).clip(RoundedCornerShape(18.dp)),
                )
            } else {
                Box(
                    Modifier.size(76.dp).clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.title.ifBlank { "(untitled)" },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val priceText = if (item.price.isNotBlank()) "$${item.price}" else "No price"
                Text(
                    when {
                        item.sold && item.soldCount > 1 -> "$priceText · Sold out (${item.soldCount})"
                        item.sold -> "$priceText · Sold ${item.soldOn?.let { "on ${it.label}" } ?: "in person"}"
                        item.quantity > 1 || item.soldCount > 0 ->
                            "$priceText · ${item.quantity} left" + (if (item.soldCount > 0) " · ${item.soldCount} sold" else "")
                        else -> priceText
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Platform.values().forEach { p ->
                        val l = item.listing(p)
                        if (l.state != ListingState.NONE) StatusPill(p, l)
                    }
                }
            }
        }
    }
}

@Composable
fun StatusPill(p: Platform, l: PlatformListing) {
    val (bg, fg) = when (l.state) {
        ListingState.LISTED -> Color(0xFFD7F2DF) to Color(0xFF14532D)
        ListingState.SOLD -> Color(0xFFFFD9E0) to Color(0xFF9F1239)
        ListingState.NEEDS_DELIST, ListingState.ERROR -> Color(0xFFFFE0C2) to Color(0xFF9A3412)
        ListingState.POSTING -> Color(0xFFFFF4C2) to Color(0xFF713F12)
        else -> Color(0xFFF5EBED) to Color(0xFF6E4A51)
    }
    Text(
        "${p.short}: ${l.state.label}",
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = fg,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 10.dp, vertical = 3.dp),
    )
}
