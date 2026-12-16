package shop.diasplits.lister.ui

import android.annotation.SuppressLint
import android.content.Context
import android.print.PrintManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import shop.diasplits.lister.Http
import shop.diasplits.lister.Labels
import shop.diasplits.lister.ShipTask
import java.io.File

/** Shows a label page (with your marketplace logins) so it can be printed, or prints the PDF it hands over. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LabelPageDialog(task: ShipTask, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var web by remember { mutableStateOf<WebView?>(null) }
    var msg by remember { mutableStateOf<String?>("If it asks you to log in, log in once — then tap Print.") }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose) { Text("Close") }
                    Text("Label · ${task.name}", Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleSmall)
                    Button(onClick = {
                        val w = web ?: return@Button
                        val pm = ctx.getSystemService(Context.PRINT_SERVICE) as PrintManager
                        pm.print("Label ${task.name}", w.createPrintDocumentAdapter("Label ${task.name}"), null)
                    }) { Text("🖨️ Print") }
                }
                msg?.let { Text(it, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
                AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
                    WebView(c).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = WebViewClient()
                        // The label link may turn out to be a PDF download: grab it with the same login and print it.
                        setDownloadListener { url, ua, _, _, _ ->
                            msg = "Getting the label PDF…"
                            scope.launch {
                                val f = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val req = Request.Builder().url(url).header("User-Agent", ua ?: Http.userAgent)
                                            .apply { CookieManager.getInstance().getCookie(url)?.let { header("Cookie", it) } }.build()
                                        Http.client.newCall(req).execute().use { r ->
                                            val b = r.body?.bytes() ?: ByteArray(0)
                                            if (b.size > 4 && String(b, 0, 4) == "%PDF") File(Labels.dir(ctx), "label-${task.platform}-${task.soldAt}.pdf").also { it.writeBytes(b) }.let { Labels.printable(ctx, task, it) } else null
                                        }
                                    }.getOrNull()
                                }
                                if (f != null) { msg = null; Labels.savedApp(ctx)?.let { a -> runCatching { Labels.openIn(ctx, f, a) } } ?: Labels.printPdf(ctx, f, "Label ${task.name}") } else msg = "Couldn't download that label."
                            }
                        }
                        loadUrl(task.labelUrl)
                        web = this
                    }
                })
            }
        }
    }
}
