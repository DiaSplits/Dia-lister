package shop.diasplits.closet.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import shop.diasplits.closet.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Home(store: Store, closet: Closet, tab: Int, onTab: (Int) -> Unit, push: (Screen) -> Unit) {
    var scanNote by remember { mutableStateOf<String?>(null) }
    val now by rememberUpdatedState(closet)
    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val t = r.contents ?: return@rememberLauncherForActivityResult
        val c = Labels.find(now, t)
        if (c != null) { scanNote = null; push(Screen.CostumeView(c.id)) } else scanNote = "That label isn't from a costume in this closet."
    }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(listOf("Cesaille's Closet", "Purchases", "Shops")[tab]) }, actions = {
                TextButton(onClick = { scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Point at a garment bag label").setBeepEnabled(false).setOrientationLocked(false)) }) { Text("Scan label") }
                IconButton(onClick = { push(Screen.Settings) }) { Icon(Icons.Filled.Settings, "Settings") }
            })
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                NavigationBarItem(tab == 0, { onTab(0) }, { Icon(Icons.Filled.Home, null) }, label = { Text("Closet") })
                NavigationBarItem(tab == 1, { onTab(1) }, { BadgedBox({ if (closet.inbox.isNotEmpty()) Badge { Text("${closet.inbox.size}") } }) { Icon(Icons.Filled.List, null) } }, label = { Text("Purchases") })
                NavigationBarItem(tab == 2, { onTab(2) }, { Icon(Icons.Filled.ShoppingCart, null) }, label = { Text("Shops") })
            }
        },
        floatingActionButton = {
            if (tab == 0) ExtendedFloatingActionButton(onClick = { push(Screen.CostumeEdit(java.util.UUID.randomUUID().toString())) }, icon = { Icon(Icons.Filled.Add, "Add costume") }, text = { Text("Add costume") })
            if (tab == 1) ExtendedFloatingActionButton(onClick = { Purchase(date = System.currentTimeMillis()).let { push(Screen.PurchaseEdit(it.id, it)) } }, icon = { Icon(Icons.Filled.Add, "Add purchase") }, text = { Text("Add purchase") })
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            (store.loadProblem ?: scanNote)?.let { Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { Notice(it) } }
            when (tab) { 0 -> Rail(store, closet, push); 1 -> Purchases(store, closet, push); else -> Shops(store, push, onTab) }
        }
    }
}

@Composable
private fun Rail(store: Store, closet: Closet, push: (Screen) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<Status?>(null) }
    val landed = remember(closet) { Costs.landed(closet) }
    val costs = remember(closet) { closet.costumes.associate { it.id to Costs.of(closet, it.id, landed) } }
    if (closet.costumes.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Hanger(Modifier.size(120.dp, 84.dp)); Spacer(Modifier.height(20.dp))
            Text("Nothing on the rail yet", style = MaterialTheme.typography.headlineSmall)
            Hint("Add a costume, then sort your purchases onto it. The Shops tab can bring in orders you've already made.", Modifier.padding(top = 8.dp).widthIn(max = 320.dp))
        }
        return
    }
    val words = q.lowercase().split(" ").filter { it.isNotBlank() }
    val shown = closet.costumes.filter { c -> (filter == null || c.status == filter) && "${c.name} ${c.character} ${c.series} ${c.location} ${c.code}".lowercase().let { t -> words.all { it in t } } }
    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), state = rememberLazyListState()) {
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val kept = closet.costumes.filter { it.status != Status.SOLD }
                val total = kept.fold(Costs.Cost(0)) { a, c -> a + costs.getValue(c.id) }
                Hint("${kept.size} costume${if (kept.size == 1) "" else "s"}, ${cost(total)} all in")
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text("Character, series or bag") }, singleLine = true, leadingIcon = { Icon(Icons.Filled.Search, null) })
                Chips(listOf<Status?>(null) + Status.values().filter { s -> closet.costumes.any { it.status == s } }, filter, { it?.label ?: "All" }) { filter = it }
                if (shown.isEmpty()) Hint("No costume matches that.", Modifier.padding(vertical = 24.dp))
            }
        }
        items(shown.chunked(2), key = { it[0].id }) { pair ->
            Box(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                Canvas(Modifier.fillMaxWidth().height(16.dp)) { drawLine(Brass, Offset(0f, 8.dp.toPx()), Offset(size.width, 8.dp.toPx()), 5.dp.toPx()) }
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    pair.forEach { c -> Bag(store, c, costs.getValue(c.id), closet.pieces(c.id).count { it.kind != Kind.SHIPPING }, Modifier.weight(1f)) { push(Screen.CostumeView(c.id)) } }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
fun Hanger(modifier: Modifier) = Canvas(modifier) {
    val st = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round); val m = size.width / 2; val r = size.height * .15f
    drawArc(Brass, 180f, 270f, false, Offset(m - r, 4.dp.toPx()), Size(r * 2, r * 2), style = st)
    val y = 4.dp.toPx() + r * 2
    drawPath(Path().apply { moveTo(m, y); lineTo(m, y + r); lineTo(size.width * .94f, size.height * .9f); lineTo(size.width * .06f, size.height * .9f); lineTo(m, y + r) }, Brass, style = st)
}

@Composable
private fun Bag(store: Store, c: Costume, total: Costs.Cost, pieces: Int, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(onClickLabel = "Open ${c.name}", onClick = onClick)) {
        Canvas(Modifier.fillMaxWidth().height(34.dp)) {
            val m = size.width / 2; val r = 7.dp.toPx(); val st = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Color(0xFF8A6A25), 170f, 250f, false, Offset(m - r, 3.dp.toPx()), Size(r * 2, r * 2), style = st)
            drawLine(Color(0xFF8A6A25), Offset(m, 3.dp.toPx() + r * 2), Offset(m, size.height), 3.dp.toPx())
        }
        Box(Modifier.fillMaxWidth().aspectRatio(0.72f).clip(BagShape).background(MaterialTheme.colorScheme.primaryContainer)) {
            if (c.photos.isNotEmpty()) AsyncImage(store.file(c.photos[0]), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Text(c.character.ifBlank { c.name }, Modifier.align(Alignment.Center).padding(16.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer, textAlign = TextAlign.Center)
            if (c.status != Status.READY) Text(c.status.label, Modifier.align(Alignment.BottomStart).padding(8.dp).clip(MaterialTheme.shapes.extraSmall).background(MaterialTheme.colorScheme.surfaceContainerLowest).padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
        }
        Text(c.name.ifBlank { "Untitled" }, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Hint("${cost(total)}, $pieces piece${if (pieces == 1) "" else "s"}")
    }
}

@Composable
private fun Purchases(store: Store, closet: Closet, push: (Screen) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    var sorting by remember { mutableStateOf<String?>(null) }
    val landed = remember(closet) { Costs.landed(closet) }
    val list = if (all) closet.purchases.sortedByDescending { it.date } else closet.inbox
    LazyColumn(contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Chips(listOf(false, true), all, { if (it) "All (${closet.purchases.size})" else "Unsorted (${closet.inbox.size})" }) { all = it } }
        if (list.isEmpty()) item { Hint(if (all) "No purchases yet. Bring in orders from the Shops tab, or add one by hand." else "Everything is sorted onto a costume.", Modifier.padding(vertical = 24.dp)) }
        items(list, key = { it.id }) { p ->
            PurchaseRow(store, p, landed[p.id], { push(Screen.PurchaseEdit(p.id)) }) {
                if (all) (closet.costume(p.costumeId)?.name ?: if (p.splitTo.isNotEmpty()) "Shared between ${p.splitTo.size} pieces" else "Not on a costume yet").let { Hint(it, Modifier.padding(top = 4.dp)) }
                else Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ sorting = p.id }) { Text("Put on costume") }
                    if (p.kind == Kind.SHIPPING) TextButton({ push(Screen.PurchaseEdit(p.id)) }) { Text("Share cost") }
                    else TextButton({ store.update { it.dropPurchase(p.id).copy(dismissed = (it.dismissed + Orders.key(p)).takeLast(5000)) } }) { Text("Not cosplay") }
                }
            }
        }
    }
    sorting?.let { id -> CostumePicker(closet, "Which costume is this for?", null, { sorting = null }) { cid -> store.update { c -> c.purchase(id)?.let { c.put(it.copy(costumeId = cid)) } ?: c }; sorting = null } }
}

