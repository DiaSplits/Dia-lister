package shop.diasplits.lister.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shop.diasplits.lister.Updater

/** Downloads and installs an update. No zip, nothing left in your Downloads. */
@Composable
fun UpdateDialog(update: Updater.Update, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableIntStateOf(-1) }
    var error by remember { mutableStateOf<String?>(null) }
    val current = remember { Updater.currentVersion(ctx).second }

    AlertDialog(
        onDismissRequest = { if (progress < 0) onDismiss() },
        title = { Text("Update to ${update.versionName}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("You have $current. Your listings, logins and settings stay as they are.")
                if (!Updater.canInstall(ctx)) {
                    Text("First time only: Android will ask you to allow DiaLister to install updates. Turn on \\"Allow from this source\\", then come back and tap Update again.")
                }
                if (progress >= 0) {
                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                    Text("Downloading… $progress%")
                }
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            Button(enabled = progress < 0, onClick = {
                if (!Updater.canInstall(ctx)) { Updater.openInstallPermission(ctx); return@Button }
                progress = 0; error = null
                scope.launch {
                    try {
                        val f = withContext(Dispatchers.IO) { Updater.download(ctx, update) { p -> scope.launch { progress = p } } }
                        Updater.install(ctx, f)
                        onDismiss()
                    } catch (e: Exception) {
                        error = e.message; progress = -1
                    }
                }
            }) { Text("Update") }
        },
        dismissButton = { TextButton(enabled = progress < 0, onClick = onDismiss) { Text("Later") } },
    )
}
