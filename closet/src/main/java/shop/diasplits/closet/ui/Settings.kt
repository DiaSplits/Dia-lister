package shop.diasplits.closet.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import shop.diasplits.closet.*
import java.time.LocalDate

@Composable
private fun SecretField(label: String, value: String, onChange: (String) -> Unit) =
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, colors = boxColors(), visualTransformation = PasswordVisualTransformation())

@Composable
fun SettingsScreen(store: Store, closet: Closet, onLog: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val job = rememberJob()
    val updating = rememberJob()
    var key by remember { mutableStateOf(store.secret(Keys.GEMINI)) }
    var mail by remember { mutableStateOf(store.str(Keys.GMAIL)) }
    var pw by remember { mutableStateOf(store.secret(Keys.GMAIL_PW)) }
    var from by remember { mutableStateOf(store.str(Keys.MAIL_FROM).ifBlank { Mail.SHOPS }) }
    var update by remember { mutableStateOf<Updater.Update?>(null) }
    var restore by remember { mutableStateOf<android.net.Uri?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u -> if (u != null) job.run("Backing up…") { Backup.write(store, u) } }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restore = it }
    val list = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) Scan.run("Loading the list…") { say -> Importer.list(store, String(Media.read(store.ctx, u)), say) } }
    val own by store.mascots.collectAsState()
    val mascot = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(2)) { us -> if (us.isNotEmpty()) job.run("Changing the mascot…") { store.setMascots(us.map { Media.read(store.ctx, it) }); null } }
    Page("Settings", onBack) {
        JobLine(job)
        Heading("Backup")
        val last = store.str(Keys.BACKUP).toLongOrNull()
        Hint("Everything is kept on this phone. " + (last?.let { "Last backup ${day(it)}." } ?: "You haven't made a backup yet.") + " Save one to Google Drive now and then.")
        Button({ save.launch("Cesailles-Closet-${LocalDate.now()}.zip") }, enabled = job.busy == null) { Text("Save a backup") }
        OutlinedButton({ open.launch(arrayOf("application/zip", "application/octet-stream")) }, enabled = job.busy == null) { Text("Restore a backup") }

        Heading("Costume list")
        Hint("Adds a list of costumes sorted for you, with each piece's price and shop picture. Nothing already in your closet is replaced or added twice.")
        JobLine(Scan)
        OutlinedButton({ list.launch(arrayOf("*/*")) }, enabled = Scan.busy == null) { Text("Load a costume list") }

        Heading("Mascot")
        Hint("Pick one or two pictures. The first is the big one on empty pages, the second sits at the top. They stay on this phone.")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Puppy(100.dp); if (own.size > 1) Puppy(56.dp)
        }
        OutlinedButton({ mascot.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = job.busy == null) { Text("Pick mascot pictures") }
        if (own.isNotEmpty()) TextButton({ store.setMascots(emptyList()) }) { Text("Use the puppy") }

        Heading("Reading orders")
        Hint("Google's Gemini reads order pages, emails and receipts, so their text is sent to Google when you tap Read. AliExpress order emails are read on this phone instead: only the item names and pictures go to Gemini, to spot cosplays. Use the key from DiaLister, or get one from Google AI Studio.")
        SecretField("Gemini key", key) { key = it; store.setSecret(Keys.GEMINI, it) }
        TextButton({ openUrl(ctx, "https://aistudio.google.com/apikey") }) { Text("Get a key") }

        Heading("Order emails")
        Hint("Uses a Gmail app password, not your normal one. The closet only reads emails from the shops below, and never changes or sends any.")
        Field("Gmail address", mail) { mail = it.trim(); store.setStr(Keys.GMAIL, mail) }
        SecretField("App password", pw) { pw = it; store.setSecret(Keys.GMAIL_PW, it) }
        TextButton({ openUrl(ctx, "https://myaccount.google.com/apppasswords") }) { Text("Make an app password") }
        Field("Shops to look for", from, lines = 2) { from = it; store.setStr(Keys.MAIL_FROM, it) }

        Heading("Updates")
        Hint("You have version ${Updater.current(ctx).second}. The closet looks for a new one each time you open it.")
        update?.let { UpdateCard(it) } ?: OutlinedButton({ updating.run("Checking for updates…") { val u = Updater.check(ctx); update = u; if (u == null) "You have the newest version." else null } }, enabled = updating.busy == null) { Text("Check for updates") }
        JobLine(updating)

        Heading("If something goes wrong")
        Hint("The activity log keeps what the closet did and any errors. Share it to get help with a problem.")
        OutlinedButton(onLog) { Text("Activity log") }

        Heading("About")
        Hint("Exchange rates are European Central Bank daily rates.")
    }
    restore?.let { u -> Confirm("Replace this closet?", "The ${closet.costumes.size} costumes and ${closet.purchases.size} purchases on this phone will be replaced by the ones in the backup.", "Replace", { restore = null }) { restore = null; job.run("Restoring…") { Backup.restore(store, u) } } }
}
