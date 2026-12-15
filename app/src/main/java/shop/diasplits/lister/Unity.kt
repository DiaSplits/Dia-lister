package shop.diasplits.lister

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.async
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Reads your UNiTY B2B account (with the login you made inside the app):
 * order history, each order's items, and each product's release / US arrival month.
 */
object Unity {
    const val LOGIN_URL = "https://unityb2b.com/customer/account/login/"
    private const val BASE = "https://unityb2b.com"

    class NotLoggedIn : Exception("Log in to UNiTY first (Settings → Marketplace logins).")

    private fun cents(s: String): Long =
        Regex("([\\d,]+(?:\\.\\d+)?)").find(s)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let { Math.round(it * 100) } ?: 0

    private val HISTORY_JS = """
        (function(){
          function cell(tr, label, i){ var c = tr.querySelector('td[data-th="'+label+'"]'); if(!c){ c = tr.querySelectorAll('td')[i]; } return c ? c.innerText.trim() : ''; }
          var out = [];
          [].slice.call(document.querySelectorAll('table tbody tr')).forEach(function(tr){
            var a = tr.querySelector('a[href*="/sales/order/view/"]'); if(!a) return;
            out.push({no: cell(tr,'Order #',0), date: cell(tr,'Date',1), total: cell(tr,'Order Total',3), status: cell(tr,'Status',4), view: a.href});
          });
          return JSON.stringify({url: location.href, orders: out});
        })()
    """.trimIndent()

    private val ORDER_JS = """
        (function(){
          var seen = {}, out = [];
          [].slice.call(document.querySelectorAll('tr')).forEach(function(tr){
            var t = tr.innerText || ''; var m = t.match(/Ordered\s*:?\s*(\d+)/i); if(!m) return;
            var skuEl = tr.querySelector('[data-th="SKU"], td.sku, .col.sku');
            var sku = skuEl ? skuEl.innerText.trim() : ((t.match(/\b(\d{8,14})\b/) || [])[1] || '');
            if(!sku || seen[sku]) return; seen[sku] = 1;
            var nameEl = tr.querySelector('.product-item-name, [data-th="Product Name"] strong, td.name strong, .col.name strong');
            var name = nameEl ? nameEl.innerText.trim() : t.split('\n')[0].trim();
            var priceEl = tr.querySelector('[data-th="Price"] .price, td.price .price, .col.price .price');
            var price = priceEl ? priceEl.innerText : ((t.match(/\$[\d,]+\.\d\d/) || [''])[0]);
            out.push({sku: sku, name: name.replace(/\s+/g,' '), qty: +m[1], price: price});
          });
          var d = (document.querySelector('.order-date') || {}).innerText || '';
          return JSON.stringify({url: location.href, date: d, lines: out});
        })()
    """.trimIndent()

    private val PRODUCT_JS = """
        (function(){
          var m = {};
          [].slice.call(document.querySelectorAll('table tr')).forEach(function(tr){
            var c = tr.querySelectorAll('th,td'); if(c.length == 2){ m[c[0].innerText.trim()] = c[1].innerText.trim(); }
          });
          var img = (document.querySelector('meta[property="og:image"]') || {}).content || '';
          var sku = ((document.body.innerText || '').match(/SKU#?\s*:?\s*(\d{8,14})/) || [])[1] || '';
          var links = [].slice.call(document.querySelectorAll('a.product-item-link')).map(function(a){ return a.href; });
          return JSON.stringify({url: location.href, spec: m, img: img, sku: sku, links: links});
        })()
    """.trimIndent()

    private suspend fun run(ctx: Context, url: String, js: String): JSONObject {
        val raw = PageReader.eval(ctx, url, js) ?: throw Exception("UNiTY didn't load. Check your internet and try again.")
        val o = JSONObject(raw)
        if (o.optString("url").contains("/customer/account/login")) throw NotLoggedIn()
        return o
    }

    private val dateIn = listOf(SimpleDateFormat("M/d/yy", Locale.US), SimpleDateFormat("MMMM d, yyyy", Locale.US))
    private fun parseDate(s: String): Long = dateIn.firstNotNullOfOrNull { f -> runCatching { f.parse(s.trim())?.time }.getOrNull() } ?: 0L

