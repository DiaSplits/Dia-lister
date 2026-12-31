package shop.diasplits.closet.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

/** Every sizeable picture on a listing, wide ones first: that's the shape of most size charts. */
const val LIST_PICTURES = """
(function(){
  var seen={},out=[];
  function add(u,w,h){ try { u=new URL(u,location.href).href; } catch(e){ return; } if(!/^https?:/.test(u)||seen[u]||w<200||h<80) return; seen[u]=1; out.push({u:u,r:w/h}); }
  function walk(root){
    root.querySelectorAll('*').forEach(function(e){
      if(e.tagName==='IMG') add(e.currentSrc||e.src||'',e.naturalWidth,e.naturalHeight);
      if(e.shadowRoot) walk(e.shadowRoot);
      if(e.tagName==='IFRAME'){ try { walk(e.contentDocument); } catch(x){} }
    });
  }
  walk(document);
  out=out.map(function(x,i){ x.i=i; x.k=x.r>=1.2?0:1; return x; }).sort(function(a,b){ return a.k-b.k||b.i-a.i; });
  return JSON.stringify(out.slice(0,80).map(function(x){ return x.u; }));
})()
"""

/** Neither words nor a picture anywhere on the page. */
const val IS_BLANK = """
(function(){ var b=document.body; if(!b) return true; if((b.innerText||'').trim().length>=20) return false;
  return !Array.prototype.some.call(document.images,function(i){ return i.naturalWidth>=80; }); })()
"""

fun parsePage(raw: String?): Marked? = runCatching {
    val o = JSONObject(JSONTokener(raw).nextValue() as String)
    Marked("Page: ${o.optString("title")} ${o.optString("url").substringBefore("?")}\n" + o.getString("text"), o.optJSONArray("links").strings(), o.optJSONArray("images").strings())
}.getOrNull()

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShopScreen(store: Store, name: String, start: String, onClose: () -> Unit, onDone: () -> Unit, onChart: ((String) -> Unit)? = null) {
    val ctx = LocalContext.current
    var web by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var here by remember { mutableStateOf(start) }
    val job = rememberJob()
    var round by remember { mutableStateOf(0) }
    var blank by remember { mutableStateOf(false) }
    var pictures by remember { mutableStateOf<List<String>?>(null) }
    fun keepChart(make: () -> String?) = job.run("Saving the size chart…") { val f = make() ?: throw AppError("That picture couldn't be saved. Try Snap the screen instead."); withContext(Dispatchers.Main) { pictures = null; onChart?.invoke(f) }; null }
    BackHandler { val w = web; if (w != null && w.canGoBack()) w.goBack() else onClose() }
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = { TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Column { Text(name.ifBlank { "Shop" }, maxLines = 1); Text(Uri.parse(here).host.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1) } },
            navigationIcon = { IconButton(onClose) { Icon(Icons.Filled.Close, "Close shop") } }) },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    JobLine(job)
                    if (onChart != null) {
                        if (blank) Hint("This listing isn't showing here. Open it in your browser or the shop's app, take a screenshot of the size chart, share it to Cesaille's Closet and choose Save as a size chart.")
                        else if (job.busy == null) Hint("Scroll to the size chart so it loads, then pick it. If it's text and not a picture, snap the screen.")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ web?.evaluateJavascript(LIST_PICTURES) { raw ->
                                val l = runCatching { org.json.JSONArray(JSONTokener(raw).nextValue() as String).strings() }.getOrDefault(emptyList())
                                if (l.isEmpty()) job.note = "No pictures have loaded yet. Scroll down and try again." else { job.note = null; pictures = l }
                            } }, Modifier.weight(1f), enabled = job.busy == null) { Text("Pick the chart") }
                            OutlinedButton({
                                val w = web ?: return@OutlinedButton
                                val b = android.graphics.Bitmap.createBitmap(w.width, w.height, android.graphics.Bitmap.Config.ARGB_8888)
                                android.graphics.Canvas(b).also { it.translate(-w.scrollX.toFloat(), -w.scrollY.toFloat()); w.draw(it) }
                                keepChart { java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().let { Media.addImage(store, it) } }
                            }, enabled = job.busy == null) { Text("Snap the screen") }
                        }
                        TextButton({ openUrl(ctx, start) }) { Text("Open in my browser") }
                    }
                    else if (job.note == null && job.busy == null) Hint("Open your orders and scroll until the ones you want have loaded.")
                    if (onChart == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            key(round) { AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.userAgentString = browserName(settings.userAgentString).ifBlank { Http.AGENT }
                    settings.loadWithOverviewMode = true; settings.useWideViewPort = true; settings.builtInZoomControls = true; settings.displayZoomControls = false
                    settings.allowFileAccess = false; settings.allowContentAccess = false
                    CookieManager.getInstance().setAcceptCookie(true); CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        // Shops try to jump to their own app (aliexpress://…): stay here instead.
                        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = r.url.scheme !in listOf("http", "https")
                        override fun onPageStarted(v: WebView, u: String, i: android.graphics.Bitmap?) { loading = true; here = u }
                        // Android can stop a page to free memory. Unhandled, that closes the whole app.
                        override fun onRenderProcessGone(v: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean { web = null; pictures = null; round++; job.note = "The page stopped, so it was opened again."; return true }
                        override fun onPageFinished(v: WebView, u: String) {
                            loading = false; here = u
                            // Listings fill in after the page itself has loaded, so look a little later.
                            if (onChart != null) v.postDelayed({ if (web === v && here == u) v.evaluateJavascript(IS_BLANK) { if (it == "true" && here == u) { blank = true; ActivityLog.problem("A listing stayed blank: ${Uri.parse(u).host}, ${Regex("Chrome/\\d+").find(v.settings.userAgentString)?.value}") } else blank = false } }, 6000)
                        }
                    }
                    loadUrl(when { round == 0 -> start; round <= 2 -> here; else -> "about:blank" }) // a page that keeps dying isn't tried forever
                    web = this
                }
            }, onRelease = { w -> w.stopLoading(); android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ w.destroy() }, 500) }) }
        }
    }
    pictures?.let { l -> ModalBottomSheet({ pictures = null }) {
        Column(Modifier.padding(horizontal = 16.dp)) { Text("Which one is the size chart?", style = MaterialTheme.typography.titleLarge); JobLine(job) }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(l) { u ->
                AsyncImage(coil.request.ImageRequest.Builder(LocalContext.current).data(u).setHeader("Referer", here).setHeader("User-Agent", Http.AGENT).build(), "Listing picture ${l.indexOf(u) + 1}",
                    Modifier.fillMaxWidth().heightIn(min = 80.dp, max = 320.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = job.busy == null) { val from = here; keepChart { Media.download(store, u, from) } }, contentScale = ContentScale.Fit)
            }
        }
    } }
}

