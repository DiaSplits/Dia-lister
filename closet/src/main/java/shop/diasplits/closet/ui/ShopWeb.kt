package shop.diasplits.closet.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import org.json.JSONObject
import org.json.JSONTokener
import shop.diasplits.closet.*

/** The page's visible text, with a number next to every product link and picture. */
const val READ_PAGE = """
(function(){
  var links=[],imgs=[],out=[],n=0;
  function url(u){ try { var x=new URL(u,location.href); return /^https?:$/.test(x.protocol)?x.href:''; } catch(e){ return ''; } }
  function walk(e){
    if(n>150000) return;
    if(e.nodeType===3){ var t=e.nodeValue.replace(/\s+/g,' '); if(t.trim()){ out.push(t); n+=t.length; } return; }
    if(e.nodeType!==1 || /^(SCRIPT|STYLE|NOSCRIPT|TEMPLATE|SVG|HEAD)$/i.test(e.tagName)) return;
    var s=getComputedStyle(e); if(s.display==='none'||s.visibility==='hidden') return;
    var block=!/^inline/.test(s.display); if(block) out.push('\n');
    if(e.tagName==='IMG'){ var u=url(e.currentSrc||e.src||e.getAttribute('data-src')||''); if(u&&(e.naturalWidth>=40||e.width>=40||!e.complete)){ imgs.push(u); out.push(' [IMG '+imgs.length+'] '); } return; }
    if(e.tagName==='INPUT'){ if(/^(text|number)$/.test(e.type)&&e.value) out.push(' '+e.value+' '); return; }
    var bg=/url\(["']?(https?:[^"')]+)/.exec(s.backgroundImage||''); if(bg&&e.offsetWidth>=40&&e.offsetWidth<=400){ imgs.push(bg[1]); out.push(' [IMG '+imgs.length+'] '); }
    if(e.tagName==='A'){ var h=url(e.getAttribute('href')||''); if(h){ links.push(h); out.push(' [LINK '+links.length+'] '); } }
    var kids=(e.shadowRoot||e).childNodes; for(var i=0;i<kids.length;i++) walk(kids[i]);
    if(e.tagName==='IFRAME'){ try { walk(e.contentDocument.body); } catch(x){} }
    if(block) out.push('\n');
  }
  walk(document.body);
  return JSON.stringify({text:out.join('').replace(/[ \t]*\n\s*/g,'\n'),links:links,images:imgs,url:location.href,title:document.title});
})()
"""

fun parsePage(raw: String?): Marked? = runCatching {
    val o = JSONObject(JSONTokener(raw).nextValue() as String)
    Marked("Page: ${o.optString("title")} ${o.optString("url").substringBefore("?")}\n" + o.getString("text"), o.optJSONArray("links").strings(), o.optJSONArray("images").strings())
}.getOrNull()

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShopScreen(store: Store, name: String, start: String, onClose: () -> Unit, onDone: () -> Unit) {
    var web by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var here by remember { mutableStateOf(start) }
    val job = rememberJob()
    BackHandler { val w = web; if (w != null && w.canGoBack()) w.goBack() else onClose() }
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = { TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Column { Text(name.ifBlank { "Shop" }, maxLines = 1); Text(Uri.parse(here).host.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1) } },
            navigationIcon = { IconButton(onClose) { Icon(Icons.Filled.Close, "Close shop") } }) },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    JobLine(job)
                    if (job.note == null && job.busy == null) Hint("Open your orders and scroll until the ones you want have loaded.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({
                            val w = web ?: return@Button
                            w.evaluateJavascript(READ_PAGE) { raw ->
                                val page = parsePage(raw)
                                if (page == null || page.text.length < 40) job.note = "This page hasn't loaded yet. Give it a moment and try again."
                                else job.run("Reading orders. This can take a minute…") { Importer.read(store, "the $name website", page, referer = here) }
                            }
                        }, Modifier.weight(1f), enabled = job.busy == null) { Text("Read orders") }
                        if (job.note != null) OutlinedButton(onDone) { Text("See purchases") }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.userAgentString = Http.AGENT
                    settings.loadWithOverviewMode = true; settings.useWideViewPort = true; settings.builtInZoomControls = true; settings.displayZoomControls = false
                    settings.allowFileAccess = false; settings.allowContentAccess = false
                    CookieManager.getInstance().setAcceptCookie(true); CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        // Shops try to jump to their own app (aliexpress://…): stay here instead.
                        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = r.url.scheme !in listOf("http", "https")
                        override fun onPageStarted(v: WebView, u: String, i: android.graphics.Bitmap?) { loading = true; here = u }
                        override fun onPageFinished(v: WebView, u: String) { loading = false; here = u }
                    }
                    loadUrl(start); web = this
                }
            }, onRelease = { it.destroy() })
        }
    }
}

/** Something was shared into the app from another one. */
@Composable
fun SharedScreen(store: Store, closet: Closet, files: List<Uri>, onBack: () -> Unit, onRead: () -> Unit) {
    val ctx = LocalContext.current
    val job = rememberJob()
    var picking by remember { mutableStateOf(false) }
    val pictures = remember { files.filter { ctx.contentResolver.getType(it)?.startsWith("image/") == true } }
    Page("Add to closet", onBack) {
        Hint(if (files.size == 1) "One file shared." else "${files.size} files shared.")
        if (pictures.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { pictures.take(3).forEach { AsyncImage(it, null, Modifier.size(104.dp)) } }
        JobLine(job)
        if (job.note != null) Button(onRead) { Text("See purchases") }
        else {
            Button({ job.run("Reading…") { say -> files.mapIndexed { i, u -> say("Reading ${i + 1} of ${files.size}…"); Importer.receipt(store, Media.read(ctx, u)) }.joinToString("\n") } }, Modifier.fillMaxWidth(), enabled = job.busy == null) { Text("Read as a receipt") }
            if (pictures.isNotEmpty()) OutlinedButton({ picking = true }, Modifier.fillMaxWidth(), enabled = job.busy == null) { Text("Add as costume photos") }
        }
    }
    if (picking) CostumePicker(closet, "Add photos to which costume?", null, { picking = false }) { id ->
        picking = false
        job.run("Adding photos…") {
            val n = pictures.mapNotNull { Media.addImage(store, it) }
            store.update { c -> c.costume(id)?.let { c.put(it.copy(photos = it.photos + n)) } ?: c }
            "Added ${n.size} photo${if (n.size == 1) "" else "s"}."
        }
    }
}