    /**
     * Imports new orders (all of them with [full]) and looks up release months for products not checked yet.
     * [progress] gets short status lines for the screen.
     */
    suspend fun sync(ctx: Context, full: Boolean = false, progress: (String) -> Unit = {}): String {
        val ss = SupplyStore.get(ctx)
        val have = ss.orderNos()
        val orders = mutableListOf<JSONObject>()
        for (page in 1..10) {
            progress("Reading your order history (page $page)…")
            val o = run(ctx, "$BASE/sales/order/history/?limit=50&p=$page", HISTORY_JS)
            val list = o.optJSONArray("orders") ?: JSONArray()
            var added = 0
            for (i in 0 until list.length()) {
                val ord = list.getJSONObject(i)
                if (orders.none { it.optString("no") == ord.optString("no") }) { orders += ord; added++ }
            }
            // Stop at the last page, or once we reach orders we already have.
            if (added == 0 || list.length() < 50) break
            if (!full && list.let { a -> (0 until a.length()).any { a.getJSONObject(it).optString("no") in have } }) break
        }
        val todo = orders.filter { full || it.optString("no") !in have }
        var newLines = 0
        todo.forEachIndexed { i, ord ->
            val no = ord.optString("no")
            progress("Reading order #$no (${i + 1} of ${todo.size})…")
            val o = runCatching { run(ctx, ord.optString("view"), ORDER_JS) }.getOrElse { if (it is NotLoggedIn) throw it else return@forEachIndexed }
            val date = parseDate(ord.optString("date")).takeIf { it > 0 } ?: parseDate(o.optString("date"))
            val ls = o.optJSONArray("lines") ?: JSONArray()
            val lines = (0 until ls.length()).map { j ->
                val l = ls.getJSONObject(j)
                SupplyLine(
                    key = "$no:${l.optString("sku")}", orderNo = no, orderDate = date, sku = l.optString("sku"),
                    name = l.optString("name"), qty = l.optInt("qty"), unitCents = cents(l.optString("price")),
                )
            }
            newLines += lines.size
            ss.upsert(lines)
        }
        val found = lookUpProducts(ctx, progress)
        val shared = SupplyStore.shareMonths(ss.lines.value)
        ss.updateAll { l -> shared.firstOrNull { it.key == l.key } ?: l }
        var web = ""
        if (ss.lines.value.any { it.status != "arrived" && it.month.isBlank() } && Gemini.configured(Store.get(ctx))) {
            web = " " + kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { webMonths(ctx, force = false, progress = progress) }
        }
        fillEstimates(ctx)
        val missing = ss.lines.value.count { it.status != "arrived" && it.month.isBlank() }
        Store.get(ctx).setLong(K.UNITY_LAST_SYNC, System.currentTimeMillis())
        return buildString {
            append(if (todo.isEmpty()) "No new orders." else "Imported ${todo.size} order(s), $newLines item line(s).")
            if (found > 0) append(" Found release months for $found product(s).")
            if (missing > 0) append(" $missing item(s) still need a month.")
            if (web.isNotBlank()) append(web)
        }.also { ActivityLog.add("unity", "UNiTY sync: $it") }
    }

    /** Looks up each product we haven't checked yet. */
    private suspend fun lookUpProducts(ctx: Context, progress: (String) -> Unit): Int {
        val ss = SupplyStore.get(ctx)
        val skus = ss.lines.value.filter { !it.looked && it.sku.isNotBlank() }.map { it.sku }.distinct()
        var found = 0
        skus.forEachIndexed { i, sku ->
            progress("Looking up release months (${i + 1} of ${skus.size})…")
            val info = runCatching { product(ctx, sku) }.getOrElse { if (it is NotLoggedIn) throw it else null }
            ss.updateAll { l ->
                if (l.sku != sku) l
                else if (info == null) l.copy(looked = true)
                else {
                    val m = info.optJSONObject("spec") ?: JSONObject()
                    fun f(vararg keys: String) = keys.firstNotNullOfOrNull { k -> m.keys().asSequence().firstOrNull { it.equals(k, true) }?.let { m.optString(it) } }.orEmpty()
                    val rel = SupplyStore.parseMonth(f("Release Date (Estimate)", "Release Date"))
                    val arr = SupplyStore.parseMonth(f("US Arrival (Estimate)", "US Arrival", "Arrival (Estimate)"), last = true)
                    if (rel.isNotBlank() || arr.isNotBlank()) found++
                    l.copy(
                        looked = true,
                        release = rel.ifBlank { l.release }, arrival = arr.ifBlank { l.arrival },
                        dateNote = if (rel.isNotBlank() || arr.isNotBlank()) "" else l.dateNote,
                        series = f("Series").ifBlank { l.series }, srpCents = cents(f("SRP")).takeIf { it > 0 } ?: l.srpCents,
                        size = f("Product Size").ifBlank { l.size }, manufacturer = f("Manufacturer").ifBlank { l.manufacturer },
                        image = info.optString("img").ifBlank { l.image },
                    )
                }
            }
        }
        return found
    }