/** Something was shared into the app from another one. */
@Composable
fun SharedScreen(store: Store, closet: Closet, files: List<Uri>, onBack: () -> Unit, onRead: () -> Unit) {
    val ctx = LocalContext.current
    val job = rememberJob()
    var charting by remember { mutableStateOf(false) }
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
            if (pictures.isNotEmpty()) OutlinedButton({ charting = true }, Modifier.fillMaxWidth(), enabled = job.busy == null) { Text("Save as a size chart") }
        }
    }
    if (charting) {
        val options = closet.purchases.filter { it.kind !in listOf(Kind.SHIPPING, Kind.MATERIAL, Kind.MAKEUP) }.sortedByDescending { it.date }
        AlertDialog({ charting = false }, confirmButton = { TextButton({ charting = false }) { Text("Cancel") } }, title = { Text("Whose size chart is it?") }, text = {
            LazyColumn {
                if (options.isEmpty()) item { Hint("Add the piece first, then share the chart again.") }
                items(options, key = { it.id }) { o ->
                    Column(Modifier.fillMaxWidth().clickable {
                        charting = false
                        job.run("Saving the size chart…") {
                            val n = pictures.mapNotNull { Media.addImage(store, it) }
                            store.update { c -> c.purchase(o.id)?.let { c.put(it.copy(charts = it.charts + n)) } ?: c }
                            "Size chart saved with ${o.name}."
                        }
                    }.padding(vertical = 10.dp)) { Text(o.name, style = MaterialTheme.typography.titleSmall, maxLines = 2); Hint(listOf(o.store, closet.costume(o.costumeId)?.name.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")) }
                }
            }
        })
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
