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
import kotlinx.coroutines.launch
import shop.diasplits.lister.Http
import shop.diasplits.lister.Images
import shop.diasplits.lister.K
import shop.diasplits.lister.ListingState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import shop.diasplits.lister.Platform
import shop.diasplits.lister.Marketplaces
import shop.diasplits.lister.PlatformListing
import shop.diasplits.lister.Screen
import shop.diasplits.lister.Store
import shop.diasplits.lister.WebMode

/** Gives the sell-page script access to the listing photos. */
class PhotoBridge(
    private val photos: List<String>,
    private val onLog: (String) -> Unit = {},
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
    fun log(s: String) {
        Log.d("DiaLister", s)
        // Also in the Activity log, so a failed fill can be traced later.
        runCatching { shop.diasplits.lister.ActivityLog.add("fill", s.take(200)) }
        main.post { onLog(s) }
    }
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
    val fieldStatus = remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    var askPosted by remember { mutableStateOf(false) }
    var bannerOpen by remember { mutableStateOf(true) }
    var confirmBrowser by remember { mutableStateOf(false) }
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
        if (manual) {
            webView?.evaluateJavascript("window.__dlRunning=false;window.__dlExtras=false;window.__dlOk={};window.__dlVintedStop=false;window.__dlTry={};", null)
            fieldStatus.clear()
        }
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
        WebMode.LOGIN -> "Log in to ${p?.label ?: if (screen.url.contains("buyee")) "Buyee" else "UNiTY"}"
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
                        if (screen.mode == WebMode.LOGIN && p == null && screen.url.contains("unityb2b")) store.setBool(K.UNITY_CONNECTED, true)
                        if (screen.mode == WebMode.LOGIN && p == null && screen.url.contains("buyee")) store.setBool(K.BUYEE_CONNECTED, true)
                        CookieManager.getInstance().flush()
                        // Posted but the new listing's page never opened here: ask whether it went through.
                        if (screen.mode == WebMode.POST && captured == null && p != null && p.isMarketplace && item != null) {
                            askPosted = true
                        } else onClose()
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
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = if (bannerOpen) 12.dp else 2.dp)) {
                        // Collapse the helper so the site gets the whole screen (some menus need the room).
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (bannerOpen) "DiaLister helper" else progress, style = MaterialTheme.typography.labelMedium,
                                maxLines = 1, modifier = Modifier.weight(1f))
                            TextButton(onClick = { confirmBrowser = true }) { Text("Open in browser") }
                            TextButton(onClick = { bannerOpen = !bannerOpen }) { Text(if (bannerOpen) "Hide ▲" else "Show ▼") }
                        }
                        if (bannerOpen) {
                        Text(progress, style = MaterialTheme.typography.bodySmall)
                        if (fieldStatus.isNotEmpty()) Text(
                            fieldStatus.entries.joinToString("  ") { (k, v) -> (if (v) "✓ " else "✗ ") + k },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        // Tap to copy anything the form didn't take
                        if (item != null && p != null) {
                            val chips = buildList {
                                if (p == Platform.DEPOP) add("SKU" to shop.diasplits.lister.Barcodes.code(item))
                                if (p == Platform.DEPOP && item.brand.isNotBlank()) add("Brand" to item.brand)
                                Marketplaces.conditionLabels(p, item.condition).firstOrNull()?.let { add("Condition" to it) }
                                if (p == Platform.DEPOP) add("Size" to Marketplaces.parcelSize(item))
                                if (p == Platform.VINTED) Marketplaces.vintedSize(item).takeIf { it.isNotBlank() }?.let { add("Size" to it) }
                                if (item.price.isNotBlank()) add("Price" to item.price)
                            }
                            Row(
                                Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                chips.forEach { (label, value) ->
                                    Surface(
                                        onClick = {
                                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText(label, value))
                                            android.widget.Toast.makeText(ctx, "Copied $label: $value", android.widget.Toast.LENGTH_SHORT).show()
                                        },
                                        shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                    ) {
                                        Text("$label: $value  ⧉", style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                                    }
                                }
                            }
                        }
                        Text(
                            "Tap a chip to copy it. Pick anything without a ✓ (or with ✗), then post. Afterwards, open the new listing so the app saves its link.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { inject(manual = true) }) { Text("Fill again") }
                            TextButton(onClick = {
                                webView?.evaluateJavascript(FORM_REPORT_JS) { raw ->
                                    val txt = runCatching { org.json.JSONArray("[$raw]").getString(0) }.getOrDefault(raw ?: "")
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(android.content.Intent.EXTRA_TEXT, "DiaLister form report (${p?.label})\n\n$txt")
                                    ctx.startActivity(android.content.Intent.createChooser(send, "Send form report"))
                                }
                            }) { Text("Form report") }
                            // Vinted's pickers can open as a grey layer with nothing on it; this closes it without leaving the page.
                            if (p == Platform.VINTED) TextButton(onClick = { webView?.evaluateJavascript(CLOSE_POPUP_JS, null) }) { Text("Close pop-up") }
                            if (captured != null) Text("✓ Link saved", color = MaterialTheme.colorScheme.primary)
                        }
                        }
                    }
                }
                WebMode.VIEW -> if (findingListing && bannerOpen) Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        TextButton(onClick = { bannerOpen = false }) { Text("Hide ▲") }
                        Text(
                            "Go to your listings and open this item. The app saves its link as soon as the listing page opens.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (captured != null) Text("✓ Listing link saved — you can go back", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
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
                            // Depop takes at most 8 photos; the rest would block posting.
                            PhotoBridge((item?.photos ?: emptyList()).let { ph -> if (p == Platform.DEPOP) ph.take(8) else ph }, onLog = { msg ->
                                // "Condition set" / "Brand: field not found" -> checklist in the banner
                                // Only a choice the page shows as kept counts as ✓ (typing into a search box doesn't).
                                val name = msg.substringBefore(":").substringBefore(" set").trim()
                                if (name in listOf("Category", "Size", "Condition", "Brand", "Package size", "SKU", "Price")) fieldStatus[name] = msg.contains(" set")
                            }) { t, d, pr, ph ->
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
    if (askPosted && p != null && item != null) {
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        // If a link for this site is already on the clipboard (e.g. from the site's Share button), start with it.
        var link by remember {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
            mutableStateOf(if (Marketplaces.parseListing(p, clip) != null) clip.trim() else "")
        }
        var checking by remember { mutableStateOf(false) }
        var linkErr by remember { mutableStateOf<String?>(null) }
        fun saveLink() {
            val text = link.trim()
            checking = true; linkErr = null
            scope.launch {
                val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Marketplaces.resolveListing(p, text) }
                checking = false
                if (id != null) {
                    store.update(item.id) {
                        it.withListing(p, PlatformListing(ListingState.LISTED, id, Marketplaces.canonicalUrl(p, id)))
                    }
                    askPosted = false
                    onClose()
                } else linkErr = "That doesn't look like a ${p.label} listing link."
            }
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askPosted = false },
            title = { Text("Did it post on ${p.label}?") },
            text = {
                Column {
                    Text("The app didn't see the new listing open, so it can't tell. If it posted, paste its link here so the app can watch it for sales.")
                    OutlinedTextField(
                        value = link, onValueChange = { link = it; linkErr = null },
                        label = { Text("Paste the link (optional)") },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    TextButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.let { link = it.trim(); linkErr = null }
                    }) { Text("Paste from clipboard") }
                    if (checking) Text("Checking the link…", style = MaterialTheme.typography.bodySmall)
                    linkErr?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(enabled = !checking, onClick = {
                    if (link.isNotBlank()) { saveLink(); return@TextButton }
                    askPosted = false
                    store.update(item.id) {
                        it.withListing(p, PlatformListing(ListingState.LISTED, message = "Live, but the app doesn't have the link yet — tap Find listing so it can watch for sales"))
                    }
                    onClose()
                }) { Text(if (link.isNotBlank()) "Save link" else "Yes, it's live") }
            },
            dismissButton = {
                TextButton(enabled = !checking, onClick = {
                    askPosted = false
                    store.update(item.id) {
                        it.withListing(p, PlatformListing(ListingState.ERROR, message = "Didn't post — tap Post to try again"))
                    }
                    onClose()
                }) { Text("No, it failed") }
            },
        )
    }

    if (confirmBrowser) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmBrowser = false },
            title = { Text("Open in your browser?") },
            text = {
                Text(
                    "Your browser can't see what DiaLister filled in, so the form there starts empty. " +
                        "To keep it: tap the site's Save draft button here first, then open your drafts in the browser or the site's app.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmBrowser = false
                    val u = webView?.url ?: return@TextButton
                    ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Open anyway") }
            },
            dismissButton = { TextButton(onClick = { confirmBrowser = false }) { Text("Cancel") } },
        )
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