    /** Finds the product page for a barcode. Returns its details, or null if UNiTY took the page down. */
    private suspend fun product(ctx: Context, sku: String): JSONObject? {
        val s = run(ctx, "$BASE/catalogsearch/result/?q=$sku", PRODUCT_JS)
        fun isIt(o: JSONObject): Boolean {
            val spec = o.optJSONObject("spec") ?: return false
            return o.optString("sku") == sku || spec.optString("Barcode") == sku
        }
        if (isIt(s)) return s // search went straight to the product
        val links = s.optJSONArray("links") ?: return null
        for (i in 0 until minOf(3, links.length())) {
            val p = run(ctx, links.getString(i), PRODUCT_JS)
            if (isIt(p)) return p
        }
        return null
    }

    // ---------------- release months from the web ----------------

    private fun addMonths(m: String, n: Int): String = runCatching {
        val f = SimpleDateFormat("yyyy-MM", Locale.US)
        val c = java.util.Calendar.getInstance().apply { time = f.parse(m)!!; add(java.util.Calendar.MONTH, n) }
        f.format(c.time)
    }.getOrDefault(m)

    private fun monthsBetween(a: String, b: String): Int? = runCatching {
        val (ya, ma) = a.split("-").map { it.toInt() }; val (yb, mb) = b.split("-").map { it.toInt() }
        (yb - ya) * 12 + (mb - ma)
    }.getOrNull()

    /** How long UNiTY usually takes after the Japan release, from your own items that show both (default 2 months). */
    fun usualGap(lines: List<SupplyLine>): Int {
        val gaps = lines.filter { it.dateNote.isBlank() && it.release.isNotBlank() && it.arrival.isNotBlank() }
            .mapNotNull { monthsBetween(it.release, it.arrival) }.filter { it in 0..8 }.sorted()
        return if (gaps.isEmpty()) 2 else gaps[gaps.size / 2]
    }

