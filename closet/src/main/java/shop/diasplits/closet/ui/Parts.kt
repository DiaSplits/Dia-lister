package shop.diasplits.closet.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shop.diasplits.closet.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private val DAY = SimpleDateFormat("MMM d, yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
fun day(ms: Long): String = if (ms <= 0) "" else DAY.format(Date(ms))
fun cost(c: Costs.Cost): String = Money.usd(c.cents) + if (c.missing) " +" else ""

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, bottom: @Composable () -> Unit = {}, body: @Composable ColumnScope.() -> Unit) {
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = { TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, actions = actions,
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
        bottomBar = bottom,
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
    }
}

/** White boxes, so typing stays easy to read over the paw prints. */
@Composable
fun boxColors() = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest, focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest)

@Composable
fun Field(label: String, value: String, modifier: Modifier = Modifier, lines: Int = 1, number: Boolean = false, hint: String = "", onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, modifier.fillMaxWidth(), label = { Text(label) }, singleLine = lines == 1, minLines = lines,
    placeholder = if (hint.isBlank()) null else ({ Text(hint) }),
    colors = boxColors(), keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text, capitalization = if (number) KeyboardCapitalization.None else KeyboardCapitalization.Sentences),
)

@Composable
fun <T> Chips(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) = Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    options.forEach { FilterChip(it == selected, { onPick(it) }, { Text(label(it)) }, colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest)) }
}

@Composable
fun Heading(t: String, modifier: Modifier = Modifier) = Text(t, modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleLarge)

@Composable
fun Hint(t: String, modifier: Modifier = Modifier) = Text(t, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** What happened, when nothing is wrong. */
@Composable
fun Info(t: String) = Text(t, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerLowest).padding(12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)

@Composable
fun Notice(t: String) = Text(t, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.tertiaryContainer).padding(12.dp),
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)

@Composable
fun Confirm(title: String, text: String, yes: String, onNo: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onNo, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton(onClick = onYes) { Text(yes) } }, dismissButton = { TextButton(onClick = onNo) { Text("Cancel") } },
)

/** Runs slow work off the screen thread and shows what it's doing, then what happened. */
class Job(private val scope: kotlinx.coroutines.CoroutineScope) {
    var busy by mutableStateOf<String?>(null)
    var note by mutableStateOf<String?>(null)
    /** The note is about something that went wrong. */
    var bad by mutableStateOf(false)
    fun run(doing: String, work: suspend (say: (String) -> Unit) -> String?) {
        if (busy != null) return
        busy = doing; note = null; bad = false
        scope.launch {
            note = try { withContext(Dispatchers.IO) { work { busy = it } } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: AppError) { bad = true; ActivityLog.problem(e.message.orEmpty()); e.message }
                catch (e: Exception) { bad = true; ActivityLog.problem("$doing ${ActivityLog.why(e)}"); if (e is java.io.IOException) "The connection dropped. Check your internet and try again." else "Something went wrong. The details are in Settings, under Activity log." }
            busy = null
        }
    }
}
/** Scans go on when another tab is opened, and only one runs at a time. */
val Scan = Job(kotlinx.coroutines.MainScope())
@Composable fun rememberJob(): Job { val s = rememberCoroutineScope(); return remember { Job(s) } }
@Composable fun JobLine(j: Job) {
    // The phone going to sleep would cut the connection.
    val view = androidx.compose.ui.platform.LocalView.current
    if (j.busy != null) DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    j.busy?.let { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { LinearProgressIndicator(Modifier.fillMaxWidth()); Hint(it) } }
    j.note?.let { if (j.bad) Notice(it) else Info(it) }
}

