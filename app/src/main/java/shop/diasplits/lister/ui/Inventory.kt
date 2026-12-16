@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package shop.diasplits.lister.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.async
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
    onCheckout: () -> Unit = {}, onEvents: () -> Unit = {}, onIncoming: () -> Unit = {}, onRevenue: () -> Unit = {}, onInsights: () -> Unit = {},
) {
    val allItems by store.items.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var syncing by remember { mutableStateOf(false) }
    var filter by remember { mutableIntStateOf(0) }
    var lastMsg by remember { mutableStateOf(store.str(K.LAST_SYNC_MSG)) }
    var update by remember { mutableStateOf<shop.diasplits.lister.Updater.Update?>(null) }
    var showUpdate by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        update = withContext(Dispatchers.IO) { runCatching { shop.diasplits.lister.Updater.check(ctx) }.getOrNull() }
    }

    val live = allItems.count { !it.sold }
    val soldUnits = allItems.sumOf { it.soldCount }
    val needsAction = allItems.count { i -> i.platforms.values.any { it.state == ListingState.NEEDS_DELIST || it.state == ListingState.ERROR } }
    val toRelist = allItems.count { it.needsRelist.isNotEmpty() }
    val staleDays = remember { store.str(K.STALE_DAYS).toIntOrNull() ?: 30 }
    val oldCount = allItems.count { !it.sold && staleDays > 0 && it.ageDays >= staleDays }
    var shipMsg by remember { mutableStateOf<String?>(null) }
    var labelPage by remember { mutableStateOf<shop.diasplits.lister.ShipTask?>(null) }
    labelPage?.let { LabelPageDialog(it) { labelPage = null } }
    // Where a label PDF goes: your saved app, the print screen, or ask.
    var pickFor by remember { mutableStateOf<Pair<java.io.File, String>?>(null) }
    fun sendLabel(f: java.io.File, name: String) {
        val choice = store.str(shop.diasplits.lister.Labels.K_APP)
        val app = shop.diasplits.lister.Labels.savedApp(ctx)
        when {
            choice == "print" -> shop.diasplits.lister.Labels.printPdf(ctx, f, name)
            app != null -> runCatching { shop.diasplits.lister.Labels.openIn(ctx, f, app) }.onFailure { pickFor = f to name }
            else -> pickFor = f to name
        }
    }
    pickFor?.let { (f, name) ->
        val apps = remember { shop.diasplits.lister.Labels.apps(ctx) }
        var always by remember { mutableStateOf(true) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pickFor = null },
            title = { Text("Print label with…") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    apps.forEach { a ->
                        TextButton(onClick = {
                            if (always) store.setStr(shop.diasplits.lister.Labels.K_APP, a.pkg)
                            pickFor = null
                            runCatching { shop.diasplits.lister.Labels.openIn(ctx, f, a) }.onFailure { shipMsg = "Couldn't open ${a.name}: ${it.message}" }
                        }, modifier = Modifier.fillMaxWidth()) { Text(a.name, modifier = Modifier.fillMaxWidth()) }
                    }
                    TextButton(onClick = {
                        if (always) store.setStr(shop.diasplits.lister.Labels.K_APP, "print")
                        pickFor = null
                        shop.diasplits.lister.Labels.printPdf(ctx, f, name)
                    }, modifier = Modifier.fillMaxWidth()) { Text("Android print screen", modifier = Modifier.fillMaxWidth()) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(checked = always, onCheckedChange = { always = it })
                        Text("Always use this (change in Settings → Shipping)", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickFor = null }) { Text("Cancel") } },
        )
    }
    val shipTasks by remember { shop.diasplits.lister.Shipping.load(store); shop.diasplits.lister.Shipping.tasks }.collectAsState()

    fun refresh() {
        if (syncing) return
        syncing = true
        scope.launch {
            // Look for a new version of the app at the same time.
            val upd = async(Dispatchers.IO) { runCatching { shop.diasplits.lister.Updater.check(ctx) }.getOrNull() }
            lastMsg = try { SyncEngine.run(ctx, quick = true) } catch (e: Exception) { "Check failed: ${e.message}" }
            // Buyer names and shipping labels for anything waiting to ship (from your sale emails).
            if (shop.diasplits.lister.InvoiceMail.configured(store)) {
                val got = withContext(Dispatchers.IO) { runCatching { shop.diasplits.lister.InvoiceMail.matchSaleEmails(ctx) } }
                got.onSuccess { n -> if (n > 0) lastMsg += " · Updated $n to ship from your sale emails." }
                    .onFailure { lastMsg += " · Labels: ${it.message}" }
                store.setLong("sale_mail_last", System.currentTimeMillis())
            }
            val found = upd.await()
            update = found
            if (found != null) { lastMsg += " · Update ${found.versionName} is ready!"; showUpdate = true }
            else lastMsg += " · App is up to date."
            syncing = false
        }
    }

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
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
                3 -> item.needsRelist.isNotEmpty()
                4 -> !item.sold && staleDays > 0 && item.ageDays >= staleDays
                else -> true
            }
        }
        LazyColumn(
            modifier = Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 110.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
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

            // Update available
            update?.let { u ->
                item {
                    Surface(
                        onClick = { showUpdate = true },
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("✿ Update available: ${u.versionName}", style = MaterialTheme.typography.titleMedium)
                                Text("Tap to install. No zip needed.", style = MaterialTheme.typography.bodySmall)
                            }
                            Text("›", style = MaterialTheme.typography.headlineMedium)
                        }
                    }
                }
            }

            // Big pink summary card
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.padding(top = 16.dp, bottom = 6.dp).fillMaxWidth().doodleFrame(),
                ) {
                    Column(
                        Modifier.paint(
                            painterResource(R.drawable.bg_clouds), sizeToIntrinsics = false,
                            alignment = Alignment.BottomCenter, contentScale = ContentScale.Crop,
                        ).background(if (shop.diasplits.lister.DiaLook.night) Color(0xC0241019) else Color.Transparent).padding(20.dp),
                    ) {
                        Text("Live right now", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                        Text("$live", style = MaterialTheme.typography.displayMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                            MiniStat("Sold", "$soldUnits", Modifier.weight(1f).doodleChip(seed = 4))
                            MiniStat("Needs action", "$needsAction", Modifier.weight(1f).doodleChip(seed = 9, heart = false))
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

            // Online money
            item {
                remember { shop.diasplits.lister.Revenue.load(ctx) }
                val money by shop.diasplits.lister.Revenue.data.collectAsState()
                val pend = money.filter { it.pendingCents > 0 }.sumOf { it.pendingCents }
                val ready = money.filter { it.availableCents > 0 }.sumOf { it.availableCents }
                Surface(
                    onClick = onRevenue,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth().doodleCard(variant = 0, seed = 111),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("💰 Online money", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (money.isEmpty()) "See what's on its way from Mercari, Depop, Vinted and your website"
                                else "${shop.diasplits.lister.EventStore.money(pend)} on its way · ${shop.diasplits.lister.EventStore.money(ready)} ready",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text("›", style = MaterialTheme.typography.headlineMedium)
                    }
                }
                androidx.compose.material3.TextButton(onClick = onInsights, modifier = Modifier.fillMaxWidth()) { Text("📊 Sales insights: what sells best") }
            }

            // On the way (UNiTY orders)
            item {
                val ss = remember { shop.diasplits.lister.SupplyStore.get(ctx) }
                val supply by ss.lines.collectAsState()
                val open = supply.filter { it.status != "arrived" }
                val next = open.map { it.month }.filter { it.isNotBlank() }.minOrNull()
                Surface(
                    onClick = onIncoming,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth().doodleCard(variant = 2, seed = 81),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("🚚 On the way", style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    open.isEmpty() -> "Track your UNiTY preorders and arrival months"
                                    next == null -> "${open.sumOf { it.qty }} items ordered"
                                    else -> "${open.sumOf { it.qty }} items · next: ${shop.diasplits.lister.SupplyStore.monthLabel(next)}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text("›", style = MaterialTheme.typography.headlineMedium)
                    }
                }
            }

            // To ship
            val openShips = shipTasks.filter { !it.shipped }
            shipMsg?.let { m -> item { Text(m, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 8.dp)) } }
            if (openShips.isNotEmpty()) item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth().doodleCard(variant = 3, seed = 41),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("📦 To ship (${openShips.size})", style = MaterialTheme.typography.titleMedium)
                        openShips.sortedWith(compareBy({ it.packed }, { it.shipBy })).forEach { t ->
                            val hoursLeft = ((t.shipBy - System.currentTimeMillis()) / 3_600_000L)
                            var rowMenu by remember(t.soldAt, t.itemId) { mutableStateOf(false) }
                            val photo = store.get(t.itemId)?.photos?.firstOrNull()
                            val morePhotos = t.alsoItems.mapNotNull { id -> store.get(id)?.photos?.firstOrNull()?.let { id to it } }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.Top) {
                                    if (photo != null) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            AsyncImage(
                                                model = java.io.File(photo), contentDescription = null, contentScale = ContentScale.Crop,
                                                modifier = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).clickable(enabled = store.get(t.itemId) != null) { onOpen(t.itemId) },
                                            )
                                            // Bundles: the other items in the box.
                                            morePhotos.forEach { (id, p2) ->
                                                AsyncImage(
                                                    model = java.io.File(p2), contentDescription = null, contentScale = ContentScale.Crop,
                                                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).clickable { onOpen(id) },
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    Column(Modifier.weight(1f).clickable(enabled = store.get(t.itemId) != null) { onOpen(t.itemId) }) {
                                        Text(
                                            (if (t.units > 1) "${t.units}× " else "") + t.name + if (t.itemId.startsWith("ext-")) " (not in app)" else "",
                                            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                                            maxLines = 3, overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "${t.platform} · ${t.box.ifBlank { "pick a box" }} · " +
                                                when {
                                                    hoursLeft < 0 -> "overdue!"; hoursLeft < 24 -> "ship today"
                                                    else -> "ship by " + java.text.SimpleDateFormat("EEE MMM d", java.util.Locale.US).format(java.util.Date(t.shipBy))
                                                },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (hoursLeft < 24) Color(0xFFB8243F) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (t.buyer.isNotBlank() || t.place.isNotBlank()) Text(
                                            "🏷️ " + listOf(t.buyer, t.place).filter { it.isNotBlank() }.joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Box {
                                        TextButton(onClick = { rowMenu = true }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("⋯") }
                                        DropdownMenu(expanded = rowMenu, onDismissRequest = { rowMenu = false }) {
                                            DropdownMenuItem(text = { Text("Didn't get paid — undo sale") }, onClick = {
                                                rowMenu = false
                                                scope.launch { shipMsg = shop.diasplits.lister.SyncEngine.undoSale(ctx, t.itemId) }
                                            })
                                            DropdownMenuItem(text = { Text("Remove from To ship") }, onClick = {
                                                rowMenu = false
                                                shop.diasplits.lister.Shipping.remove(store, t.soldAt, t.itemId)
                                            })
                                        }
                                    }
                                }
                                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(start = if (photo != null) 62.dp else 0.dp)) {
                                    Pill(if (t.packed) "Packed ✓" else "Packed", t.packed) {
                                        shop.diasplits.lister.Shipping.update(store, t.soldAt, t.itemId) { it.copy(packed = !it.packed) }
                                    }
                                    Pill("Shipped", false) {
                                        shop.diasplits.lister.Shipping.update(store, t.soldAt, t.itemId) { it.copy(shipped = true) }
                                    }
                                    if (t.labelUrl.isNotBlank() || shop.diasplits.lister.Labels.fileFor(ctx, t).exists()) Pill("🖨️ Label", false) {
                                        shipMsg = "Getting the label…"
                                        scope.launch {
                                            val f = withContext(Dispatchers.IO) { runCatching { shop.diasplits.lister.Labels.download(ctx, t)?.let { shop.diasplits.lister.Labels.printable(ctx, t, it) } }.getOrNull() }
                                            if (f != null) { shipMsg = null; sendLabel(f, "Label ${t.name}") }
                                            else { shipMsg = null; labelPage = shop.diasplits.lister.Shipping.open(store).firstOrNull { it.soldAt == t.soldAt && it.itemId == t.itemId } ?: t }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // One-time fix for the Depop glitch (unsold listings marked sold).
            item {
                var suspects by remember { mutableStateOf(SyncEngine.suspectDepopSales(ctx)) }
                if (suspects.isNotEmpty()) {
                    var keep by remember(suspects) { mutableStateOf(DepopFixState.keep ?: setOf()) } // ones that really sold
                    var fixing by remember { mutableStateOf<String?>(null) }
                    var checkMsg by remember { mutableStateOf(DepopFixState.msg) }
                    // Pre-untick the ones that are really on the Sold items page (once; at most ~40 seconds).
                    androidx.compose.runtime.LaunchedEffect(Unit) {
                        if (DepopFixState.keep != null) return@LaunchedEffect
                        checkMsg = "Checking your Depop Sold items…"
                        val page = kotlinx.coroutines.withTimeoutOrNull(40_000) { runCatching { shop.diasplits.lister.Marketplaces.depopSoldPage(ctx) }.getOrNull() }
                        if (page != null) {
                            keep = suspects.filter { e -> SyncEngine.soldElsewhere(ctx, e.itemId) == null && store.get(e.itemId)?.let { page.has(it) } == true }.map { it.itemId }.toSet()
                            checkMsg = if (keep.isEmpty()) "None of these are on your Depop Sold items page." else "Unticked ${keep.size} that are on your Sold items page."
                        } else checkMsg = "Couldn't open your Depop Sold items page — untick any that really sold."
                        DepopFixState.keep = keep; DepopFixState.msg = checkMsg
                    }
                    Surface(color = Color(0xFFFFF3CD), shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("⚠️ Fix Depop mix-up", style = MaterialTheme.typography.titleMedium)
                            Text("These Depop sales were recorded tonight. Only items on your Depop Sold items page really sold — those are unticked already. Tap Undo for the rest: they go back in stock, off To ship, and back up on your website.",
                                style = MaterialTheme.typography.bodySmall)
                            suspects.forEach { e ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    androidx.compose.material3.Checkbox(checked = e.itemId !in keep, onCheckedChange = { c -> keep = if (c) keep - e.itemId else keep + e.itemId })
                                    val other = remember(e.itemId) { SyncEngine.soldElsewhere(ctx, e.itemId) }
                                    Text(e.title.take(60) + (other?.let { "\n(sold on $it — only the extra Depop record is removed; stays sold)" } ?: ""),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            checkMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold) }
                            Button(enabled = fixing == null, onClick = {
                                fixing = "Undoing…"
                                scope.launch {
                                    var n = 0
                                    for (e in suspects) if (e.itemId !in keep) {
                                        if (SyncEngine.soldElsewhere(ctx, e.itemId) != null) runCatching { SyncEngine.dropExtraDepop(ctx, e.itemId) }
                                        else runCatching { SyncEngine.undoSale(ctx, e.itemId) }
                                        n++
                                    }
                                    store.setBool("depop_glitch_fixed2", true)
                                    shipMsg = "Undid $n wrong Depop sale(s). Check Mercari/Vinted for any that say Relist."
                                    suspects = emptyList(); fixing = null
                                }
                            }) { Text(fixing ?: "Undo ${suspects.size - keep.size} wrong sale(s)") }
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
                    modifier = Modifier.fillMaxWidth().doodleCard(variant = 1, seed = 21),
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
                CuteTitle("Your listings")
            }
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("Active", "Sold", "Needs action ($needsAction)", "Relist ($toRelist)", "Old ($oldCount)", "All").forEachIndexed { i, l ->
                        val show = when (i) { 3 -> toRelist > 0; 4 -> oldCount > 0; else -> true }
                        if (show || filter == i) Pill(l, filter == i) { filter = i }
                    }
                }
            }

            if (shown.isEmpty()) {
                item {
                    if (allItems.isEmpty()) CuteEmpty("Your shelf is empty", "Tap New listing to snap your first item. The AI writes the listing for you.")
                    else CuteEmpty("Nothing here", when (filter) { 1 -> "No sales yet. They're coming!"; 2 -> "All caught up, nothing needs you."; 3 -> "Nothing to relist."; 4 -> "Nothing's getting old."; else -> "Nothing to show." })
                }
            } else {
                itemsIndexed(shown, key = { _, it -> it.id }) { i, item -> ItemCard(item, look = i % 4) { onOpen(item.id) } }
            }
        }
    }
    if (showUpdate) update?.let { UpdateDialog(it) { showUpdate = false } }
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
    Surface(
        color = if (shop.diasplits.lister.DiaLook.night) Color(0xE6452338) else Color.White.copy(alpha = 0.9f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(18.dp), modifier = modifier,
    ) {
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
fun ItemCard(item: Item, look: Int = 0, onClick: () -> Unit) {
    // The list takes turns between four doodle designs.
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().doodleCard(variant = look),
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
                        if (l.state != ListingState.NONE) StatusPill(p, l, relist = p in item.needsRelist)
                    }
                }
            }
        }
    }
}

@Composable
fun StatusPill(p: Platform, l: PlatformListing, relist: Boolean = false) {
    // Pink = live, white = sold/removed, yellow = needs you.
    val pink = Color(0xFFFFD3E2) to Color(0xFF9C1F55)
    val white = Color.White to Color(0xFF9C1F55)
    val yellow = Color(0xFFFFF0B3) to Color(0xFF7A4B00)
    val (bg, fg) = if (relist) yellow else when (l.state) {
        ListingState.LISTED -> pink
        ListingState.NEEDS_DELIST, ListingState.ERROR, ListingState.POSTING -> yellow
        else -> white
    }
    Text(
        "${p.short}: ${if (relist) "🔁 Relist" else if (l.state == ListingState.LISTED) "Live ✿" else l.state.label}",
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = fg,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(bg)
            .border(1.2.dp, fg.copy(alpha = 0.45f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 3.dp),
    )
}


/** Remembers the Depop Sold items check while you scroll, so it only runs once. */
private object DepopFixState { var keep: Set<String>? = null; var msg: String? = null }