@Composable
private fun Shops(store: Store, push: (Screen) -> Unit, onTab: (Int) -> Unit) {
    val job = rememberJob()
    var other by rememberSaveable { mutableStateOf("") }
    var days by rememberSaveable { mutableStateOf(90) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val file = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) job.run("Reading receipts…") { say -> uris.mapIndexed { i, u -> say("Reading receipt ${i + 1} of ${uris.size}…"); Importer.receipt(store, Media.read(ctx, u)) }.joinToString("\n") }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { JobLine(job) }
        if (!Gemini.ready(store)) item { Notice("Add your Gemini key in Settings to read orders automatically. The key you use in DiaLister works here too."); TextButton({ push(Screen.Settings) }) { Text("Open Settings") } }
        item { Heading("Order pages"); Hint("Sign in to a shop, open your orders, then tap Read orders. You stay signed in.") }
        items(SHOPS.chunked(2)) { two ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                two.forEach { s -> FilledTonalButton({ push(Screen.Shop(s.name, s.url)) }, Modifier.weight(1f).heightIn(min = 52.dp), shape = MaterialTheme.shapes.medium) { Text(s.name) } }
                if (two.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(other, { other = it }, Modifier.weight(1f), label = { Text("Another shop's address") }, singleLine = true)
                Button({ val u = other.trim().let { if (it.startsWith("http")) it else "https://$it" }; push(Screen.Shop(shopFor(u), u)) }, enabled = other.contains(".")) { Text("Open") }
            }
        }
        item {
            Heading("Order emails")
            Hint(if (Mail.ready(store)) "Reads order, shipping and refund emails from ${store.str(Keys.GMAIL)}." else "Connect Gmail in Settings to bring in orders from their emails.")
            if (Mail.ready(store)) {
                Chips(listOf(30, 90, 365), days, { if (it == 365) "Last year" else "Last $it days" }) { days = it }
                Button({ job.run("Connecting to Gmail…") { say -> Mail.check(store, days, say) } }, enabled = job.busy == null) { Text("Check emails") }
            } else TextButton({ push(Screen.Settings) }) { Text("Open Settings") }
        }
        item {
            Heading("Receipts and screenshots")
            Hint("Pick a PDF, photo or screenshot of an order. You can also share one here from any app, or share a listing's link to save it.")
            Button({ file.launch("*/*") }, enabled = job.busy == null && Gemini.ready(store), modifier = Modifier.padding(top = 8.dp)) { Text("Read a receipt") }
        }
        if (job.note != null && job.busy == null) item { TextButton({ onTab(1) }) { Text("See purchases") } }
    }
}
