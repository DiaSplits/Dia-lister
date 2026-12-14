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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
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
    var linkDialog by remember { mutableStateOf(false) }
    var linkError by remember { mutableStateOf<String?>(null) }

    /** Opens a login (magic) link inside this browser so the sign-in lands in the app. */
    fun openLoginLink(raw: String): Boolean {
        val m = Regex("""https?://\S+""").find(raw.trim()) ?: return false
        val link = m.value.trimEnd('.', ',', ')', '>', '"', '\'')
        webView?.loadUrl(link) ?: return false
        linkError = null
        return true
    }

    val fillJs = remember {
        if (screen.mode == WebMode.POST && item != null && p != null) Marketplaces.fillScript(p, item, store.bool(K.MERCARI_SMART_OFF, true)) else null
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

    /** Fills the sell form. Automatic runs never restart one already going; "Fill again" does. */
    fun inject(manual: Boolean = false) {
        val js = fillJs ?: return
        if (manual) webView?.evaluateJavascript("window.__dlRunning=false;", null)
        webView?.evaluateJavascript("window.__dlTries=0;", null)
        webView?.evaluateJavascript(js, null)
    }

    /** True when opened from an item whose listing link on this site isn't saved yet. */
    val findingListing = screen.mode == WebMode.VIEW && p != null && p.isMarketplace && item != null &&
        item.listing(p).url.isBlank()

    fun checkCapture(url: String) {
        if (p == null || !p.isMarketplace || item == null) return
        if (screen.mode != WebMode.POST && !findingListing) return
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
                        // Posted but the new listing's page never opened here: still show it as live.
                        if (screen.mode == WebMode.POST && captured == null && p != null && p.isMarketplace && item != null) {
                            store.update(item.id) {
                                val l = it.listing(p)
                                if (l.state == ListingState.LISTED && l.url.isNotBlank()) it
                                else it.withListing(
                                    p, PlatformListing(
                                        ListingState.LISTED,
                                        message = "Live, but the app doesn't have the link yet — tap Find listing so it can watch for sales",
                                    ),
                                )
                            }
                        }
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
                WebMode.LOGIN -> Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            "Log in the way you normally do. Once you can see your account, tap Done — the app stays signed in from then on.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "Sent a login link by email? Don't tap it. Press and hold it, choose Copy link, then come back here and tap Paste login link.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                                if (!openLoginLink(clip)) linkDialog = true
                            }) { Text("Paste login link") }
                            linkError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
                WebMode.POST -> Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(progress, style = MaterialTheme.typography.bodySmall)
                        Text(
                            "Pick category, condition and shipping, then post. Afterwards, open the new listing so the app saves its link." +
                                " (The description is also on your clipboard.)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { inject(manual = true) }) { Text("Fill again") }
                            if (captured != null) Text("✓ Listing link saved", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                WebMode.VIEW -> if (findingListing) Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            "Go to your listings and open this item. The app saves its link as soon as the listing page opens.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (captured != null) Text("✓ Listing link saved — you can go back", color = MaterialTheme.colorScheme.primary)
                    }
                }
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
                                if (uri.scheme == "intent") {
                                    val fallback = Regex("""S\.browser_fallback_url=([^;]+)""").find(uri.toString())?.groupValues?.get(1)
                                    if (fallback != null) { view?.loadUrl(Uri.decode(fallback)); return true }
                                }
                                if (screen.mode == WebMode.LOGIN) return true // stay in the app while logging in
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
    if (linkDialog) PasteLinkDialog(onDismiss = { linkDialog = false }) { openLoginLink(it) }
}

@Composable
private fun PasteLinkDialog(onDismiss: () -> Unit, onOpen: (String) -> Boolean) {
    var text by remember { mutableStateOf("") }
    var bad by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste your login link") },
        text = {
            Column {
                Text("Press and hold the link in the email, choose Copy link, then paste it here.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = text, onValueChange = { text = it; bad = false }, label = { Text("Login link") })
                if (bad) Text("That doesn't look like a link.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = { if (onOpen(text)) onDismiss() else bad = true }) { Text("Open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Banner(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(12.dp))
    }
}
