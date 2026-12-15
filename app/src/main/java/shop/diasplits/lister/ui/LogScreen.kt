package shop.diasplits.lister.ui

import android.content.Intent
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import shop.diasplits.lister.ActivityLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the app did, newest first. Share it with Claude when something gets missed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val entries by ActivityLog.entries.collectAsState()
    var filter by remember { mutableStateOf("all") }
    val kinds = listOf("all" to "All", "sale" to "Sales", "delist" to "Removals", "error" to "Problems", "check" to "Checks", "ai" to "AI", "unity" to "UNiTY", "backup" to "Backups")
    val shown = if (filter == "all") entries else entries.filter { it.kind == filter }
    val fmt = remember { SimpleDateFormat("MMM d · h:mm a", Locale.US) }
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = diaBarColors(),
                title = { Text("Activity log") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = {
                        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ActivityLog.asText())
                        ctx.startActivity(Intent.createChooser(i, "Share activity log"))
                    }) { Icon(Icons.Filled.Share, "Share") }
                },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    kinds.forEach { (k, label) -> Pill(label, filter == k) { filter = k } }
                }
            }
            if (shown.isEmpty()) item { CuteEmpty("Nothing logged yet", "Sales, removals and any problems show up here.") }
            items(shown, key = { it.time.toString() + it.text.hashCode() }) { e ->
                val (bg, emoji) = when (e.kind) {
                    "sale" -> Color(0xFFFFD3E2) to "💸"
                    "delist" -> Color.White to "🧹"
                    "error" -> Color(0xFFFFF0B3) to "⚠️"
                    "ai" -> Color.White to "✨"
                    "unity" -> Color.White to "🚚"
                    "backup" -> Color.White to "🗄️"
                    else -> Color.White to "🔎"
                }
                Surface(color = if (shop.diasplits.lister.DiaLook.night) MaterialTheme.colorScheme.surfaceContainerHighest else bg, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("$emoji ${fmt.format(Date(e.time))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(e.text, style = MaterialTheme.typography.bodyMedium, color = if (shop.diasplits.lister.DiaLook.night) MaterialTheme.colorScheme.onSurface else Color(0xFF3A0A1F))
                    }
                }
            }
            if (entries.isNotEmpty()) item { TextButton(onClick = { ActivityLog.clear() }) { Text("Clear log") } }
        }
    }
}
