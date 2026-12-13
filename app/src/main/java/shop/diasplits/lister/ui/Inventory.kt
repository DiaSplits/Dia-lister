package shop.diasplits.lister.ui

import androidx.compose.foundation.background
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InventoryScreen(store: Store, onNew: () -> Unit, onOpen: (String) -> Unit, onSettings: () -> Unit) {
    val allItems by store.items.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var syncing by remember { mutableStateOf(false) }
    var filter by remember { mutableIntStateOf(0) }
    var lastMsg by remember { mutableStateOf(store.str(K.LAST_SYNC_MSG)) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("DiaLister") },
                actions = {
                    IconButton(onClick = {
                        if (!syncing) {
                            syncing = true
                            scope.launch {
                                lastMsg = try { SyncEngine.run(ctx) } catch (e: Exception) { "Check failed: ${e.message}" }
                                syncing = false
                            }
                        }
                    }) { Icon(Icons.Filled.Refresh, contentDescription = "Check for sales now") }
                    IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onNew,
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("New listing") },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (lastMsg.isNotBlank()) {
                Text(
                    lastMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val needsAction = allItems.count { i -> i.platforms.values.any { it.state == ListingState.NEEDS_DELIST } }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("Active", "Sold", "Needs action ($needsAction)", "All").forEachIndexed { i, l ->
                    FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text(l) })
                }
            }
            val shown = allItems.filter { item ->
                when (filter) {
                    0 -> !item.sold
                    1 -> item.sold
                    2 -> item.platforms.values.any { it.state == ListingState.NEEDS_DELIST || it.state == ListingState.ERROR }
                    else -> true
                }
            }
            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        if (allItems.isEmpty()) "No listings yet.\nTap New listing to snap or pick a photo." else "Nothing here.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 100.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shown, key = { it.id }) { item -> ItemCard(item) { onOpen(item.id) } }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemCard(item: Item, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val photo = item.photos.firstOrNull()
            if (photo != null) {
                AsyncImage(
                    model = File(photo),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)),
                )
            } else {
                Box(
                    Modifier.size(72.dp).clip(RoundedCornerShape(8.dp))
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
        ListingState.SOLD -> Color(0xFFDCE7FF) to Color(0xFF1E3A8A)
        ListingState.NEEDS_DELIST, ListingState.ERROR -> Color(0xFFFFE1D6) to Color(0xFF9A3412)
        ListingState.POSTING -> Color(0xFFFFF4C2) to Color(0xFF713F12)
        else -> Color(0xFFE5E7EB) to Color(0xFF374151)
    }
    Text(
        "${p.short}: ${l.state.label}",
        fontSize = 11.sp,
        color = fg,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}
