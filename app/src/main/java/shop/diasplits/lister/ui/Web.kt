package shop.diasplits.lister.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import shop.diasplits.lister.Http
import shop.diasplits.lister.Images
import shop.diasplits.lister.K
import shop.diasplits.lister.ListingState
import shop.diasplits.lister.Marketplaces
import shop.diasplits.lister.PlatformListing
import shop.diasplits.lister.Screen
import shop.diasplits.lister.Store
import shop.diasplits.lister.WebMode

/** Gives the sell-page script access to the listing photos. */
class PhotoBridge(
    private val photos: List<String>,
    private val onProgress: (Boolean, Boolean, Boolean, Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun photo(i: Int): String =
        if (i in photos.indices) Base64.encodeToString(Images.jpegBytes(photos[i]), Base64.NO_WRAP) else ""

    @JavascriptInterface
    fun progress(title: Boolean, desc: Boolean, price: Boolean, photos: Boolean) {
        main.post { onProgress(title, desc, price, photos) }
    }

    @JavascriptInterface
    fun log(s: String) { Log.d("DiaLister", s) }
}

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebScreen(store: Store, screen: Screen.Web, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val p = screen.platform
    val item = remember { screen.itemId?.let { store.get(it) } }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf("Waiting for the form to load…") }
    var captured by remember { mutableStateOf<String?>(null) }
    var fileCb by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

    val fillJs = remember {
        if (screen.mode == WebMode.POST && item != null && p != null) Marketplaces.fillScript(p, item) else null
    }

    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCb = null
    }

    LaunchedEffect(Unit) {
        if (screen.mode == WebMode.POST && item != null) {
            // Backup: the description is on your clipboard in case a field doesn't fill.
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("description", item.description))
        }
    }

    fun inject() {
        val js = fillJs ?: return
        webView?.evaluateJavascript("window.__dlRunning=false;window.__dlTries=0;", null)
        webView?.evaluateJavascript(js, null)
    }

    fun checkCapture(url: String) {
        if (screen.mode != WebMode.POST || p == null || !p.isMarketplace || item == null) return
        val id = Marketplaces.parseListing(p, url) ?: return
        if (captured == id) return
        // When posting again after a sale, don't mistake the old sold listing for the new one.
        val prev = store.get(item.id)?.listing(p)
        if (prev != null && prev.state == ListingState.SOLD && prev.listingId == id) return
        store.update(item.id) {
            it.withListing(p, PlatformListing(ListingState.LISTED, id, Marketplaces.canonicalUrl(p, id)))
        }
        captured = id
    }

    BackHandler {
        val w = webView
        if (w != null && w.canGoBack()) w.goBack() else onClose()
    }

    val title = when (screen.mode) {
        WebMode.LOGIN -> "Log in to ${p?.label}"
        WebMode.POST -> "Post to ${p?.label}"
        WebMode.VIEW -> p?.label ?: "Browser"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "Close") } },
                actions = {
                    TextButton(onClick = {
                        if (screen.mode == WebMode.LOGIN && p != null) store.setBool(K.connected(p), true)
                        CookieManager.getInstance().flush()
                        onClose()
                    }) { Text(if (screen.mode == WebMode.POST) "Next" else "Done") }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            when (screen.mode) {
                WebMode.LOGIN -> Banner("Log in the way you normally do. Once you can see your account, tap Done — the app stays signed in from then on.")
                WebMode.POST -> Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(progress, style = MaterialTheme.typography.bodySmall)
                        Text(
                            "Pick category, condition and shipping, then post. Afterwards, open the new listing so the app saves its link." +
                                " (The description is also on your clipboard.)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { inject() }) { Text("Fill again") }
                            if (captured != null) Text("✓ Listing link saved", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                WebMode.VIEW -> {}
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    WebView(c).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.userAgentString = Http.userAgent
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        addJavascriptInterface(
                            PhotoBridge(item?.photos ?: emptyList()) { t, d, pr, ph ->
                                fun m(b: Boolean) = if (b) "✓" else "…"
                                progress = "Filled in: ${m(t)} title  ${m(d)} description  ${m(pr)} price  ${m(ph)} photos"
                            },
                            "DiaLister",
                        )
                        webChromeClient = object : WebChromeClient() {
                            override fun onShowFileChooser(
                                view: WebView?,
                                callback: ValueCallback<Array<Uri>>?,
                                params: FileChooserParams?,
                            ): Boolean {
                                fileCb?.onReceiveValue(null)
                                fileCb = callback
                                return try {
                                    chooser.launch(params!!.createIntent())
                                    true
                                } catch (e: Exception) {
                                    fileCb = null
                                    false
                                }
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                loading = true
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                loading = false
                                val u = url ?: return
                                checkCapture(u)
                                if (fillJs != null && p != null && Marketplaces.isSellPage(p, u)) inject()
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                url?.let { checkCapture(it) }
                            }

                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val uri = request?.url ?: return false
                                if (uri.scheme == "http" || uri.scheme == "https") return false
                                try { c.startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                                return true
                            }
                        }
                        loadUrl(screen.url)
                        webView = this
                    }
                },
            )
        }
    }
}

@Composable
private fun Banner(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(12.dp))
    }
}