fun openFile(ctx: Context, f: File) {
    val mime = when (f.extension) { "pdf" -> "application/pdf"; "txt" -> "text/plain"; else -> "image/jpeg" }
    val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Open with…")) }
}
fun openUrl(ctx: Context, url: String) { if (url.startsWith("http")) runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

/** A row of photos with add buttons. New files are saved right away; [onChange] gets the new list. */
@Composable
fun PhotoStrip(store: Store, photos: List<String>, chart: Boolean = false, onChange: (List<String>) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(photos)
    val change by rememberUpdatedState(onChange)
    fun add(uris: List<Uri>) = scope.launch { val n = withContext(Dispatchers.IO) { uris.mapNotNull { Media.addImage(store, it) } }; if (n.isNotEmpty()) change(latest + n) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { add(it) }
    var shot by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok && shot.isNotBlank()) add(listOf(Uri.parse(shot))) }
    fun snap() {
        val f = File(File(ctx.cacheDir, "camera").apply { mkdirs() }, "${System.currentTimeMillis()}.jpg")
        val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        shot = u.toString(); camera.launch(u)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) snap() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (photos.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            photos.forEachIndexed { i, p ->
                Box {
                    AsyncImage(store.file(p), if (chart) "Size chart ${i + 1}" else if (i == 0) "Cover photo" else "Photo ${i + 1}", (if (chart) Modifier.size(240.dp, 150.dp) else Modifier.size(104.dp, 132.dp)).clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant).clickable { if (chart) openFile(ctx, store.file(p)) else if (i > 0) onChange(listOf(p) + (photos - p)) }, contentScale = if (chart) ContentScale.Fit else ContentScale.Crop)
                    FilledTonalIconButton(onClick = { onChange(photos - p) }, Modifier.align(Alignment.TopEnd).padding(4.dp).size(32.dp)) { Icon(Icons.Filled.Close, "Remove photo ${i + 1}", Modifier.size(16.dp)) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text(if (chart) "Add picture" else "Add photos") }
            if (!chart) OutlinedButton(onClick = {
                if (ctx.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) snap() else ask.launch(android.Manifest.permission.CAMERA)
            }) { Text("Take photo") }
        }
        if (photos.size > 1 && !chart) Hint("Tap a photo to make it the cover.")
    }
}

/** Pick a costume, or "not sorted yet". */
@Composable
fun CostumePicker(closet: Closet, title: String, none: String?, onClose: () -> Unit, onPick: (String) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    val shown = remember(closet, q) { closet.costumes.filter { it.matches(q) }.sortedBy { it.name.lowercase() } }
    AlertDialog(
        onDismissRequest = onClose, title = { Text(title) }, confirmButton = { TextButton(onClick = onClose) { Text("Cancel") } },
        text = {
            Column {
                if (closet.costumes.isNotEmpty()) OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(bottom = 8.dp), colors = boxColors(), placeholder = { Text("Character or series") }, singleLine = true, leadingIcon = { Icon(Icons.Filled.Search, null) })
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    if (none != null && q.isBlank()) item { TextButton(onClick = { onPick("") }) { Text(none) } }
                    if (closet.costumes.isEmpty()) item { Hint("No costumes yet. Add one in the Closet tab first.") }
                    else if (shown.isEmpty()) item { Hint("No costume matches that.", Modifier.padding(vertical = 12.dp)) }
                    items(shown, key = { it.id }) { c ->
                        Column(Modifier.fillMaxWidth().clickable { onPick(c.id) }.padding(vertical = 12.dp)) {
                            Text(c.name.ifBlank { "Untitled" }, style = MaterialTheme.typography.titleMedium)
                            listOf(c.character, c.series).filter { it.isNotBlank() }.joinToString(" · ").takeIf { it.isNotBlank() }?.let { Hint(it) }
                        }
                    }
                }
            }
        },
    )
}

/** One purchase in a list: picture, name, where and when, and what it cost with its share of shipping. */
@Composable
fun PurchaseRow(store: Store, p: Purchase, landed: Costs.Cost?, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (p.photos.isNotEmpty()) AsyncImage(store.file(p.photos[0]), null, Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f)) {
                    Text(p.name.ifBlank { p.kind.label }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Hint(listOf(p.kind.label, p.store.ifBlank { p.how.label }, day(p.date), if (p.counts && p.stage != Stage.ARRIVED || p.stage == Stage.REFUNDED) p.stage.label else "").filter { it.isNotBlank() }.joinToString(" · "))
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(when {
                        p.stage == Stage.TO_BUY -> "To buy"
                        p.splitTo.isNotEmpty() -> "Shared"
                        landed?.missing == true -> Money.show(p.total, p.currency)
                        else -> Money.usd(landed?.cents ?: 0L)
                    }, style = MaterialTheme.typography.titleMedium)
                    if (p.currency != "USD" && landed?.missing != true && p.counts) Hint(Money.show(p.total, p.currency))
                }
            }
            if (landed?.missing == true) Text("Needs an exchange rate", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (p.flag.isNotBlank()) Text(p.flag, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            if (p.charts.isNotEmpty()) Hint(if (p.size.isNotBlank()) "Size ${p.size}, chart saved" else "Size chart saved", Modifier.padding(top = 4.dp))
            trailing()
        }
    }
}
