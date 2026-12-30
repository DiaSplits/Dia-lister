package shop.diasplits.closet.ui

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import shop.diasplits.closet.ActivityLog
import shop.diasplits.closet.Updater

/** What the app did, newest first. Share it when something goes wrong. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val entries by ActivityLog.entries.collectAsState()
    var problems by remember { mutableStateOf(false) }
    val shown = if (problems) entries.filter { it.problem } else entries
    Scaffold(containerColor = Color.Transparent, topBar = {
        TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent), title = { Text("Activity log") },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { TextButton({ ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ActivityLog.asText(Updater.current(ctx).second)), "Share activity log")) }, enabled = entries.isNotEmpty()) { Text("Share") } })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Chips(listOf(false, true), problems, { if (it) "Problems" else "Everything" }) { problems = it } }
            if (shown.isEmpty()) item { PuppySays(if (problems) "No problems" else "Nothing here yet", "Scans, orders read and anything that goes wrong show up here.") }
            items(shown) { e ->
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = if (e.problem) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Column(Modifier.padding(12.dp)) {
                        Text(ActivityLog.at(e.time), style = MaterialTheme.typography.labelMedium, color = LocalContentColor.current.copy(alpha = .75f))
                        Text(e.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (entries.isNotEmpty()) item { TextButton({ ActivityLog.clear() }) { Text("Clear log") } }
        }
    }
}