/** Closes a stuck pop-up (Vinted's grey picker) without going back a page. */
private const val CLOSE_POPUP_JS = """
(function(){
  var ms = document.querySelectorAll('.ReactModal__Overlay,[role=dialog],[aria-modal=true]');
  for (var i = 0; i < ms.length; i++) {
    var x = ms[i].querySelector('[data-testid$=close-button],[data-testid*=close],[aria-label*=lose]');
    if (x) { x.click(); continue; }
    ['keydown','keyup'].forEach(function(t){ document.dispatchEvent(new KeyboardEvent(t, {key:'Escape', code:'Escape', keyCode:27, bubbles:true})); });
    if (ms[i].classList.contains('ReactModal__Overlay')) ms[i].click();
  }
})();
"""

/** Lists the form's fields and labels (no values you typed) so autofill can be matched to the page. */
private const val FORM_REPORT_JS = """
(function(){
  function vis(e){ var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; }
  function t(s){ return (s || '').replace(/\s+/g, ' ').trim().slice(0, 50); }
  var out = [location.hostname + location.pathname];
  var els = document.querySelectorAll('input,select,textarea,button,[role=combobox],[role=radio],[role=switch],[role=listbox],[aria-haspopup],label,legend,h2,h3');
  for (var i = 0; i < els.length && out.length < 260; i++) {
    var e = els[i]; if (!vis(e)) continue;
    var tag = e.tagName.toLowerCase(), bits = [tag];
    ['type','name','id','placeholder','aria-label','data-testid','role'].forEach(function(a){ var v = e.getAttribute(a); if (v) bits.push(a + '=' + t(v)); });
    if (tag === 'label' || tag === 'legend' || tag === 'h2' || tag === 'h3' || tag === 'button' || e.getAttribute('role')) bits.push('"' + t(e.innerText) + '"');
    if (tag === 'select') bits.push('options: ' + Array.prototype.slice.call(e.options, 0, 8).map(function(o){ return t(o.text); }).join(' | '));
    out.push(bits.join(' '));
  }
  // What's layered over the page (pop-ups, dim layers) and where it sits.
  out.push('--- layers ---');
  out.push('viewport ' + innerWidth + 'x' + innerHeight + ' scrollY=' + Math.round(scrollY) + ' bodyOverflow=' + getComputedStyle(document.body).overflow);
  var all = document.querySelectorAll('body *'), n = 0;
  for (var j = 0; j < all.length && n < 40; j++) {
    var el = all[j], cs = getComputedStyle(el);
    if (cs.position !== 'fixed' && cs.position !== 'sticky' && !(cs.position === 'absolute' && +cs.zIndex > 10) && el.tagName !== 'DIALOG') continue;
    var r = el.getBoundingClientRect(); if (r.width < 40 || r.height < 40) continue;
    n++;
    out.push(el.tagName.toLowerCase() + (el.id ? '#' + el.id : '') + ' cls=' + t(String(el.className)).slice(0, 40) +
      ' pos=' + cs.position + ' z=' + cs.zIndex + ' rect=' + Math.round(r.left) + ',' + Math.round(r.top) + ' ' + Math.round(r.width) + 'x' + Math.round(r.height) +
      ' vis=' + cs.visibility + ' op=' + cs.opacity + ' disp=' + cs.display + ' tf=' + t(cs.transform).slice(0, 30) + ' "' + t(el.innerText).slice(0, 40) + '"');
  }
  // Pop-ups: where their content sits and what choices are in them (for Vinted's grey pickers).
  var pops = document.querySelectorAll('.ReactModal__Content,[role=dialog],[aria-modal=true]');
  for (var q = 0; q < pops.length && q < 3; q++) {
    var pe = pops[q], pr = pe.getBoundingClientRect(), pc = getComputedStyle(pe);
    out.push('--- pop-up ' + (q + 1) + ' --- cls=' + t(String(pe.className)).slice(0, 60) + ' rect=' + Math.round(pr.left) + ',' + Math.round(pr.top) + ' ' + Math.round(pr.width) + 'x' + Math.round(pr.height) +
      ' pos=' + pc.position + ' op=' + pc.opacity + ' vis=' + pc.visibility + ' tf=' + t(pc.transform).slice(0, 40) + ' anim=' + t(pc.animationName) + ' maxH=' + pc.maxHeight + ' h=' + pc.height);
    var a = pe.parentElement, chain = [];
    for (var u = 0; u < 4 && a && a !== document.body; u++, a = a.parentElement) { var ac = getComputedStyle(a); chain.push(a.tagName.toLowerCase() + ' op=' + ac.opacity + ' tf=' + t(ac.transform).slice(0, 30) + ' ov=' + ac.overflow); }
    out.push('parents: ' + chain.join(' < '));
    var kids = pe.querySelectorAll('button,[role=option],[role=radio],li,label,input'), seen = 0;
    for (var v = 0; v < kids.length && seen < 25; v++) {
      var kr = kids[v].getBoundingClientRect(), kt = t(kids[v].innerText || kids[v].getAttribute('aria-label') || '');
      if (!kt && kids[v].tagName !== 'INPUT') continue; seen++;
      out.push('  ' + kids[v].tagName.toLowerCase() + (kids[v].getAttribute('data-testid') ? ' testid=' + t(kids[v].getAttribute('data-testid')) : '') + ' "' + kt + '" at ' + Math.round(kr.left) + ',' + Math.round(kr.top) + ' ' + Math.round(kr.width) + 'x' + Math.round(kr.height));
    }
  }
  var mid = document.elementFromPoint(innerWidth / 2, innerHeight / 2);
  out.push('center element: ' + (mid ? mid.tagName.toLowerCase() + ' cls=' + t(String(mid.className)).slice(0, 50) : 'none'));
  return out.join('\n');
})();
"""
