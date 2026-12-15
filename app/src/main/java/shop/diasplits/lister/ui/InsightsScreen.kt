package shop.diasplits.lister.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import shop.diasplits.lister.EventStore
import shop.diasplits.lister.Ledger
import shop.diasplits.lister.Store

/** What sells: by channel, series, price range and speed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsScreen(store: Store, onBack: () -> Unit) {
    val ctx = LocalContext.current
    remember { Ledger.load(ctx) }
    val all by Ledger.entries.collectAsState()
    val items by store.items.collectAsState()
    var days by remember { mutableIntStateOf(90) }
    var sorting by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        // Sort any new titles into series (one small AI request per 60 titles).
        sorting = true
        withContext(Dispatchers.IO) { runCatching { Ledger.classify(ctx) } }
        sorting = false; tick++
    }
    val since = if (days == 0) 0L else System.currentTimeMillis() - days * 86_400_000L
    val sales = all.filter { it.time >= since }
    val money = { c: Long -> EventStore.money(c) }
    val rev = sales.sumOf { it.priceCents * it.units }
    val units = sales.sumOf { it.units }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(colors = diaBarColors(), title = { Text("Sales insights") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30 to "30 days", 90 to "90 days", 365 to "Year", 0 to "All time").forEach { (d, l) -> Pill(l, days == d) { days = d } }
                }
            }
            item {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(26.dp),
                    modifier = Modifier.padding(top = 6.dp).fillMaxWidth().doodleCard(variant = 3, corner = 26.dp, seed = 121)) {
                    Column(Modifier.padding(18.dp)) {
                        Text("Sold", style = MaterialTheme.typography.labelLarge)
                        Text(money(rev), style = MaterialTheme.typography.displaySmall)
                        Text("$units items · ${sales.map { it.itemId }.distinct().size} different listings", style = MaterialTheme.typography.bodySmall)
                        val speed = sales.filter { it.listedAt in 1 until it.time }.map { (it.time - it.listedAt) / 86_400_000.0 }.sorted()
                        if (speed.isNotEmpty()) Text("Typical time to sell: ${speed[speed.size / 2].toInt()} days", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (sales.isEmpty()) item { CuteEmpty("No sales in this period", "Sales from markets and every platform show up here.") }

            // By channel
            if (sales.isNotEmpty()) item {
                Section2("Where it sells") {
                    val by = sales.groupBy { it.channel }.mapValues { (_, l) -> l.sumOf { it.priceCents * it.units } to l.sumOf { it.units } }.toList().sortedByDescending { it.second.first }
                    val max = by.maxOf { it.second.first }.coerceAtLeast(1)
                    by.forEach { (ch, v) ->
                        val speed = sales.filter { it.channel == ch && it.listedAt in 1 until it.time }.map { (it.time - it.listedAt) / 86_400_000 }.sorted()
                        Bar(ch, v.first.toFloat() / max, "${money(v.first)} · ${v.second} sold" + if (speed.isNotEmpty()) " · ~${speed[speed.size / 2]}d to sell" else "")
                    }
                }
            }
            // By series
            if (sales.isNotEmpty()) item {
                @Suppress("UNUSED_EXPRESSION") tick
                Section2("Best-selling series" + if (sorting) " (sorting…)" else "") {
                    val stock = items.filter { !it.sold }.groupBy { Ledger.seriesOf(store, it.title) }.mapValues { (_, l) -> l.sumOf { it.quantity } }
                    val by = sales.groupBy { Ledger.seriesOf(store, it.title) }.mapValues { (_, l) -> l.sumOf { it.priceCents * it.units } to l.sumOf { it.units } }
                        .toList().sortedByDescending { it.second.first }.take(10)
                    val max = by.maxOfOrNull { it.second.first }?.coerceAtLeast(1) ?: 1
                    by.forEach { (s, v) ->
                        val left = stock[s] ?: 0
                        val through = if (v.second + left > 0) v.second * 100 / (v.second + left) else 0
                        Bar(s, v.first.toFloat() / max, "${money(v.first)} · ${v.second} sold · $left in stock · $through% sold through" +
                            if (through >= 70 && left <= 3) " · 🔥 order more" else "")
                    }
                }
            }
            // Price ranges
            if (sales.isNotEmpty()) item {
                Section2("Price ranges") {
                    val ranges = listOf(0L to 1000L, 1000L to 2000L, 2000L to 3500L, 3500L to 6000L, 6000L to Long.MAX_VALUE)
                    fun label(r: Pair<Long, Long>) = if (r.second == Long.MAX_VALUE) "$${r.first / 100}+" else "$${r.first / 100}–${r.second / 100}"
                    val counts = ranges.map { r -> r to sales.filter { it.priceCents >= r.first && it.priceCents < r.second }.sumOf { it.units } }
                    val max = counts.maxOf { it.second }.coerceAtLeast(1)
                    counts.forEach { (r, n) ->
                        val active = items.filter { !it.sold && Math.round((it.price.toDoubleOrNull() ?: -1.0) * 100) in r.first until r.second }.sumOf { it.quantity }
                        Bar(label(r), n.toFloat() / max, "$n sold · $active listed now")
                    }
                }
            }
            // Top items
            if (sales.isNotEmpty()) item {
                Section2("Top listings") {
                    sales.groupBy { it.title }.mapValues { (_, l) -> l.sumOf { it.priceCents * it.units } to l.sumOf { it.units } }
                        .toList().sortedByDescending { it.second.first }.take(8).forEach { (t, v) ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                Text(t, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                Text("${v.second}× · ${money(v.first)}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                }
            }
            // Slow movers
            item {
                val slow = items.filter { !it.sold && it.ageDays >= 45 }.sortedByDescending { it.ageDays }.take(6)
                if (slow.isNotEmpty()) Section2("Slow movers") {
                    slow.forEach { Text("${it.ageDays}d · ${it.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun Section2(title: String, content: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Bar(label: String, frac: Float, detail: String) {
    Column {
        Text(label, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.secondaryContainer)) {
            Box(Modifier.fillMaxWidth(frac.coerceIn(0.02f, 1f)).fillMaxHeight().clip(RoundedCornerShape(5.dp)).background(Color(0xFFEE7FA5)))
        }
        Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
