package shop.diasplits.closet.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import shop.diasplits.closet.Updater

/** "A new version is ready", with the button that downloads it and hands it to Android. */
@Composable
fun UpdateCard(u: Updater.Update, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val job = rememberJob()
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Puppy(48.dp)
                Column(Modifier.weight(1f)) { Text("Version ${u.name} is ready", style = MaterialTheme.typography.titleMedium); Hint("Your costumes stay as they are.") }
                Button({
                    if (!Updater.allowed(ctx)) { job.note = "Turn on \"Allow from this source\", come back, and tap Update again. You only do this once."; Updater.askToAllow(ctx) }
                    else job.run("Downloading…") { say -> Updater.install(ctx, Updater.download(ctx, u) { say("Downloading… $it%") }); null }
                }, enabled = job.busy == null) { Text("Update") }
            }
            JobLine(job)
        }
    }
}
