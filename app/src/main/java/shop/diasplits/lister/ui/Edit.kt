package shop.diasplits.lister.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.material3.Surface
import shop.diasplits.lister.K
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shop.diasplits.lister.Gemini
import shop.diasplits.lister.Images
import shop.diasplits.lister.Item
import shop.diasplits.lister.Learning
import shop.diasplits.lister.ListingState
import shop.diasplits.lister.Marketplaces
import shop.diasplits.lister.Platform
import shop.diasplits.lister.PlatformListing
import shop.diasplits.lister.PriceReport
import shop.diasplits.lister.Pricing
import shop.diasplits.lister.Store
import shop.diasplits.lister.SyncEngine
import java.io.File
import java.util.UUID

private val CONDITIONS = listOf("New", "Like new", "Good", "Fair", "Poor")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditScreen(
    store: Store,
    itemIdArg: String?,
    onBack: () -> Unit,
    onSaved: (String) -> Unit = {},
    onPost: (String, List<Platform>) -> Unit,
    onOpenWeb: (Platform?, String, String?) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val itemId = remember { itemIdArg ?: UUID.randomUUID().toString() }
    val allItems by store.items.collectAsState()
    val saved: Item? = allItems.firstOrNull { it.id == itemId }
    val base = remember { saved ?: Item(id = itemId) }

    var photos by remember { mutableStateOf(base.photos) }
    var title by remember { mutableStateOf(base.title) }
    var desc by remember { mutableStateOf(base.description) }
    var price by remember { mutableStateOf(base.price) }
    var qty by remember { mutableStateOf(base.quantity.toString()) }
    var qtyEdited by remember { mutableStateOf(false) }
    var tagName by remember { mutableStateOf(base.tagName) }
    var cost by remember { mutableStateOf(base.cost) }
    var box by remember { mutableStateOf(base.box) }
    var barcode by remember { mutableStateOf(base.barcode) }
    var restockOpen by remember { mutableStateOf(false) }
    // Scan the box's barcode (JAN/UPC/EAN) into the barcode field.
    val boxScanner = rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
        r.contents?.filter { it.isDigit() }?.takeIf { it.length >= 8 }?.let { barcode = it.take(14) }
    }
    val supplyLine = remember(barcode) {
        val ls = shop.diasplits.lister.SupplyStore.get(ctx).lines.value
        ls.firstOrNull { it.itemId == itemId } ?: ls.firstOrNull { barcode.isNotBlank() && it.sku == barcode }
    }
    var condition by remember { mutableStateOf(base.condition) }
    var brand by remember { mutableStateOf(base.brand) }
    var category by remember { mutableStateOf(base.category) }
    var query by remember { mutableStateOf(base.searchQuery) }
    var aiTitle by remember { mutableStateOf(base.aiTitle) }
    var aiDesc by remember { mutableStateOf(base.aiDescription) }
    var hint by remember { mutableStateOf(if (base.title.isBlank()) base.searchQuery else "") }
    var aiNotes by remember { mutableStateOf("") }
    var aiEstimate by remember { mutableStateOf<Double?>(null) }
    var report by remember { mutableStateOf<PriceReport?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var pasteFor by remember { mutableStateOf<Platform?>(null) }
    var soldMenu by remember { mutableStateOf(false) }
    var soldOnPick by remember { mutableStateOf<Pair<Platform?, Boolean>?>(null) } // (where, picked)
    var fixPrice by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val toggles = remember {
        mutableStateMapOf<Platform, Boolean>().apply {
            Platform.values().forEach { p ->
                val st = base.listing(p).state
                put(p, if (saved != null && base.platforms.isNotEmpty()) st != ListingState.NONE
                    else shop.diasplits.lister.ClosetImport.sites(store, itemId)?.contains(p) ?: store.defaultOn(p))
            }
        }
    }

    // Keep the quantity box in step with sales the app records while this screen is open.
    LaunchedEffect(saved?.quantity) {
        if (!qtyEdited && saved != null) qty = saved.quantity.toString()
    }

    fun current(): Item {
        val latest = store.get(itemId) ?: base
        val q = if (qtyEdited && !latest.sold) (qty.toIntOrNull() ?: 1).coerceIn(1, 9999) else latest.quantity
        return latest.copy(
            photos = photos, title = title.trim(), description = desc.trim(), price = price.trim(),
            condition = condition, brand = brand.trim(), category = category, searchQuery = query.trim(),
            aiTitle = aiTitle, aiDescription = aiDesc, quantity = q, tagName = tagName.trim(),
            cost = cost.trim(), box = box, barcode = barcode.filter { it.isDigit() },
        )
    }

    fun hasContent() = photos.isNotEmpty() || title.isNotBlank() || desc.isNotBlank()

    fun save(): Item {
        val oldQty = store.get(itemId)?.quantity
        val it = current()
        store.upsert(it)
        onSaved(itemId)
        qtyEdited = false
        qty = it.quantity.toString()
        val wix = it.listing(Platform.WIX)
        if (oldQty != null && oldQty != it.quantity && !it.sold && wix.state == ListingState.LISTED && wix.listingId.isNotBlank()) {
            scope.launch(Dispatchers.IO) { runCatching { shop.diasplits.lister.Wix.setQuantity(store, wix.listingId, it.quantity) } }
        }
        Learning.recordFinal(ctx, it)
        scope.launch(Dispatchers.IO) { runCatching { Learning.maybeRefreshNotes(ctx) } }
        return it
    }

    fun printLabels(kind: shop.diasplits.lister.Barcodes.Kind) {
        scope.launch {
            busy = "Preparing labels…"
            val ready = withContext(Dispatchers.IO) {
                store.get(itemId)?.let { shop.diasplits.lister.Barcodes.ensureTagNames(store, listOf(it)) }.orEmpty()
            }
            ready.firstOrNull()?.let { tagName = it.tagName }
            busy = null
            shop.diasplits.lister.Barcodes.share(ctx, ready, kind)
        }
    }

    fun leave() {
        if (hasContent()) save()
        onBack()
    }
    BackHandler { leave() }

    // ---- photo pickers ----
    var camUri by remember { mutableStateOf<Uri?>(null) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            busy = "Adding photos…"
            val added = withContext(Dispatchers.IO) { uris.mapNotNull { Images.importUri(ctx, it) } }
            photos = photos + added
            busy = null
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = camUri
        if (ok && u != null) scope.launch {
            val p = withContext(Dispatchers.IO) {
                Images.importUri(ctx, u)?.also { Images.saveToGallery(ctx, it) }
            }
            if (p != null) photos = photos + p
        }
    }
    var showCam by remember { mutableStateOf(false) }
    fun openCamera() { showCam = true }
    if (showCam) MultiCameraDialog(
        onDone = { files ->
            showCam = false
            scope.launch {
                busy = "Adding ${files.size} photo${if (files.size == 1) "" else "s"}…"
                val added = withContext(Dispatchers.IO) {
                    files.mapNotNull { f ->
                        Images.importUri(ctx, Uri.fromFile(f))?.also { Images.saveToGallery(ctx, it); f.delete() }
                    }
                }
                photos = photos + added
                busy = null
            }
        },
        onCancel = { showCam = false },
    )

    // ---- AI + pricing ----
    fun runPricing(q: String) {
        if (q.isBlank()) { error = "Add a search phrase for pricing first."; return }
        scope.launch {
            busy = "Checking prices…"; error = null
            try {
                report = withContext(Dispatchers.IO) { Pricing.report(store, q, itemId, aiEstimate) }
            } catch (e: Exception) { error = e.message }
            busy = null
        }
    }

    fun runAi() {
        if (photos.isEmpty()) { error = "Add at least one photo first."; return }
        scope.launch {
            busy = "Working out what this is…"; error = null
            try {
                // Give the AI your cost and the suggested retail price so its price makes sense.
                val money = listOfNotNull(
                    cost.toDoubleOrNull()?.let { "I paid $%.2f each".format(it) },
                    supplyLine?.srpCents?.takeIf { it > 0 }?.let { "the maker's suggested retail price is $%.2f".format(it / 100.0) },
                ).joinToString("; ")
                val fullHint = listOf(hint, if (money.isNotBlank()) "Pricing info: $money. Suggest a price that sells but stays profitable." else "").filter { it.isNotBlank() }.joinToString("\n")
                val s = withContext(Dispatchers.IO) { Gemini.suggest(store, photos, fullHint) }
                title = s.title; desc = s.description
                aiTitle = s.title; aiDesc = s.description
                if (s.brand.isNotBlank()) brand = s.brand
                if (s.condition.isNotBlank()) condition = CONDITIONS.firstOrNull { it.equals(s.condition, true) } ?: s.condition
                category = s.category
                query = s.searchQuery
                if (s.tagName.isNotBlank()) tagName = s.tagName
                aiEstimate = s.priceEstimate
                aiNotes = listOf(
                    if (s.confidence.isNotBlank()) "Confidence: ${s.confidence}" else "",
                    s.notes,
                ).filter { it.isNotBlank() }.joinToString(" · ")
                busy = null
                if (s.searchQuery.isNotBlank()) runPricing(s.searchQuery)
            } catch (e: Exception) {
                error = e.message; busy = null
            }
        }
    }

    val item = saved ?: base

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            TopAppBar(
                colors = diaBarColors(),
                title = { Text(if (itemIdArg == null) "New listing" else "Listing") },
                navigationIcon = { IconButton(onClick = { leave() }) { Icon(Icons.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            busy?.let {
                Column {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            info?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            val relist = saved?.needsRelist.orEmpty()
            if (relist.isNotEmpty()) {
                Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFFFFF4C2), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("🔁 Sold on ${relist.joinToString(" & ") { it.label }} — ${item.quantity} left", fontWeight = FontWeight.Bold, color = Color(0xFF713F12))
                        Text("Post it again so you can keep selling there. Everything fills in like before.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF713F12))
                        // Vinted: wait a day after a sale before posting the next identical copy.
                        val vintedWait = Platform.VINTED in relist && shop.diasplits.lister.Marketplaces.VintedPace.waiting(ctx, itemId)
                        val ready = if (vintedWait) relist - Platform.VINTED else relist
                        if (vintedWait) Text(
                            if (shop.diasplits.lister.Marketplaces.VintedPace.paused(ctx)) "Vinted relist reminders are paused until ${shop.diasplits.lister.Marketplaces.VintedPace.pausedText(ctx)} (change it in Settings → Sale checks)."
                            else "Vinted: relist after ${shop.diasplits.lister.Marketplaces.VintedPace.readyText(ctx, itemId)}. Posting the same item again right after a sale can look like spam to Vinted.",
                            style = MaterialTheme.typography.bodySmall, color = Color(0xFF713F12),
                        )
                        if (ready.isNotEmpty()) Button(
                            onClick = {
                                val it = save()
                                val targets = ready.filter { p -> canPost(it, p) }
                                if (targets.isNotEmpty()) onPost(itemId, targets)
                            },
                            enabled = busy == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Relist on ${ready.joinToString(" & ") { it.label }}") }
                        if (vintedWait) androidx.compose.material3.TextButton(
                            onClick = { val it = save(); if (canPost(it, Platform.VINTED)) onPost(itemId, listOf(Platform.VINTED)) },
                            enabled = busy == null,
                        ) { Text("Relist on Vinted anyway") }
                        TextButton(onClick = {
                            store.update(itemId) { cur -> relist.fold(cur) { acc, p -> acc.withListing(p, PlatformListing()) } }
                            relist.forEach { toggles[it] = false }
                        }) { Text("Don't relist (just keep it on my other sites)") }
                    }
                }
            }
            val staleDays = remember { store.str(K.STALE_DAYS).toIntOrNull() ?: 30 }
            if (saved != null && !saved.sold && staleDays > 0 && saved.ageDays >= staleDays && price.toDoubleOrNull() != null) {
                Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFFFFE4EE), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("🕰️ Up for ${saved.ageDays} days", fontWeight = FontWeight.Bold, color = Color(0xFFA8235A))
                        Text(
                            "A small price drop or bringing it to your next show can get it moving." +
                                (saved.costCents?.let { " You paid $${"%.2f".format(it / 100.0)}." } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(10, 20).forEach { pct ->
                                val now = price.toDoubleOrNull() ?: 0.0
                                val next = Math.floor(now * (100 - pct) / 100.0)
                                OutlinedButton(onClick = {
                                    price = "%.0f".format(next)
                                    val it2 = save()
                                    scope.launch {
                                        val wix = it2.listing(Platform.WIX)
                                        val msg = withContext(Dispatchers.IO) {
                                            val okWix = if (wix.state == ListingState.LISTED && wix.listingId.isNotBlank() && shop.diasplits.lister.Wix.configured(store))
                                                runCatching { shop.diasplits.lister.Wix.setPrice(store, wix.listingId, next) }.isSuccess else null
                                            if (shop.diasplits.lister.StripeSync.configured(store)) runCatching { shop.diasplits.lister.StripeSync.syncItem(store, it2) }
                                            when (okWix) { true -> "Website price updated. "; false -> "Couldn't update the website price. "; null -> "" }
                                        }
                                        info = msg + "New price copied: tap a button below to change it on each site."
                                    }
                                }, modifier = Modifier.weight(1f)) { Text("−$pct% → $${"%.0f".format(next)}") }
                            }
                        }
                        // One tap to each marketplace listing, with the new price on the clipboard to paste.
                        val live = listOf(Platform.MERCARI, Platform.DEPOP, Platform.VINTED).filter { p ->
                            saved.listing(p).let { l -> l.state == ListingState.LISTED && (l.url.isNotBlank() || l.listingId.isNotBlank()) }
                        }
                        if (live.isNotEmpty()) {
                            Text("Change the price on:", style = MaterialTheme.typography.labelMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                live.forEach { p ->
                                    OutlinedButton(onClick = {
                                        val l = saved.listing(p)
                                        val url = l.url.ifBlank { shop.diasplits.lister.Marketplaces.canonicalUrl(p, l.listingId) }
                                        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("price", price))
                                        android.widget.Toast.makeText(ctx, "$$price copied. Tap Edit on the listing and paste it.", android.widget.Toast.LENGTH_LONG).show()
                                        onOpenWeb(p, url, itemId)
                                    }, modifier = Modifier.weight(1f)) { Text(p.label, maxLines = 1) }
                                }
                            }
                        }
                    }
                }
            }
            if (item.sold) {
                Text(
                    (if (item.soldCount > 1) "Sold out (${item.soldCount} sold). Last one sold " else "Sold ") +
                        (item.soldOn?.let { "on ${it.label}" } ?: "in person") +
                        (if (item.soldPrice.isNotBlank()) " for $${item.soldPrice}" else ""),
                    fontWeight = FontWeight.Bold, color = Color(0xFFB8243F),
                )
            }

            // Photos
            CuteTitle("Photos")
            if (photos.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(photos) { i, p ->
                        Box {
                            AsyncImage(
                                model = File(p), contentDescription = "Photo ${i + 1}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(96.dp).clip(RoundedCornerShape(8.dp)),
                            )
                            Text(
                                "✕",
                                color = Color.White,
                                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                                    .clip(RoundedCornerShape(50)).background(Color(0x99000000))
                                    .clickable { photos = photos.toMutableList().also { it.removeAt(i) } }
                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                            if (i == 0) Text(
                                "Cover", color = Color.White, fontSize = 10.sp,
                                modifier = Modifier.align(Alignment.BottomStart).padding(4.dp)
                                    .background(Color(0x99000000)).padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { openCamera() }) { Text("Take photo") }
                OutlinedButton(onClick = {
                    gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text("From gallery") }
            }

            // AI
            OutlinedTextField(
                value = hint, onValueChange = { hint = it },
                label = { Text("Anything the AI should know? (optional)") },
                placeholder = { Text("e.g. sealed, from Animate Cafe collab") },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { runAi() }, enabled = busy == null, modifier = Modifier.fillMaxWidth()) {
                Text("✨ Suggest title, description & price")
            }
            if (aiNotes.isNotBlank()) Text(aiNotes, style = MaterialTheme.typography.bodySmall)

            OutlinedTextField(
                value = title, onValueChange = { title = it.take(80) },
                label = { Text("Title (${title.length}/80)") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = desc, onValueChange = { desc = it },
                label = { Text("Description") },
                minLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            CuteTitle("Condition", small = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CONDITIONS.forEach { c ->
                    FilterChip(selected = condition == c, onClick = { condition = c }, label = { Text(c) })
                }
            }
            OutlinedTextField(
                value = brand, onValueChange = { brand = it },
                label = { Text("Brand / maker") },
                modifier = Modifier.fillMaxWidth(),
            )

            // Pricing
            HorizontalDivider()
            CuteTitle("Price")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = price, onValueChange = { v -> price = v.filter { it.isDigit() || it == '.' } },
                    label = { Text("Price $") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = { runPricing(query) }, enabled = busy == null) { Text("Check prices") }
            }
            // Margin at a glance: what you paid, the maker's suggested price, and profit at your price.
            run {
                val p = price.toDoubleOrNull(); val c = cost.toDoubleOrNull()
                val srp = supplyLine?.srpCents?.takeIf { it > 0 }?.let { it / 100.0 }
                if (c != null || srp != null) Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        listOfNotNull(
                            c?.let { "Paid $%.2f".format(it) },
                            srp?.let { "Suggested retail $%.2f".format(it) },
                            if (p != null && c != null) "Profit $%.2f (%d%%)".format(p - c, if (p > 0) ((p - c) / p * 100).toInt() else 0) else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = qty,
                    onValueChange = { v -> qty = v.filter { it.isDigit() }.take(4); qtyEdited = true },
                    label = { Text("How many do you have?") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    enabled = !item.sold,
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                if (item.soldCount > 0) {
                    Text("${item.soldCount} sold so far", style = MaterialTheme.typography.bodyMedium)
                }
                if (saved != null) TextButton(onClick = { restockOpen = true }) { Text("+ Restock") }
            }
            // What you paid (optional) — used for real profit in show reports.
            OutlinedTextField(
                value = cost, onValueChange = { v -> cost = v.filter { it.isDigit() || it == '.' } },
                label = { Text("What I paid $ (optional)") },
                supportingText = {
                    val p = price.toDoubleOrNull(); val c = cost.toDoubleOrNull()
                    Text(if (p != null && c != null) "Profit if it sells at this price: $${"%.2f".format(p - c)}" else "Leave blank if you're not sure.")
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = barcode, onValueChange = { v -> barcode = v.filter { it.isDigit() }.take(14) },
                label = { Text("Box barcode (optional)") },
                trailingIcon = {
                    TextButton(onClick = {
                        boxScanner.launch(
                            com.journeyapps.barcodescanner.ScanOptions()
                                .setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.PRODUCT_CODE_TYPES)
                                .setPrompt("Scan the barcode on the box").setBeepEnabled(true).setOrientationLocked(false),
                        )
                    }) { Text("📷 Scan") }
                },
                supportingText = { Text("The JAN/UPC number on the box. Restocks and checkout scans find this listing by it.") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            // Shipping box
            val boxes = remember { shop.diasplits.lister.Shipping.boxes(store) }
            val suggested = remember(title, category, tagName) { shop.diasplits.lister.Shipping.suggestBox(store, current().copy(box = "")) }
            Text("Ships in" + if (box.isBlank()) " (suggested: $suggested)" else "", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                boxes.forEach { b ->
                    FilterChip(
                        selected = box == b || (box.isBlank() && b == suggested),
                        onClick = { box = if (box == b) "" else b },
                        label = { Text(b) },
                    )
                }
            }
            if (!item.sold && (qty.toIntOrNull() ?: 1) > 1) {
                Text(
                    "Stays up everywhere until all of them sell. Depop gets the quantity too. On Mercari and Vinted each listing sells once, so post it there again after a sale.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                label = { Text("Exact item search phrase") },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { if (query.isNotBlank()) { save(); onOpenWeb(null, Pricing.ebaySoldUrl(query), null) } }) {
                    Text("See eBay sold")
                }
                TextButton(onClick = { if (query.isNotBlank()) { save(); onOpenWeb(Platform.MERCARI, Pricing.mercariSoldUrl(query), null) } }) {
                    Text("See Mercari sold")
                }
            }
            report?.let { r ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (r.suggested != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Suggested: ${Pricing.money(r.suggested)}",
                                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                                )
                                Button(onClick = { price = r.suggested.toLong().toString() }) { Text("Use") }
                            }
                        }
                        Text("Based on ${r.basis}", style = MaterialTheme.typography.bodySmall)
                        r.lines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        if (r.comps.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text("Matches (tap to open):", style = MaterialTheme.typography.labelMedium)
                            r.comps.take(15).forEach { c ->
                                Text(
                                    "${Pricing.money(c.price)} · ${c.source} · ${c.title}",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().clickable(enabled = c.url.isNotBlank()) {
                                        save(); onOpenWeb(null, c.url, null)
                                    }.padding(vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Platforms
            HorizontalDivider()
            CuteTitle("Post to")
            Platform.values().forEach { p ->
                val l = item.listing(p)
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.label, fontWeight = FontWeight.SemiBold)
                            if (l.state != ListingState.NONE) StatusPill(p, l)
                        }
                        Switch(checked = toggles[p] == true, onCheckedChange = { toggles[p] = it })
                    }
                    if (l.message.isNotBlank()) {
                        Text(
                            l.message, style = MaterialTheme.typography.bodySmall,
                            color = if (l.state == ListingState.ERROR || l.state == ListingState.NEEDS_DELIST)
                                MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row {
                        if (l.url.isNotBlank()) TextButton(onClick = { save(); onOpenWeb(p, l.url, itemId) }) {
                            Text(if (l.state == ListingState.NEEDS_DELIST) "Open & remove" else "Open")
                        }
                        if (p.isMarketplace && l.url.isBlank() && (l.state == ListingState.LISTED || (l.state == ListingState.NONE && toggles[p] == true && saved != null))) TextButton(onClick = {
                            save(); onOpenWeb(p, p.home, itemId)
                        }) { Text("Find listing") }
                        if (p.isMarketplace && l.url.isBlank() && l.state == ListingState.LISTED) TextButton(onClick = {
                            store.update(itemId) { it.withListing(p, PlatformListing(ListingState.ERROR, message = "Didn't post — tap Post to try again")) }
                        }) { Text("Not live") }
                        if (p.isMarketplace) TextButton(onClick = { pasteFor = p }) {
                            Text(if (l.url.isBlank()) "Paste listing link" else "Change link")
                        }
                        if (l.state == ListingState.NEEDS_DELIST) TextButton(onClick = {
                            store.update(itemId) { it.withListing(p, it.listing(p).copy(state = ListingState.DELISTED, message = "")) }
                        }) { Text("I removed it") }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { save(); info = "Saved." }, modifier = Modifier.weight(1f)) { Text("Save") }
                Button(
                    onClick = {
                        error = null
                        if (title.isBlank()) { error = "Add a title first."; return@Button }
                        if (price.toDoubleOrNull() == null) { error = "Add a price first."; return@Button }
                        val it = save()
                        val targets = Platform.values().filter { p -> toggles[p] == true && canPost(it, p) }
                        if (targets.isEmpty()) { error = "Nothing new to post — turn on a platform that isn't live yet."; return@Button }
                        onPost(itemId, targets)
                    },
                    enabled = busy == null && !item.sold,
                    modifier = Modifier.weight(1f),
                ) { Text("Post (${Platform.values().count { toggles[it] == true && canPost(item, it) }})") }
            }

            if (!item.sold && saved != null) {
                Box {
                    OutlinedButton(onClick = { soldMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (item.quantity > 1) "Mark 1 as sold… (${item.quantity} left)" else "Mark as sold…")
                    }
                    DropdownMenu(expanded = soldMenu, onDismissRequest = { soldMenu = false }) {
                        Platform.values().forEach { p ->
                            DropdownMenuItem(text = { Text("Sold on ${p.label}") }, onClick = {
                                soldMenu = false
                                save()
                                soldOnPick = p to true
                            })
                        }
                        DropdownMenuItem(text = { Text("Sold in person") }, onClick = {
                            soldMenu = false
                            save()
                            soldOnPick = null to true
                        })
                    }
                }
            }
            // Shipping + taking back a sale that didn't happen.
            if (saved != null) {
                val ships by remember { shop.diasplits.lister.Shipping.load(store); shop.diasplits.lister.Shipping.tasks }.collectAsState()
                val ship = ships.filter { it.itemId == itemId && !it.shipped }.maxByOrNull { it.soldAt }
                var confirmUndo by remember { mutableStateOf(false) }
                if (ship != null || item.soldCount > 0 || item.sold) FlowRowButtons {
                    if (ship != null) {
                        Button(onClick = { shop.diasplits.lister.Shipping.update(store, ship.soldAt, ship.itemId) { it.copy(shipped = true) }; info = "Marked shipped ✓" }) {
                            Text("📦 Shipped (${ship.platform})")
                        }
                    }
                    if (item.soldCount > 0 || item.sold) OutlinedButton(onClick = { fixPrice = true }, enabled = busy == null) { Text("💲 Sold for a different price") }
                    if (item.soldCount > 0 || item.sold) OutlinedButton(onClick = { confirmUndo = true }, enabled = busy == null) { Text("↩ Undo a sale") }
                }
                soldOnPick?.let { (where, _) ->
                    var amt by remember(where) { mutableStateOf(item.price) }
                    AlertDialog(
                        onDismissRequest = { soldOnPick = null },
                        title = { Text("Sold ${where?.let { "on ${it.label}" } ?: "in person"}") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Accepted an offer? Put what it actually sold for (each).", style = MaterialTheme.typography.bodySmall)
                                OutlinedTextField(amt, { v -> amt = v.filter { it.isDigit() || it == '.' } }, label = { Text("Sold for $") }, singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                            }
                        },
                        confirmButton = { TextButton(onClick = {
                            soldOnPick = null
                            scope.launch { busy = "Updating…"; info = SyncEngine.markSold(ctx, itemId, where, amt); busy = null }
                        }) { Text("Mark sold") } },
                        dismissButton = { TextButton(onClick = { soldOnPick = null }) { Text("Cancel") } },
                    )
                }
                if (fixPrice) {
                    var amt by remember { mutableStateOf(item.soldPrice.ifBlank { item.price }) }
                    AlertDialog(
                        onDismissRequest = { fixPrice = false },
                        title = { Text("What did it sell for?") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("For an accepted offer: changes the last sale's price in your sales and insights.", style = MaterialTheme.typography.bodySmall)
                                OutlinedTextField(amt, { v -> amt = v.filter { it.isDigit() || it == '.' } }, label = { Text("Sold for $ (each)") }, singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                            }
                        },
                        confirmButton = { TextButton(onClick = {
                            fixPrice = false
                            val cents = Math.round((amt.toDoubleOrNull() ?: 0.0) * 100)
                            shop.diasplits.lister.Ledger.setLatestPrice(ctx, itemId, cents)
                            store.update(itemId) { it.copy(soldPrice = "%.2f".format(cents / 100.0)) }
                            info = "Last sale now recorded at $${"%.2f".format(cents / 100.0)}."
                        }) { Text("Save") } },
                        dismissButton = { TextButton(onClick = { fixPrice = false }) { Text("Cancel") } },
                    )
                }
                if (confirmUndo) {
                    // Pick which sale: the newest one isn't always the one that fell through.
                    val recent = remember { shop.diasplits.lister.Ledger.load(ctx).filter { it.itemId == itemId }.sortedByDescending { it.time }.take(5) }
                    var pick by remember { mutableStateOf(recent.singleOrNull()) }
                    AlertDialog(
                        onDismissRequest = { confirmUndo = false },
                        title = { Text(if (recent.size > 1) "Which sale should be undone?" else "Undo this sale?") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("For a sale that didn't happen, like an offer that was never paid. This puts it back in stock, takes it off To ship and out of your sales, and brings listings back where it can.")
                                recent.forEach { e ->
                                    TextButton(onClick = { pick = e }) {
                                        Text((if (pick === e) "● " else "○ ") + e.channel + " · $" + "%.2f".format(e.priceCents / 100.0) + " · " +
                                            java.text.SimpleDateFormat("MMM d, h:mm a", java.util.Locale.US).format(java.util.Date(e.time)))
                                    }
                                }
                            }
                        },
                        confirmButton = { TextButton(enabled = recent.isEmpty() || pick != null, onClick = {
                            confirmUndo = false
                            val e = pick
                            scope.launch {
                                busy = "Undoing…"
                                info = if (e != null) SyncEngine.undoSale(ctx, itemId, e.channel, e.time) else SyncEngine.undoSale(ctx, itemId)
                                busy = null
                            }
                        }) { Text("Undo sale") } },
                        dismissButton = { TextButton(onClick = { confirmUndo = false }) { Text("Keep it") } },
                    )
                }
            }
            if (saved != null) {
                CuteTitle("Labels")
                Text("40 × 30 mm · print with Print Master", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = tagName, onValueChange = { tagName = it.take(32) },
                        label = { Text("Short name for tags") },
                        placeholder = { Text("e.g. Miku · Luminasta 16th") },
                        singleLine = true, modifier = Modifier.weight(1f),
                    )
                    TextButton(enabled = busy == null, onClick = {
                        scope.launch {
                            busy = "Writing a short name…"
                            val r = withContext(Dispatchers.IO) {
                                runCatching { shop.diasplits.lister.Gemini.shortName(store, title, desc) }
                            }
                            r.onSuccess { tagName = it }.onFailure { error = it.message }
                            busy = null
                        }
                    }) { Text("✨ AI") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { save(); printLabels(shop.diasplits.lister.Barcodes.Kind.PRICE) },
                        modifier = Modifier.weight(1f),
                    ) { Text("Price tag") }
                    OutlinedButton(
                        onClick = { save(); printLabels(shop.diasplits.lister.Barcodes.Kind.BARCODE) },
                        modifier = Modifier.weight(1f),
                    ) { Text("Barcode") }
                    Button(
                        onClick = { save(); printLabels(shop.diasplits.lister.Barcodes.Kind.BOTH) },
                        modifier = Modifier.weight(1f),
                    ) { Text("Both") }
                }
                OutlinedButton(
                    onClick = { save(); printLabels(shop.diasplits.lister.Barcodes.Kind.MINI) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Mini tag for keychains (QR + price)") }
                Text("Code: ${shop.diasplits.lister.Barcodes.code(item)}", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(40.dp))
        }
    }

    pasteFor?.let { p ->
        var link by remember(p) { mutableStateOf(item.listing(p).url) }
        AlertDialog(
            onDismissRequest = { pasteFor = null },
            title = { Text("${p.label} listing link") },
            text = {
                OutlinedTextField(value = link, onValueChange = { link = it }, label = { Text("Paste the link") })
            },
            confirmButton = {
                TextButton(onClick = {
                    val text = link.trim()
                    pasteFor = null
                    error = null
                    save()
                    scope.launch {
                        busy = "Checking the link…"
                        val id = withContext(Dispatchers.IO) { Marketplaces.resolveListing(p, text) }
                        busy = null
                        if (id != null) {
                            store.update(itemId) {
                                it.withListing(p, PlatformListing(ListingState.LISTED, id, Marketplaces.canonicalUrl(p, id)))
                            }
                            toggles[p] = true
                            info = "${p.label} link saved."
                        } else {
                            val web = Marketplaces.firstLink(text)
                            if (web != null) {
                                // Let the in-app browser follow the link; the listing is saved when its page opens.
                                toggles[p] = true
                                onOpenWeb(p, web, itemId)
                            } else {
                                error = "That doesn't look like a ${p.label} listing link."
                            }
                        }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { pasteFor = null }) { Text("Cancel") } },
        )
    }

    if (restockOpen) {
        var units by remember { mutableStateOf("") }
        var each by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { restockOpen = false },
            title = { Text("Restock") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Adds to what you have, puts it back on your website and in the card reader's list, and tells you where to relist.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(units, { v -> units = v.filter { it.isDigit() }.take(4) }, label = { Text("How many came in?") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(each, { v -> each = v.filter { it.isDigit() || it == '.' }.take(8) }, label = { Text("Cost each $ (optional)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = units.toIntOrNull() ?: 0
                    restockOpen = false
                    if (n > 0) {
                        save()
                        scope.launch {
                            busy = "Restocking…"
                            info = shop.diasplits.lister.Restock.add(ctx, itemId, n, each.toDoubleOrNull()?.let { Math.round(it * 100) })
                            store.get(itemId)?.let { qty = it.quantity.toString(); cost = it.cost }
                            busy = null
                        }
                    }
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { restockOpen = false }) { Text("Cancel") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this listing from the app?") },
            text = { Text("This only removes it from DiaLister. Live listings on the sites stay up.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; store.delete(itemId); onBack() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}


/** A platform can be posted to if it isn't live yet, failed, or (with stock left) its last listing there sold. */
private fun canPost(item: Item, p: Platform): Boolean {
    val st = item.listing(p).state
    return st == ListingState.NONE || st == ListingState.ERROR ||
        (st == ListingState.SOLD && !item.sold && p.isMarketplace && item.quantity > 0)
}


@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FlowRowButtons(content: @Composable () -> Unit) =
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
