package shop.diasplits.lister.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import shop.diasplits.lister.EventStore
import shop.diasplits.lister.MoneySale
import shop.diasplits.lister.PlatformMoney
import shop.diasplits.lister.Revenue

private fun m(c: Long) = if (c < 0) "—" else EventStore.money(c)

/** Money from online sales, read from your real accounts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RevenueScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    remember { Revenue.load(ctx) }
    val data by Revenue.data.collectAsState()
    var busy by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    val pending = data.filter { it.pendingCents > 0 }.sumOf { it.pendingCents }
    val ready = data.filter { it.availableCents > 0 }.sumOf { it.availableCents }

    fun refresh() {
        if (busy != null) return
        busy = "Starting…"; msg = null
        scope.launch { msg = runCatching { Revenue.refresh(ctx) { busy = it } }.getOrElse { "Stopped: ${it.message}" }; busy = null }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = diaBarColors(),
                title = { Text("Online money") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(26.dp),
                    modifier = Modifier.padding(top = 6.dp).fillMaxWidth().doodleCard(variant = 0, corner = 26.dp, seed = 101),
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Text("On its way to you", style = MaterialTheme.typography.labelLarge)
                        Text(EventStore.money(pending), style = MaterialTheme.typography.displaySmall)
                        Text("Sold, waiting for delivery / the buyer · after fees", style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Stat("Ready to withdraw", EventStore.money(ready), Modifier.weight(1f), light = true)
                            Stat("Total", EventStore.money(pending + ready), Modifier.weight(1f), light = true)
                        }
                        Button(onClick = { refresh() }, enabled = busy == null, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("Check my accounts") }
                        busy?.let { LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp)); Text(it, style = MaterialTheme.typography.bodySmall) }
                        msg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            if (data.isEmpty() && busy == null) item {
                CuteEmpty("Not checked yet", "Tap Check my accounts. It reads Stripe (website + card reader) and your Mercari, Depop and Vinted balances using your logins.")
            }
            items(data, key = { it.source }) { p -> SourceCard(p, open == p.source) { open = if (open == p.source) null else p.source } }
            item {
                Text(
                    "Stripe totals match the Stripe app: \"on its way\" is your incoming / future payouts, \"ready\" is your Stripe balance. Website and card reader numbers come straight from Stripe. Mercari, Depop and Vinted are read from your own balance and sales pages, " +
                        "so double-check anything that looks off there. Checked once a day automatically.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SourceCard(p: PlatformMoney, expanded: Boolean, onToggle: () -> Unit) {
    Surface(onClick = onToggle, color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.source, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(java.text.SimpleDateFormat("MMM d, h:mm a", java.util.Locale.US).format(java.util.Date(p.updatedAt)), style = MaterialTheme.typography.labelSmall)
            }
            val active = p.sales.filter { it.status == "pending" || it.status == "to_ship" }
            val done = p.sales - active.toSet()
            // A note is a problem only when there are no amounts; otherwise it's just a small line under the totals.
            if (p.pendingCents < 0 && p.note.isNotBlank()) Text("⚠️ ${p.note}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF8A5A00))
            else {
                Text("On its way ${m(p.pendingCents.coerceAtLeast(0))} · Ready ${m(p.availableCents.coerceAtLeast(0))} · ${active.size} in progress", style = MaterialTheme.typography.bodyMedium)
                Text("Total ${m(p.pendingCents.coerceAtLeast(0) + p.availableCents.coerceAtLeast(0))}", style = MaterialTheme.typography.titleSmall)
                if (p.note.isNotBlank()) Text(p.note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (expanded) {
                active.forEach { SaleRow(it) }
                if (done.isNotEmpty()) {
                    var showDone by remember { mutableStateOf(false) }
                    TextButton(onClick = { showDone = !showDone }) { Text((if (showDone) "Hide" else "Show") + " finished (${done.size})") }
                    if (showDone) done.forEach { SaleRow(it) }
                }
            } else if (p.sales.isNotEmpty()) Text("Tap to see each sale", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun SaleRow(s: MoneySale) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            Text(
                listOfNotNull(
                    s.date.ifBlank { null },
                    if (s.priceCents >= 0) "sold ${m(s.priceCents)}" else null,
                    if (s.feeCents >= 0) "fees ${m(s.feeCents)}" else null,
                    when (s.status) { "available" -> "✓ ready"; "released" -> "✓ released to your bank"; "paid_out" -> "paid out"; "cancelled" -> "cancelled"; "to_ship" -> "📦 to ship"; else -> "⏳ on its way" } +
                        (if (s.availableOn.isNotBlank() && (s.status == "pending" || s.status == "to_ship")) " (${s.availableOn})" else ""),
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(m(s.netCents), fontWeight = FontWeight.Bold)
    }
}