    /**
     * Asks Gemini (with Google Search) for the Japan release month of items that still need one,
     * then adds UNiTY's usual delay to estimate US arrival. One request covers several release groups.
     */
    fun webMonths(ctx: Context, force: Boolean = true, progress: (String) -> Unit = {}): String {
        val store = Store.get(ctx)
        if (!Gemini.configured(store)) return "Add your Gemini key in Settings to look months up online."
        val ss = SupplyStore.get(ctx)
        // Automatic runs skip items already searched once, to save your Gemini allowance.
        val tried = store.str("unity_web_tried").split(",").filter { it.isNotBlank() }.toMutableSet()
        // Items with only a rough estimate are searched again too.
        val need = ss.lines.value.filter { it.source == "UNiTY" && it.status != "arrived" && (it.month.isBlank() || it.dateNote.startsWith("Estimate")) && (force || it.key !in tried) }
        if (need.isEmpty()) { fillEstimates(ctx); return "Every item already has a month." }
        val groups = mutableListOf<MutableList<SupplyLine>>()
        need.forEach { l -> groups.firstOrNull { g -> SupplyStore.sameRelease(g[0], l) }?.add(l) ?: groups.add(mutableListOf(l)) }
        val gap = usualGap(ss.lines.value)
        var found = 0
        // Newest orders first (most likely still coming), 10 groups per search, spaced out to stay under per-minute limits.
        groups.sortByDescending { g -> g.maxOf { it.orderDate } }
        groups.chunked(10).forEachIndexed { ci, chunk ->
            if (ci > 0) Thread.sleep(6_000)
            progress("Searching online for release months (${ci * 10 + 1}–${ci * 10 + chunk.size} of ${groups.size})…")
            val list = chunk.mapIndexed { i, g ->
                val l = g.first()
                "$i. ${l.name.removeSuffix(" Pre Order")} | JAN/barcode ${l.sku}" +
                    (if (l.manufacturer.isNotBlank()) " | ${l.manufacturer}" else "") +
                    (if (g.size > 1) " | same release as: " + g.drop(1).take(3).joinToString("; ") { it.name.removeSuffix(" Pre Order") } else "")
            }.joinToString("\n")
            val prompt = """
                Find the official JAPAN release month for each of these anime figures / goods (prize figures, plush, blind boxes, mascots).
                Search by the JAN barcode AND by the product name; also try the Japanese product name (character name in Japanese + product line,
                e.g. "ぬいぐるみ", "プライズ", "フィギュア"). Good sources: amiami.com / amiami.jp, Hobby Search (1999.co.jp), HLJ, Good Smile,
                Taito / SEGA / Furyu / Bandai Spirits / Banpresto prize schedules (プライズ 登場時期), Bushiroad, Animate.
                Only give a month you actually found for THIS product (not a different version or color). If not found, use "".
                Also give the URL of the best product page you found for it (a shop or maker page with its photo), or "".
                Reply with ONLY a JSON array, no other text:
                [{"i":0,"month":"YYYY-MM","source":"site name","page":"https://..."}]

                $list
            """.trimIndent()
            val out = runCatching {
                Gemini.generate(store, JSONArray().put(JSONObject().put("text", prompt)), json = true, maxTokens = 1200, search = true)
            }.getOrElse {
                val limit = (it.message ?: "").contains("429")
                val why = if (limit) "Gemini's limit for now was reached. Tap Find release months online again later to continue." else (it.message ?: "")
                return if (found > 0) "Found $found month(s) online, then paused. $why" else "Online lookup paused. $why"
            }
            chunk.flatten().forEach { tried += it.key }
            store.setStr("unity_web_tried", tried.toList().takeLast(800).joinToString(","))
            val arr = runCatching { JSONArray(out.substring(out.indexOf('['), out.lastIndexOf(']') + 1)) }.getOrNull() ?: return@forEachIndexed
            for (k in 0 until arr.length()) {
                val r = arr.optJSONObject(k) ?: continue
                val g = chunk.getOrNull(r.optInt("i", -1)) ?: continue
                r.optString("page").takeIf { it.startsWith("http") }?.let { pg -> savePage(store, g.first().sku, pg) }
                val rel = Regex("^(20\\d\\d)-(\\d{1,2})").find(r.optString("month").trim())?.let { "%s-%02d".format(it.groupValues[1], it.groupValues[2].toInt()) } ?: continue
                val src = r.optString("source").take(30)
                val keys = g.map { it.key }.toSet()
                r.optString("page").takeIf { it.startsWith("http") }?.let { pg -> savePage(store, g.first().sku, pg) }
                ss.updateAll { l ->
                    if (l.key !in keys || l.month.isNotBlank()) l
                    else l.copy(release = rel, arrival = addMonths(rel, gap), dateNote = "Web: Japan ${SupplyStore.monthLabel(rel)}${if (src.isNotBlank()) " ($src)" else ""}, +$gap mo for US")
                }
                found++
            }
        }
        // Second pass: one item per search for what's still missing (more careful, max 8 per run).
        val stillMissing = groups.filter { g -> g.all { l -> ss.lines.value.firstOrNull { it.key == l.key }?.let { it.month.isBlank() || it.dateNote.startsWith("Estimate") } == true } }
        for ((n, g) in stillMissing.take(8).withIndex()) {
            Thread.sleep(5_000)
            progress("Taking a closer look (${n + 1} of ${minOf(8, stillMissing.size)})…")
            val l = g.first()
            val prompt = """
                I need the Japan release month of ONE product. Work step by step:
                1) Search the barcode ${l.sku} and the English name "${l.name.removeSuffix(" Pre Order")}"${if (l.manufacturer.isNotBlank()) " (maker: ${l.manufacturer})" else ""}.
                2) Work out the Japanese product name and search that too (Japanese shops and the maker's prize/goods schedule).
                3) Only answer with a month you found for this exact product.
                Reply with ONLY JSON: {"month":"YYYY-MM or empty","source":"site","page":"product page URL or empty"}
            """.trimIndent()
            val res = runCatching { Gemini.generate(store, JSONArray().put(JSONObject().put("text", prompt)), json = true, maxTokens = 600, search = true) }
            if (res.isFailure) { if ((res.exceptionOrNull()?.message ?: "").contains("429")) break else continue }
            val out = res.getOrThrow()
            val o = runCatching { JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1)) }.getOrNull() ?: continue
            o.optString("page").takeIf { it.startsWith("http") }?.let { savePage(store, l.sku, it) }
            val rel = Regex("^(20\\d\\d)-(\\d{1,2})").find(o.optString("month").trim())?.let { "%s-%02d".format(it.groupValues[1], it.groupValues[2].toInt()) } ?: continue
            val src = o.optString("source").take(30)
            val keys = g.map { it.key }.toSet()
            ss.updateAll { x -> if (x.key in keys) x.copy(release = rel, arrival = addMonths(rel, gap), dateNote = "Web: Japan ${SupplyStore.monthLabel(rel)}${if (src.isNotBlank()) " ($src)" else ""}, +$gap mo for US") else x }
            found++
        }
        val estimated = fillEstimates(ctx)
        val left = ss.lines.value.count { it.status != "arrived" && it.month.isBlank() }
        return "Found $found release month(s) online." +
            (if (estimated > 0) " Estimated $estimated from your usual order-to-arrival time (marked Estimate)." else "") +
            if (left > 0) " $left item(s) still need one." else ""
    }

    private fun savePage(store: Store, sku: String, url: String) {
        val o = runCatching { JSONObject(store.str("unity_pages")) }.getOrDefault(JSONObject())
        o.put(sku, url); store.setStr("unity_pages", o.toString())
    }

    /**
     * Last resort so nothing is left blank: in-stock items (no "Pre Order" in the name) arrive about when ordered;
     * preorders get your usual time from ordering to arrival. Both are labelled so you can tell.
     */
    fun fillEstimates(ctx: Context): Int {
        val ss = SupplyStore.get(ctx)
        val f = SimpleDateFormat("yyyy-MM", Locale.US)
        val known = ss.lines.value.filter { it.dateNote.isBlank() && it.arrival.isNotBlank() && it.orderDate > 0 }
            .mapNotNull { monthsBetween(f.format(java.util.Date(it.orderDate)), it.arrival) }.filter { it in 1..18 }.sorted()
        val lead = if (known.isEmpty()) 6 else known[known.size / 2]
        var n = 0
        ss.updateAll { l ->
            if (l.source != "UNiTY" || l.status == "arrived" || l.month.isNotBlank() || l.orderDate <= 0) l
            else {
                n++
                val ordered = f.format(java.util.Date(l.orderDate))
                if (!l.name.contains("pre order", true) && !l.name.contains("preorder", true))
                    l.copy(arrival = addMonths(ordered, 1), dateNote = "Estimate: in-stock item, ships soon after ordering")
                else l.copy(arrival = addMonths(ordered, lead), dateNote = "Estimate: ~$lead months after ordering (no date found)")
            }
        }
        return n
    }

    private const val IMG_JS = """
        (function(){
          var m = document.querySelector('meta[property="og:image"], meta[name="og:image"], meta[name="twitter:image"]');
          var src = m ? m.content : '';
          if (!src) { var best = null, area = 0; [].slice.call(document.images).forEach(function(i){ var a = i.naturalWidth * i.naturalHeight; if (a > area) { area = a; best = i.currentSrc || i.src; } }); if (area > 40000) src = best; }
          return src || '';
        })()
    """

    /** The main photo on a UNiTY product page (the gallery, not just the page's share image). */
    private const val UNITY_IMG_JS = """
        (function(){
          var m = document.querySelector('meta[property="og:image"]');
          var src = m && m.content ? m.content : '';
          if (!src) { var g = document.querySelector('.fotorama__stage__frame img, .fotorama__img, .gallery-placeholder img, img.gallery-placeholder__image, .product.media img'); if (g) src = g.currentSrc || g.src; }
          if (!src) { var t = document.documentElement.innerHTML.match(/"(?:full|img)"\s*:\s*"(https?:[^"]+?\.(?:jpe?g|png|webp)[^"]*)"/i); if (t) src = t[1].replace(/\\\//g, '/'); }
          var sku = ((document.body.innerText || '').match(/SKU#?\s*:?\s*(\d{8,14})/) || [])[1] || '';
          var links = [].slice.call(document.querySelectorAll('a.product-item-link')).map(function(a){ return a.href; });
          return JSON.stringify({url: location.href, img: src, sku: sku, links: links});
        })()
    """

    /** First image result from a Bing image search (the picture's own address, not Bing's thumbnail). */
    private const val BING_JS = """
        (function(){
          var out = [];
          [].slice.call(document.querySelectorAll('a.iusc')).forEach(function(a){
            try { var m = JSON.parse(a.getAttribute('m')); if (m && m.murl) out.push(m.murl); } catch(e){}
          });
          return JSON.stringify({imgs: out.slice(0, 5)});
        })()
    """

    /** Photos you marked as wrong, by barcode, so the search picks a different one next time. */
    fun rejectImage(ctx: Context, sku: String, url: String) {
        val s = Store.get(ctx)
        val o = runCatching { JSONObject(s.str("unity_bad_images")) }.getOrDefault(JSONObject())
        val a = o.optJSONArray(sku) ?: JSONArray()
        a.put(url); o.put(sku, a); s.setStr("unity_bad_images", o.toString())
        SupplyStore.get(ctx).updateAll { x -> if (x.sku == sku) x.copy(image = "") else x }
        ActivityLog.add("unity", "Photo marked wrong for $sku")
    }

    private fun rejected(ctx: Context, sku: String): Set<String> {
        val o = runCatching { JSONObject(Store.get(ctx).str("unity_bad_images")) }.getOrDefault(JSONObject())
        val a = o.optJSONArray(sku) ?: return emptySet()
        return (0 until a.length()).map { a.getString(it) }.toSet()
    }

    private suspend fun unityImage(ctx: Context, sku: String): String? {
        val s = runCatching { run(ctx, "$BASE/catalogsearch/result/?q=$sku", UNITY_IMG_JS) }.getOrNull() ?: return null
        if (s.optString("sku") == sku && s.optString("img").startsWith("http")) return s.optString("img")
        val links = s.optJSONArray("links") ?: return null
        for (i in 0 until minOf(2, links.length())) {
            val p = runCatching { run(ctx, links.getString(i), UNITY_IMG_JS) }.getOrNull() ?: continue
            if (p.optString("sku") == sku && p.optString("img").startsWith("http")) return p.optString("img")
        }
        return null
    }

    private suspend fun bingImage(ctx: Context, query: String, skip: Set<String> = emptySet()): String? {
        val url = "https://www.bing.com/images/search?q=" + java.net.URLEncoder.encode(query, "UTF-8") + "&first=1"
        val raw = PageReader.eval(ctx, url, BING_JS, settleMs = 2000, timeoutMs = 20_000) ?: return null
        val a = runCatching { JSONObject(raw).optJSONArray("imgs") }.getOrNull() ?: return null
        return (0 until a.length()).map { a.getString(it) }.firstOrNull { it.startsWith("http") && !it.contains(".svg") && it !in skip }
    }

    /**
     * Finds a product photo for items that don't have one (shown in On the way):
     * UNiTY's own product page first, then an image search by barcode, then by name. Uses no AI.
     */
    suspend fun findImages(ctx: Context, progress: (String) -> Unit = {}): String {
        val ss = SupplyStore.get(ctx)
        val todo = ss.lines.value.filter { it.source == "UNiTY" && it.image.isBlank() && it.sku.isNotBlank() }.distinctBy { it.sku }
        if (todo.isEmpty()) return "Every item has a photo."
        val gate = kotlinx.coroutines.sync.Semaphore(3)
        var done = 0; var got = 0; var fromUnity = 0
        val lock = Any()
        kotlinx.coroutines.coroutineScope {
            todo.map { l ->
                async {
                    gate.acquire()
                    try {
                        val name = l.name.removeSuffix(" Pre Order").trim()
                        val bad = rejected(ctx, l.sku)
                        var img = unityImage(ctx, l.sku)?.takeIf { it !in bad }
                        if (img != null) synchronized(lock) { fromUnity++ }
                        if (img == null) img = bingImage(ctx, l.sku, bad)
                        if (img == null) img = bingImage(ctx, name + (if (l.manufacturer.isNotBlank()) " " + l.manufacturer else "") + " figure", bad)
                        if (img != null) {
                            ss.updateAll { x -> if (x.sku == l.sku && x.image.isBlank()) x.copy(image = img) else x }
                            synchronized(lock) { got++ }
                        }
                    } finally {
                        gate.release()
                        synchronized(lock) { done++ }
                        progress("Finding photos ($done of ${todo.size})…")
                    }
                }
            }.forEach { it.await() }
        }
        val left = ss.lines.value.filter { it.image.isBlank() }.distinctBy { it.sku }.size
        return ("Found $got photo(s) ($fromUnity from UNiTY, ${got - fromUnity} from image search)." +
            if (left > 0) " $left item(s) still without one." else "").also { ActivityLog.add("unity", it) }
    }

    // ---------------- shipment invoices ----------------

    /**
     * Reads a "Ready for Shipment" invoice PDF with AI and spreads its tariff + shipping over the items in it,
     * by price (a $15 figure carries more than a $5 mascot).
     */
    fun applyInvoice(ctx: Context, uri: Uri): String {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw Exception("Couldn't open that file.")
        return applyInvoiceBytes(ctx, bytes, "Invoice " + java.text.SimpleDateFormat("MMM d, yyyy", Locale.US).format(java.util.Date()))
    }

    /** Reads a UNiTY invoice PDF: puts it on your orders (if they're in the app) and fills in what each item cost you. */
    fun applyInvoiceBytes(ctx: Context, bytes: ByteArray, label: String): String {
        val store = Store.get(ctx)
        if (bytes.size > 15 * 1024 * 1024) throw Exception("That file is too big to read.")
        val prompt = """
            This PDF has one or more invoices from the wholesaler UNiTY Trading. Return JSON:
            {"orders":[{"order":"order number exactly as printed","lines":[{"sku":"product id / barcode digits","qty":number,"price":number}]}],
             "tariff": total of every "Tariff Surcharge" amount in the file,
             "shipping": total of every "Shipping" amount in the file,
             "tracking": "tracking number(s) if shown, comma separated"}
            Use 0 when a total isn't shown. Numbers only, no $ signs.
        """.trimIndent()
        val parts = JSONArray()
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "application/pdf").put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))))
            .put(JSONObject().put("text", prompt))
        val out = JSONObject(Gemini.generate(store, parts, json = true, maxTokens = 4096))
        val tariff = Math.round(out.optDouble("tariff", 0.0) * 100)
        val ship = Math.round(out.optDouble("shipping", 0.0) * 100)
        val lines = mutableListOf<InvLine>()
        val orders = out.optJSONArray("orders") ?: JSONArray()
        for (i in 0 until orders.length()) {
            val ls = orders.getJSONObject(i).optJSONArray("lines") ?: continue
            for (j in 0 until ls.length()) {
                val l = ls.getJSONObject(j)
                val sku = l.optString("sku").filter { it.isDigit() }
                if (sku.isNotBlank()) lines += InvLine(sku, l.optInt("qty", 1), Math.round(l.optDouble("price", 0.0) * 100))
            }
        }
        if (lines.isEmpty()) throw Exception("Couldn't find any items on that invoice.")
        val filled = KnownCosts.learn(ctx, lines, tariff, ship, label)
        val id = "inv-" + System.currentTimeMillis()
        val (units, missed) = allocate(ctx, id, System.currentTimeMillis(), tariff, ship, lines, received = false,
            label = label, tracking = out.optString("tracking"))
        val costs = "Costs saved for ${lines.size} product(s)" + (if (filled > 0) ", filled in on $filled listing(s)" else "") + "."
        if (units == 0) return "$costs These items weren't on your orders in the app (older ones), so nothing was added to On the way."
        return "Invoice added: $units item(s), tariff ${EventStore.money(tariff)} + shipping ${EventStore.money(ship)}. $costs" +
            (if (missed > 0) " $missed line(s) weren't in your imported orders." else "") +
            " Tap Paid & picked up on it once you have it."
    }

    data class InvLine(val sku: String, val qty: Int, val priceCents: Long)

    /**
     * Puts an invoice's items on your order lines, matched by barcode (UNiTY's invoice order numbers differ from the website's),
     * oldest order first, and spreads tariff + shipping over them by price.
     * Items count as arrived only when [received] (paid and picked up). Returns units matched and lines not found.
     */
    fun allocate(ctx: Context, id: String, date: Long, tariffCents: Long, shippingCents: Long, lines: List<InvLine>,
                 received: Boolean, label: String, tracking: String = ""): Pair<Int, Int> {
        val ss = SupplyStore.get(ctx)
        val taken = mutableListOf<Pair<SupplyLine, Int>>()
        var missed = 0
        for (il in lines) {
            var left = il.qty
            val cands = ss.lines.value.filter { l ->
                l.source == "UNiTY" && l.shipment.isBlank() && l.sku.trimStart('0') == il.sku.trimStart('0') && taken.none { it.first.key == l.key }
            }.sortedBy { it.orderDate }
            for (c in cands) { if (left <= 0) break; val q = minOf(left, c.qty); taken += c to q; left -= q }
            if (taken.none { it.first.sku.trimStart('0') == il.sku.trimStart('0') }) missed++
        }
        val value = taken.sumOf { (l, q) -> l.unitCents * q }.coerceAtLeast(1)
        val extra = tariffCents + shippingCents
        for ((l, q) in taken) {
            val landed = l.unitCents + (extra * l.unitCents / value)
            ss.update(l.key) { it.copy(shipment = id, landedCents = landed, arrivedQty = q, status = if (received) "arrived" else "shipped") }
        }
        if (taken.isNotEmpty()) ss.addShipment(SupplyShipment(id, date, tariffCents, shippingCents, tracking, taken.map { it.first.key }, label, received))
        return taken.sumOf { it.second } to missed
    }

    /** Paid and picked up (or not): flips that shipment's items to arrived / back to invoiced. */
    fun setReceived(ctx: Context, shipmentId: String, received: Boolean) {
        val ss = SupplyStore.get(ctx)
        val sh = ss.shipments.value.firstOrNull { it.id == shipmentId } ?: return
        ss.addShipment(sh.copy(received = received))
        ss.updateAll { l -> if (l.shipment == shipmentId) l.copy(status = if (received) "arrived" else "shipped") else l }
        ActivityLog.add("unity", "${sh.label.ifBlank { "Shipment" }}: " + if (received) "paid & picked up" else "not received yet")
    }

    /** The invoices file made from your Gmail: one entry per shipment, with whether UNiTY showed it as paid. */
    data class FileShipment(val id: String, val date: String, val label: String, val paid: Boolean, val note: String,
                            val tariffCents: Long, val shippingCents: Long, val lines: List<InvLine>)

    fun readInvoicesFile(ctx: Context, uri: Uri): List<FileShipment> {
        val txt = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: throw Exception("Couldn't open that file.")
        val o = JSONObject(txt)
        if (o.optString("type") != "dialister_unity_invoices") throw Exception("That isn't a DiaLister invoices file.")
        val a = o.optJSONArray("shipments") ?: JSONArray()
        return (0 until a.length()).map { i ->
            val s = a.getJSONObject(i)
            val ls = s.optJSONArray("lines") ?: JSONArray()
            FileShipment(
                s.optString("id"), s.optString("date"), s.optString("label"), s.optBoolean("paid", true), s.optString("note"),
                Math.round(s.optDouble("tariff", 0.0) * 100), Math.round(s.optDouble("shipping", 0.0) * 100),
                (0 until ls.length()).map { j -> ls.getJSONObject(j).let { l -> InvLine(l.optString("sku"), l.optInt("qty", 1), Math.round(l.optDouble("price", 0.0) * 100)) } },
            )
        }
    }

    /**
     * Imports the chosen shipments. [undoUninvoiced]: items marked arrived without any invoice go back to "ordered"
     * (unless you already made a listing from them).
     */
    fun importInvoices(ctx: Context, list: List<FileShipment>, receivedIds: Set<String>, undoUninvoiced: Boolean): String {
        val ss = SupplyStore.get(ctx)
        var undone = 0
        if (undoUninvoiced) ss.updateAll { l ->
            if (l.status == "arrived" && l.shipment.isBlank() && l.itemId.isBlank()) { undone++; l.copy(status = "ordered", arrivedQty = 0) } else l
        }
        var units = 0; var missed = 0; var skipped = 0
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US)
        for (fs in list.sortedBy { it.date }) {
            if (ss.shipments.value.any { it.id == fs.id }) { skipped++; continue }
            val (u, m) = allocate(ctx, fs.id, runCatching { fmt.parse(fs.date)!!.time }.getOrDefault(0L), fs.tariffCents, fs.shippingCents,
                fs.lines, received = fs.id in receivedIds, label = fs.label)
            units += u; missed += m
        }
        return ("Matched $units item(s) from your invoices." +
            (if (undone > 0) " Put $undone item line(s) without an invoice back to ordered." else "") +
            (if (missed > 0) " $missed invoice line(s) were from orders not in the app (older ones)." else "") +
            (if (skipped > 0) " $skipped shipment(s) were already imported." else "")).also { ActivityLog.add("unity", it) }
    }

    // ---------------- reminders ----------------

    /** At the start of each month: what's due this month (notification + Discord). Also a daily check for new orders. */
    suspend fun automatic(ctx: Context) {
        val store = Store.get(ctx)
        if (store.bool(K.UNITY_CONNECTED, false) && System.currentTimeMillis() - store.long(K.UNITY_LAST_SYNC, 0) > 20L * 3600_000) {
            runCatching { sync(ctx) }
        }
        val month = SupplyStore.thisMonth()
        if (store.str(K.SUPPLY_MONTH_NOTED) == month) return
        val due = SupplyStore.get(ctx).lines.value.filter { it.status != "arrived" && it.month == month }
        store.setStr(K.SUPPLY_MONTH_NOTED, month)
        if (due.isEmpty()) return
        val units = due.sumOf { it.qty }
        Notifier.notify(
            ctx, "supply".hashCode(), "📦 Arriving this month: $units item${if (units == 1) "" else "s"}",
            due.take(3).joinToString(", ") { it.name.removeSuffix(" Pre Order") } + if (due.size > 3) "…" else "", null, null,
        )
        Discord.later(ctx, "arrivals") { s ->
            Discord.post(s, Discord.generalChannel(s), "📦 **Arriving ${SupplyStore.monthLabel(month)}** (UNiTY estimate)\n" +
                due.joinToString("\n") { "• ${it.qty}× ${it.name.removeSuffix(" Pre Order")}" })
        }
    }
}
