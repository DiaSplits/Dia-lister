package shop.diasplits.lister

import android.content.Context

import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

enum class SoldCheck { SOLD, ACTIVE, UNKNOWN }

/**
 * Mercari, Depop and Vinted have no public seller APIs, so — like ResaleOS — this works through
 * your own logged-in session (the in-app browser keeps you signed in on your phone).
 *
 *  - Posting: opens the site's sell page in the app and auto-fills title, description, price and photos.
 *  - Sold checks: reads each listing's page once an hour.
 *  - Delisting: tries to remove automatically (Depop, Vinted); otherwise sends you a one-tap notification.
 *
 * These sites change without notice, so expect to tweak the patterns below now and then.
 */
object Marketplaces {

    suspend fun cookies(url: String): String = withContext(Dispatchers.Main) {
        CookieManager.getInstance().getCookie(url) ?: ""
    }

    private fun cookieValue(all: String, name: String): String =
        all.split(";").map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.substringAfter("=") ?: ""

    /** Pulls the listing ID out of a listing link. */
    fun parseListing(p: Platform, url: String): String? {
        val m = when (p) {
            Platform.MERCARI -> Regex("mercari\\.com/(?:us/)?item/(m\\d+)").find(url)
            Platform.DEPOP -> Regex("depop\\.com/products/([A-Za-z0-9_-]+)").find(url)
            Platform.VINTED -> Regex("vinted\\.[a-z.]+/items/(\\d+)").find(url)
            Platform.WIX -> null
        } ?: return null
        val id = m.groupValues[1]
        if (p == Platform.DEPOP && id in setOf("create", "edit", "new")) return null
        return id
    }

    /** Finds the first web link in pasted text (share text often has words around the link). */
    fun firstLink(text: String): String? =
        Regex("""https?://\S+""").find(text)?.value?.trimEnd('.', ',', ')', '>', '"', '\'')

    /**
     * Works out the listing ID from a pasted link, including the short share links the apps give
     * (merc.li/…, depop.app.link/…). Follows the redirect and also looks inside the page. Blocking.
     */
    fun resolveListing(p: Platform, text: String): String? {
        parseListing(p, text)?.let { return it }
        val link = firstLink(text) ?: return null
        return try {
            val req = Request.Builder().url(link)
                .header("User-Agent", Http.userAgent)
                .header("Accept", "text/html")
                .build()
            Http.client.newCall(req).execute().use { r ->
                parseListing(p, r.request.url.toString())
                    ?: r.body?.string()?.let { body -> parseListing(p, body.replace("\\/", "/")) }
            }
        } catch (e: Exception) {
            null
        }
    }

    fun canonicalUrl(p: Platform, id: String): String = when (p) {
        Platform.MERCARI -> "https://www.mercari.com/us/item/$id/"
        Platform.DEPOP -> "https://www.depop.com/products/$id/"
        Platform.VINTED -> "https://www.vinted.com/items/$id"
        Platform.WIX -> ""
    }

    fun isSellPage(p: Platform, url: String): Boolean = when (p) {
        Platform.MERCARI -> url.contains("mercari.com/sell")
        Platform.DEPOP -> url.contains("depop.com/products/create")
        Platform.VINTED -> url.contains("vinted.com/items/new")
        Platform.WIX -> false
    }

    private suspend fun get(url: String, cookieUrl: String, accept: String = "text/html"): Pair<Int, String> {
        val c = cookies(cookieUrl)
        val rb = Request.Builder().url(url)
            .header("User-Agent", Http.userAgent)
            .header("Accept", accept)
            .header("Accept-Language", "en-US,en;q=0.9")
        if (c.isNotBlank()) rb.header("Cookie", c)
        return withContext(Dispatchers.IO) { Http.call(rb.build()) }
    }

    /** Finds a value near where this listing's ID appears in the page data (avoids matching other items). */
    private fun near(html: String, id: String, re: Regex, before: Int = 1500, after: Int = 5000): String? {
        var idx = html.indexOf(id)
        var n = 0
        while (idx >= 0 && n < 60) {
            val chunk = html.substring(maxOf(0, idx - before), minOf(html.length, idx + after))
            re.find(chunk)?.let { return it.groupValues[1] }
            idx = html.indexOf(id, idx + id.length)
            n++
        }
        return null
    }

    private fun mercariStatus(html: String, id: String): SoldCheck {
        val st = near(html, id, Regex("\"(?:status|itemStatus)\"\\s*:\\s*\"([A-Za-z_]+)\""))?.lowercase() ?: return SoldCheck.UNKNOWN
        return when {
            "sold" in st || "trading" in st || "complete" in st -> SoldCheck.SOLD
            "on_sale" in st || "onsale" in st || "active" in st -> SoldCheck.ACTIVE
            else -> SoldCheck.UNKNOWN
        }
    }

    private fun depopStatus(html: String, id: String): SoldCheck {
        val v = near(html, id, Regex("\"(?:sold|isSold|status|productStatus)\"\\s*:\\s*\"?([A-Za-z_]+)\"?"))?.lowercase()
        when {
            v == null -> {}
            v == "true" || v == "sold" || v == "sold_out" || v == "soldout" || v == "purchased" -> return SoldCheck.SOLD
            v == "false" || "onsale" in v || "on_sale" in v || v == "active" -> return SoldCheck.ACTIVE
        }
        // Rendered page: a "Sold" label and no way to buy it.
        // (Only specific phrases: the page also shows "Sold" badges on other people's items.)
        val sold = Regex("This item (?:is|has been) sold|item has sold|You sold this item", RegexOption.IGNORE_CASE).containsMatchIn(html)
        val buyable = Regex(">\\s*(Buy now|Add to bag|Make offer|Edit item|Edit listing)\\s*<", RegexOption.IGNORE_CASE).containsMatchIn(html)
        return when { sold && !buyable -> SoldCheck.SOLD; buyable -> SoldCheck.ACTIVE; else -> SoldCheck.UNKNOWN }
    }

    /** Depop's own API with your login (most reliable for Depop). */
    /** Depop's remaining quantity for a listing, from its own API (null if unknown). Set by the last check. */
    val depopQtyById = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun depopQty(o: JSONObject): Int? {
        for (k in listOf("quantity", "available_quantity", "availableQuantity", "stock")) if (o.has(k) && !o.isNull(k)) return o.optInt(k)
        val sizes = o.optJSONArray("sizes") ?: o.optJSONArray("variants")
        if (sizes != null && sizes.length() > 0) {
            var sum = 0; var any = false
            for (i in 0 until sizes.length()) { val s = sizes.optJSONObject(i) ?: continue; if (s.has("quantity")) { sum += s.optInt("quantity"); any = true } }
            if (any) return sum
        }
        return null
    }

    /** Each Depop photo has its own id in its address (same for every size): how a sold-page thumbnail is matched to a listing. */
    val depopPicsById = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    fun picKeys(text: String): Set<String> =
        Regex("depop\\.com/b\\d+/\\d+/([A-Za-z0-9_-]{6,})/").findAll(text.replace("\\/", "/").replace("%2F", "/")).map { it.groupValues[1] }.toSet()

    /** Photo ids of one of your Depop listings (from the last check, or looked up now). */
    suspend fun depopPicKeys(id: String): Set<String> {
        depopPicsById[id]?.let { return it }
        depopApi(id)
        depopPicsById[id]?.let { return it }
        val (code, html) = runCatching { get(canonicalUrl(Platform.DEPOP, id), Platform.DEPOP.home) }.getOrDefault(0 to "")
        if (code !in 200..299) return emptySet()
        // The page also shows other listings: keep only photos from the same shop as the main (first) photo.
        val all = Regex("depop\\.com/b\\d+/(\\d+)/([A-Za-z0-9_-]{6,})/").findAll(html.replace("\\/", "/")).toList()
        val shop = all.firstOrNull()?.groupValues?.get(1) ?: return emptySet()
        return all.filter { it.groupValues[1] == shop }.map { it.groupValues[2] }.toSet().also { if (it.isNotEmpty()) depopPicsById[id] = it }
    }

    private suspend fun depopApi(id: String): SoldCheck {
        depopQtyById.remove(id)
        val token = cookieValue(cookies(Platform.DEPOP.home), "access_token")
        if (token.isBlank()) return SoldCheck.UNKNOWN
        for (u in listOf("https://webapi.depop.com/api/v2/products/$id/", "https://webapi.depop.com/api/v1/products/$id/")) {
            val r = Request.Builder().url(u)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", Http.userAgent)
                .header("Accept", "application/json")
                .build()
            val (code, body) = runCatching { withContext(Dispatchers.IO) { Http.call(r) } }.getOrNull() ?: continue
            if (code !in 200..299) continue
            val o = runCatching { JSONObject(body) }.getOrNull() ?: continue
            val st = o.optString("status").lowercase()
            depopQty(o)?.let { depopQtyById[id] = it }
            picKeys(body).takeIf { it.isNotEmpty() }?.let { depopPicsById[id] = it }
            if (o.optBoolean("sold") || o.optBoolean("isSold") || st in setOf("sold", "sold_out", "soldout", "purchased")) return SoldCheck.SOLD
            if (st.contains("onsale") || st.contains("on_sale") || st == "active" || o.has("sold")) return SoldCheck.ACTIVE
        }
        return SoldCheck.UNKNOWN
    }

    /** Listings whose page couldn't be read in the hidden browser lately: don't spend ~20 s on them every check. */
    private val slowFailed = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private suspend fun pageHtml(ctx: Context, url: String): String? {
        val last = slowFailed[url]
        if (last != null && System.currentTimeMillis() - last < 6L * 3600_000) return null
        return PageReader.html(ctx, url).also { if (it == null) slowFailed[url] = System.currentTimeMillis() else slowFailed.remove(url) }
    }

    /** A page that opened but still didn't say sold or for sale counts as unreadable too. */
    private fun slow(url: String, r: SoldCheck?): SoldCheck {
        if (r == null || r == SoldCheck.UNKNOWN) slowFailed[url] = System.currentTimeMillis()
        return r ?: SoldCheck.UNKNOWN
    }

    suspend fun checkSold(ctx: Context, p: Platform, l: PlatformListing): SoldCheck {
        val id = l.listingId.ifBlank { parseListing(p, l.url) ?: return SoldCheck.UNKNOWN }
        val url = canonicalUrl(p, id)
        return when (p) {
            Platform.MERCARI -> {
                val (code, html) = runCatching { get(url, p.home) }.getOrDefault(0 to "")
                val quick = if (code in 200..299) mercariStatus(html, id) else SoldCheck.UNKNOWN
                if (quick != SoldCheck.UNKNOWN) quick
                else slow(url, pageHtml(ctx, url)?.let { mercariStatus(it, id) })
            }
            Platform.DEPOP -> {
                val api = depopApi(id)
                if (api != SoldCheck.UNKNOWN) return api
                val (code, html) = runCatching { get(url, p.home) }.getOrDefault(0 to "")
                val quick = if (code in 200..299) depopStatus(html, id) else SoldCheck.UNKNOWN
                if (quick != SoldCheck.UNKNOWN) quick
                else slow(url, pageHtml(ctx, url)?.let { depopStatus(it, id) })
            }
            Platform.VINTED -> {
                val (code, body) = runCatching { get("https://www.vinted.com/api/v2/items/$id", p.home, "application/json") }.getOrDefault(0 to "")
                if (code in 200..299) {
                    val item = runCatching { JSONObject(body).optJSONObject("item") }.getOrNull()
                    if (item != null) {
                        return if (item.optBoolean("is_closed") || item.optBoolean("is_sold")) SoldCheck.SOLD else SoldCheck.ACTIVE
                    }
                }
                val html = pageHtml(ctx, url) ?: return SoldCheck.UNKNOWN
                when (near(html, id, Regex("\"(?:is_closed|isClosed|is_sold)\"\\s*:\\s*(true|false)"))) {
                    "true" -> SoldCheck.SOLD
                    "false" -> SoldCheck.ACTIVE
                    else -> SoldCheck.UNKNOWN
                }
            }
            Platform.WIX -> SoldCheck.UNKNOWN
        }
    }

    private const val MERCARI_SOLD_JS = """
        async function(){
          var wait = function(ms){ return new Promise(function(r){ setTimeout(r, ms); }); };
          if (/\/login/.test(location.pathname)) return JSON.stringify({err: 'not logged in'});
          var ids = {};
          var grab = function(){ [].slice.call(document.querySelectorAll('a[href]')).forEach(function(a){
            var m = a.getAttribute('href').match(/(m\d{9,13})/); if (m) ids[m[1]] = 1; }); };
          // The list fills in after the page loads: wait for it (up to ~10s), scrolling to load more.
          for (var i = 0; i < 14; i++) { grab(); if (Object.keys(ids).length && i > 5) break; window.scrollTo(0, document.body.scrollHeight); await wait(700); }
          grab();
          return JSON.stringify({url: location.href, ids: Object.keys(ids)});
        }
    """

    /**
     * Item IDs on your Mercari "in progress" (sold, waiting to ship) and "complete" pages: one or two page loads
     * instead of opening every listing. Null if those pages couldn't be read.
     */
    suspend fun mercariSoldIds(ctx: Context): Set<String>? {
        val out = mutableSetOf<String>()
        var ok = false
        for (page in listOf("in_progress", "complete")) {
            val raw = PageReader.evalAsync(ctx, "https://www.mercari.com/mypage/listings/$page/", MERCARI_SOLD_JS, timeoutMs = 30_000) ?: continue
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            if (o.has("err") || !o.optString("url").contains("mypage")) continue
            ok = true
            o.optJSONArray("ids")?.let { a -> for (i in 0 until a.length()) out += a.getString(i) }
        }
        return if (ok) out else null
    }

    private const val DEPOP_SOLD_JS = """
        async function(){
          var wait = function(ms){ return new Promise(function(r){ setTimeout(r, ms); }); };
          if (/login|signup/.test(location.pathname)) return JSON.stringify({err: 'not logged in'});
          var last = -1;
          for (var i = 0; i < 16; i++) {
            var n = (document.body && document.body.innerText || '').length;
            if (n > 400 && n === last && i > 4) break;
            last = n; window.scrollTo(0, document.body.scrollHeight); await wait(700);
          }
          var root = document.querySelector('main') || document.body;
          var links = [].slice.call(root.querySelectorAll('a[href]')).map(function(a){ return a.getAttribute('href') || ''; });
          var imgs = [];
          [].slice.call(root.querySelectorAll('img, source')).forEach(function(im){
            imgs.push(im.currentSrc || ''); imgs.push(im.getAttribute('src') || ''); imgs.push(im.getAttribute('srcset') || '');
          });
          [].slice.call(root.querySelectorAll('[style*="url("]')).forEach(function(el){ imgs.push(el.getAttribute('style') || ''); });
          var pics = imgs.map(function(u){ try { return decodeURIComponent(u); } catch(e) { return u; } }).join(' ');
          var rows = ((root.innerText || '').match(/sold to/gi) || []).length;
          // Each sold row as its own block of text (handle + status together, whatever order Depop lays them out in).
          // Distinct buyers inside an element: climb from "sold to" until the next step would take in another buyer's row
          // (the phone layout can repeat a buyer's name, so counting "sold to" alone stopped at the buyer cell).
          var count = function(el){ var m = (el.innerText || '').match(/sold to\s*@?[A-Za-z0-9_.\-]+/gi) || [], u = {};
            m.forEach(function(x){ u[x.toLowerCase().replace(/sold to\s*@?/, '')] = 1; }); return Object.keys(u).length; };
          var seen = [], blocks = [];
          var tw = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
          while (tw.nextNode()) {
            var t = tw.currentNode; if (!/sold to/i.test(t.nodeValue || '')) continue;
            var el = t.parentElement; if (!el) continue;
            while (el.parentElement && el.parentElement !== root && count(el.parentElement) <= 1) el = el.parentElement;
            // Still just the buyer cell? Use the table row / list item around it.
            if (!/shipped|ship by|delivered|in transit|label/i.test(el.innerText || '')) { var tr = el.closest('tr, li, [role=row]'); if (tr) el = tr; }
            if (seen.indexOf(el) >= 0) continue; seen.push(el);
            var extra = [].slice.call(el.querySelectorAll('[aria-label],[title],img[alt],[data-testid]')).map(function(x){
              return [x.getAttribute('aria-label'), x.getAttribute('title'), x.getAttribute('alt'), x.getAttribute('data-testid')].filter(Boolean).join(' '); }).join(' ');
            blocks.push(((el.innerText || '') + ' || ' + extra).replace(/\s+/g, ' ').trim().slice(0, 700));
          }
          // Filter tabs (To ship / In transit / Completed): tap each and note which buyers it lists.
          var hs = function(){ var u = {}, re = /sold to\s*@?([A-Za-z0-9_.\-]+)/gi, m, t = (root.innerText || '');
            while ((m = re.exec(t))) u[m[1].toLowerCase().replace(/\.+$/, '')] = 1; return Object.keys(u); };
          var tabEl = function(name){ var c = [].slice.call(document.querySelectorAll('button, a, [role=tab], [role=button], label, li, span'));
            return c.filter(function(e){ return (e.innerText || '').trim().toLowerCase() === name; })
                    .sort(function(a, b){ return (a.innerText || '').length - (b.innerText || '').length; })[0]; };
          var readTab = async function(name){
            var b = tabEl(name); if (!b) return null;
            var before = root.innerText || '';
            var clickable = b.closest('button, a, [role=tab], [role=button]') || b; clickable.click();
            for (var k = 0; k < 10; k++) { await wait(500); if ((root.innerText || '') !== before && k >= 2) break; }
            var last = -1;
            for (var k2 = 0; k2 < 8; k2++) { var n = (root.innerText || '').length; if (n === last) break; last = n; window.scrollTo(0, document.body.scrollHeight); await wait(600); }
            return hs();
          };
          var tabs = {};
          try {
            tabs.toShip = await readTab('to ship');
            tabs.inTransit = await readTab('in transit');
            tabs.completed = await readTab('completed');
            tabs.toShip2 = await readTab('to ship');
            var all = tabEl('all'); if (all) (all.closest('button, a, [role=tab], [role=button]') || all).click();
          } catch (e) { tabs.err = String(e); }
          return JSON.stringify({url: location.href, links: links, pics: pics.slice(0, 200000), rows: rows, blocks: blocks, tabs: tabs, text: (root.innerText || '').slice(0, 40000)});
        }
    """

    /** Your Depop sold list (Selling hub → Sold items): product links and the page text, or null if it couldn't be read. */
    suspend fun depopSold(ctx: Context): Pair<Set<String>, String>? = depopSoldPage(ctx)?.let { it.slugs to "" }

    suspend fun depopSoldPage(ctx: Context): DepopSoldPage? {
        val raw = PageReader.evalAsync(ctx, "https://www.depop.com/sellinghub/sold-items/", DEPOP_SOLD_JS, timeoutMs = 90_000) ?: return null
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (o.has("err") || !o.optString("url").contains("sellinghub")) return null
        val slugs = mutableSetOf<String>()
        o.optJSONArray("links")?.let { a -> for (i in 0 until a.length()) Regex("/products/([A-Za-z0-9_-]+)").find(a.optString(i))?.let { slugs += it.groupValues[1] } }
        val blocks = mutableListOf<String>()
        o.optJSONArray("blocks")?.let { a -> for (i in 0 until a.length()) blocks += a.optString(i) }
        val tabs = o.optJSONObject("tabs")
        fun tab(k: String): Set<String>? = tabs?.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it).lowercase() }.toSet() }
        val inTransit = tab("inTransit"); val completed = tab("completed")
        val toShip = listOfNotNull(tab("toShip"), tab("toShip2")).takeIf { it.isNotEmpty() }?.flatten()?.toSet()
        val tabDone = if (inTransit != null || completed != null) inTransit.orEmpty() + completed.orEmpty() else null
        return DepopSoldPage(slugs, o.optString("text"), picKeys(o.optString("pics")), o.optInt("rows"), Store.get(ctx), blocks, tabDone, toShip)
    }

    /** Your Depop Sold items page, read once per check: the only place a Depop sale counts as real (paid). */
    class DepopSoldPage(val slugs: Set<String>, val text: String, val pics: Set<String> = emptySet(), val rows: Int = 0, val store: Store? = null, val blocks: List<String> = emptyList(),
                        val tabDone: Set<String>? = null, val tabToShip: Set<String>? = null) {
        private val page = text.lowercase().replace(Regex("[^a-z0-9]"), "")
        val summary get() = "$rows sold rows, ${pics.size} photos"

        /**
         * Buyers whose orders all say Shipped / Delivered under "Item sold to …" (Depop sends no "on its way" alert;
         * this page is where it shows). A repeat buyer with any order still on "Ship with USPS" is left out.
         */
        /** Each sold row: buyer handle → done (Shipped / Delivered) or still waiting. */
        fun rowsByBuyer(): List<Pair<String, Boolean>> {
            val handle = Regex("sold to\\s*@?([A-Za-z0-9_.\\-]+)", RegexOption.IGNORE_CASE)
            val done = Regex("\\b(shipped|delivered|in transit|on its way|completed?|dispatched)\\b", RegexOption.IGNORE_CASE)
            val waiting = Regex("ship with|ship now|ship by|(print|get|download) (a |your )?(shipping )?label", RegexOption.IGNORE_CASE)
            val rowTexts = blocks.ifEmpty {
                // Older fallback: split the page text at each "sold to" and keep a few lines around it.
                val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                lines.indices.filter { handle.containsMatchIn(lines[it]) }.map { i -> lines.subList((i - 2).coerceAtLeast(0), (i + 4).coerceAtMost(lines.size)).joinToString(" ") }
            }
            return rowTexts.mapNotNull { row ->
                val h = handle.find(row)?.groupValues?.get(1)?.lowercase()?.trimEnd('.') ?: return@mapNotNull null
                // Visible text (before " || ") decides first; hidden labels only fill in when it says nothing.
                val seen = row.substringBefore(" || ")
                val isDone = when {
                    waiting.containsMatchIn(seen) -> false
                    done.containsMatchIn(seen) -> true
                    waiting.containsMatchIn(row) -> false
                    else -> done.containsMatchIn(row)
                }
                h to isDone
            }
        }
        /**
         * Buyers whose orders all say Shipped / Delivered (Depop sends no "on its way" alert; this page is where it shows).
         * A repeat buyer with any order still waiting is left out.
         */
        /** True when the In transit / Completed tabs were read (the reliable way). */
        val fromTabs get() = tabDone != null
        // A buyer listed under To ship is never counted as shipped, even if also under In transit (repeat buyer, or a tab that didn't switch).
        fun shippedTo(): Set<String> = tabDone?.let { it - tabToShip.orEmpty() }
            ?: rowsByBuyer().groupBy({ it.first }, { it.second }).filterValues { it.all { d -> d } }.keys
        fun waitingFor(): Set<String> = tabToShip ?: rowsByBuyer().filter { !it.second }.map { it.first }.toSet()
        val tabSummary get() = if (tabDone == null) "tabs not found" else "To ship tab ${tabToShip?.size ?: "?"}, In transit/Completed tabs ${tabDone.size}"
        /** The text of the sold card for this buyer (for the Activity log). */
        fun blockFor(handle: String): String? = blocks.firstOrNull { Regex("sold to\\s*@?" + Regex.escape(handle) + "\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        suspend fun has(item: Item): Boolean {
            val l = item.listing(Platform.DEPOP)
            val id = l.listingId.ifBlank { parseListing(Platform.DEPOP, l.url).orEmpty() }
            if (id.isNotBlank() && id in slugs) return true
            // The Sold items page shows only "Item sold to …" and a photo: match the photo.
            if (id.isNotBlank() && pics.isNotEmpty() && depopPicKeys(id).any { it in pics }) return true
            // Or a Depop "you made a sale" email for it (sent only once the buyer has paid).
            if (store != null && InvoiceMail.depopPaid(store, item)) return true
            // Depop shows titles shortened: compare the start of the title (or the description's first line Depop uses as title).
            val keys = listOf(item.title, item.description.lineSequence().firstOrNull().orEmpty())
                .map { it.lowercase().replace(Regex("[^a-z0-9]"), "").take(20) }.filter { it.length >= 10 }
            return keys.any { page.contains(it) }
        }
    }


    /** One of your Vinted items, from your own wardrobe. */
    data class VintedItem(val id: String, val title: String, val url: String, val sold: Boolean)

    private const val VINTED_JS = """
        async function(){
          var j = async function(u){ var r = await fetch(u, {credentials: 'include', headers: {'Accept': 'application/json'}}); if(!r.ok) throw ('http ' + r.status + ' ' + u); return r.json(); };
          var me = await j('/api/v2/users/current');
          var uid = me && me.user && me.user.id; if(!uid) return JSON.stringify({err: 'not logged in'});
          var out = [];
          for (var p = 1; p <= 6; p++) {
            var r = await j('/api/v2/wardrobe/' + uid + '/items?page=' + p + '&per_page=96&order=newest');
            var its = r.items || [];
            its.forEach(function(i){
              var st = String(i.status || '') + ' ' + String(i.item_closing_action || '');
              out.push({id: String(i.id), title: i.title || '', url: i.url || i.path || '',
                        sold: !!(i.is_sold || i.is_closed) || /sold/i.test(st)});
            });
            if (its.length < 96) break;
          }
          return JSON.stringify({items: out});
        }
    """

    /** Your Vinted items with sold/not sold, read inside Vinted with your login. Null if it couldn't be read. */
    suspend fun vintedWardrobe(ctx: Context): List<VintedItem>? {
        val raw = PageReader.evalAsync(ctx, "https://www.vinted.com/", VINTED_JS) ?: return null
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val a = o.optJSONArray("items") ?: return null
        return (0 until a.length()).map { i ->
            val x = a.getJSONObject(i)
            val url = x.optString("url").let { if (it.startsWith("/")) "https://www.vinted.com$it" else it }
            VintedItem(x.optString("id"), x.optString("title"), url, x.optBoolean("sold"))
        }
    }

    private fun normTitle(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    /** Finds which Vinted item is this listing, by title (for listings posted without the app catching the link). */
    fun matchVinted(item: Item, wardrobe: List<VintedItem>): VintedItem? {
        val t = normTitle(item.title)
        if (t.length < 8) return null
        val hits = wardrobe.filter { w ->
            val v = normTitle(w.title)
            v.isNotBlank() && (v == t || (v.length >= 15 && t.startsWith(v)) || (t.length >= 15 && v.startsWith(t)))
        }
        return hits.singleOrNull() ?: hits.firstOrNull { !it.sold }?.takeIf { hits.count { h -> !h.sold } == 1 }
    }

    /** Tries to take a listing down using your session. Returns false if it couldn't (you'll get a notification). */
    suspend fun autoDelist(p: Platform, l: PlatformListing): Boolean {
        val id = l.listingId.ifBlank { parseListing(p, l.url) ?: return false }
        return when (p) {
            Platform.DEPOP -> {
                val c = cookies(p.home)
                val token = cookieValue(c, "access_token")
                if (token.isBlank()) return false
                val r = Request.Builder().url("https://webapi.depop.com/api/v1/products/$id/")
                    .delete()
                    .header("Authorization", "Bearer $token")
                    .header("User-Agent", Http.userAgent)
                    .header("Cookie", c)
                    .build()
                withContext(Dispatchers.IO) { Http.call(r).first in 200..299 }
            }
            Platform.VINTED -> {
                val (code, html) = get(canonicalUrl(p, id), p.home)
                if (code !in 200..299) return false
                val csrf = Regex("\"CSRF_TOKEN\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.get(1)
                    ?: Regex("name=\"csrf-token\"\\s+content=\"([^\"]+)\"").find(html)?.groupValues?.get(1)
                    ?: return false
                val c = cookies(p.home)
                val r = Request.Builder().url("https://www.vinted.com/api/v2/items/$id/delete")
                    .post("{}".toRequestBody(Http.JSON))
                    .header("X-CSRF-Token", csrf)
                    .header("Cookie", c)
                    .header("User-Agent", Http.userAgent)
                    .header("Origin", "https://www.vinted.com")
                    .header("Referer", canonicalUrl(p, id))
                    .build()
                withContext(Dispatchers.IO) { Http.call(r).first in 200..299 }
            }
            else -> false
        }
    }

    /** JavaScript that fills in the sell form. Photos come from the app through window.DiaLister. */
    /** The words each site uses for a condition, best match first. */
    fun conditionLabels(p: Platform, c: String): List<String> {
        val k = c.trim().lowercase()
        return when (p) {
            Platform.DEPOP -> when (k) {
                "new" -> listOf("Brand new", "New with tags", "New")
                "like new" -> listOf("Like new", "Used - Excellent", "Excellent")
                "good" -> listOf("Used - Good", "Good")
                "fair" -> listOf("Used - Fair", "Fair")
                "poor" -> listOf("Used - Fair", "Fair", "Poor")
                else -> emptyList()
            }
            Platform.MERCARI -> when (k) {
                "new" -> listOf("New")
                "like new" -> listOf("Like new", "Like New")
                "good" -> listOf("Good")
                "fair" -> listOf("Fair")
                "poor" -> listOf("Poor")
                else -> emptyList()
            }
            Platform.VINTED -> when (k) {
                "new" -> listOf("New with tags", "New without tags")
                "like new" -> listOf("Very good")
                "good" -> listOf("Good")
                "fair", "poor" -> listOf("Satisfactory")
                else -> emptyList()
            }
            // Other sites: the app doesn't pick condition for you (avoids opening their menus).
            else -> emptyList()
        }
    }

    /** Depop package size: small for keychains, acrylics and other little goods; medium for figures and bigger items. */
    fun parcelSize(item: Item): String {
        val t = (item.category + " " + item.title + " " + item.tagName).lowercase()
        val small = Regex("keychain|key chain|acrylic|charm|strap|badge|button|pin\\b|sticker|card|photocard|can badge|stand|keyring|clip")
        val medium = Regex("figure|figurine|nendoroid|statue|plush|prize|pop up parade|luminasta|figma|scale")
        return when {
            Regex("keychain|key chain|keyring|acrylic").containsMatchIn(t) -> "Small"
            medium.containsMatchIn(t) -> "Medium"
            small.containsMatchIn(t) -> "Small"
            else -> "Medium"
        }
    }

    /** Vinted size for things that don't come in sizes (figures, plush, keychains). Blank = leave it to you. */
    fun vintedSize(item: Item): String {
        val t = (item.category + " " + item.title + " " + item.tagName).lowercase()
        val oneSize = Regex("figure|figurine|nendoroid|statue|plush|prize|pop up parade|luminasta|figma|scale|noodle stopper|keychain|key chain|keyring|acrylic|charm|badge|stand")
        return if (oneSize.containsMatchIn(t)) "One size" else ""
    }

    /** Vinted doesn't use hashtags, and keyword lists can look like spam to its filters: take them out. */
    fun noHashtags(s: String): String = s.lines()
        .map { it.replace(Regex("(^|\\s)#[\\p{L}\\p{N}_]+"), "").trimEnd() }
        .joinToString("\n").replace(Regex("\\n{3,}"), "\n\n").trim()

    /** Wait a day before posting the next copy on Vinted, so identical listings don't go up back to back. */
    object VintedPace {
        const val WAIT_MS = 24L * 3600_000
        private fun key(id: String) = "vinted_sold_" + id
        fun sold(ctx: android.content.Context, id: String) =
            Store.get(ctx).setLong(key(id), System.currentTimeMillis())
        /** Vinted restricted selling through Jan 5, 2027, so reminders start out paused until Jan 6 (midnight Eastern). */
        private const val FIRST_PAUSE = 1799211600000L
        /** No Vinted relist reminders before this time (set in Settings; 0 = not paused). */
        fun pausedUntil(ctx: android.content.Context): Long = Store.get(ctx).long(K.VINTED_PAUSED_UNTIL, FIRST_PAUSE)
        fun paused(ctx: android.content.Context): Boolean = System.currentTimeMillis() < pausedUntil(ctx)
        fun pause(ctx: android.content.Context, until: Long) = Store.get(ctx).setLong(K.VINTED_PAUSED_UNTIL, until)
        fun pausedText(ctx: android.content.Context): String =
            java.text.SimpleDateFormat("EEE, MMM d", java.util.Locale.US).format(java.util.Date(pausedUntil(ctx)))
        fun readyAt(ctx: android.content.Context, id: String): Long =
            maxOf(Store.get(ctx).long(key(id), 0L) + WAIT_MS, pausedUntil(ctx))
        fun waiting(ctx: android.content.Context, id: String): Boolean = System.currentTimeMillis() < readyAt(ctx, id)
        fun readyText(ctx: android.content.Context, id: String): String =
            java.text.SimpleDateFormat(if (paused(ctx)) "EEE, MMM d, h:mm a" else "EEE h:mm a", java.util.Locale.US).format(java.util.Date(readyAt(ctx, id)))
    }

    fun fillScript(p: Platform, item: Item, smartPricingOff: Boolean = false): String {
        // Depop has no title field: the title goes at the top of the description.
        val title = if (p == Platform.DEPOP) "" else if (p == Platform.VINTED) noHashtags(item.title) else item.title
        val desc = if (p == Platform.DEPOP && item.title.isNotBlank()) item.title + "\n\n" + item.description
            else if (p == Platform.VINTED) noHashtags(item.description) else item.description
        val t = JSONObject.quote(title)
        val d = JSONObject.quote(desc)
        val pr = JSONObject.quote(item.price)
        val n = item.photos.size
        val sku = JSONObject.quote(if (p == Platform.DEPOP) Barcodes.code(item) else "")
        val cond = org.json.JSONArray(conditionLabels(p, item.condition)).toString()
        val brand = JSONObject.quote(if (p == Platform.DEPOP) item.brand else "")
        // Depop: if the brand isn't in Depop's list, fall back to Sega or FuRyu for figures (FuRyu first if the title says FuRyu).
        val brands = org.json.JSONArray(if (p != Platform.DEPOP) emptyList<String>() else buildList<String> {
            if (item.brand.isNotBlank()) add(item.brand)
            if (vintedSize(item).isNotBlank()) {
                val fb = if (item.title.contains("furyu", true)) listOf("FuRyu", "Sega") else listOf("Sega", "FuRyu")
                fb.filter { f -> none { it.equals(f, true) } }.forEach { add(it) }
            }
        }).toString()
        val ship = JSONObject.quote(if (p == Platform.DEPOP) parcelSize(item) else "")
        return """
(function(){
  if (window.__dlRunning) return; window.__dlRunning = true;
  var data = {title: $t, desc: $d, price: $pr, n: $n, smartOff: ${smartPricingOff && p == Platform.MERCARI}, sku: $sku,
              cond: $cond, brand: $brand, brands: $brands, ship: $ship, depop: ${p == Platform.DEPOP}, vinted: ${p == Platform.VINTED},
              size: ${JSONObject.quote(if (p == Platform.VINTED) vintedSize(item) else "")},
              qty: ${if (p == Platform.DEPOP && item.quantity > 1) "\"${item.quantity}\"" else "\"\""}};
  // Photos are added once per page, even if this script runs again.
  var done = {title: !data.title, desc: !data.desc, price: !data.price, photos: data.n == 0 || !!window.__dlPhotosDone};
  function setVal(el, v){
    try {
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, v);
      el.dispatchEvent(new Event('input', {bubbles:true}));
      el.dispatchEvent(new Event('change', {bubbles:true}));
      el.dispatchEvent(new Event('blur', {bubbles:true}));
      return true;
    } catch(e) { return false; }
  }
  function attrs(el){
    var s = (el.name||'')+' '+(el.id||'')+' '+(el.placeholder||'')+' '+(el.getAttribute('aria-label')||'')+' '+(el.getAttribute('data-testid')||'');
    if (el.id) { var l = document.querySelector('label[for="'+el.id+'"]'); if (l) s += ' ' + l.textContent; }
    return s.toLowerCase();
  }
  function find(sel, re){
    var els = document.querySelectorAll(sel);
    for (var i = 0; i < els.length; i++) {
      var e = els[i];
      if (e.type === 'hidden' || e.type === 'file' || e.type === 'checkbox' || e.type === 'radio') continue;
      if (re.test(attrs(e))) return e;
    }
    return null;
  }
  function b64ToFile(b64, name){
    var bin = atob(b64); var arr = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
    return new File([arr], name, {type: 'image/jpeg'});
  }
  // Mercari: switch Smart Pricing off once (if you turn it back on yourself, it's left alone).
  function smartPricingOff(){
    if (!data.smartOff || window.__dlSmartDone) return true;
    var nodes = document.querySelectorAll('label, span, p, div, h2, h3');
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (n.children.length > 3) continue;
      if (!/smart\s*pricing/i.test(n.textContent || '')) continue;
      var box = n;
      for (var up = 0; up < 5 && box; up++) {
        var sw = box.querySelector('input[type=checkbox], [role=switch], button[aria-checked], button[aria-pressed]');
        if (sw) {
          var on = sw.checked === true || sw.getAttribute('aria-checked') === 'true' || sw.getAttribute('aria-pressed') === 'true';
          if (on) { sw.click(); DiaLister.log('Smart Pricing switched off'); }
          window.__dlSmartDone = true;
          return true;
        }
        box = box.parentElement;
      }
    }
    return false;
  }
  // Depop shows a popup about fees when you start a new listing. Close it so the fill can carry on.
  function dismissPopups(){
    if (!data.depop) return false;
    var boxes = document.querySelectorAll('[role=dialog],[role=alertdialog],[aria-modal=true],[class*=odal],[class*=ialog],[class*=verlay],[class*=heet]');
    for (var i = 0; i < boxes.length; i++) {
      var b = boxes[i];
      var r = b.getBoundingClientRect(); if (r.width < 50 || r.height < 50) continue;
      var txt = (b.innerText || '').toLowerCase();
      if (!/fee|payment|depop payments|selling cost|transaction/.test(txt)) continue;
      if (/sku|description|condition/.test(txt) && txt.length > 1500) continue; // that's the form, not a popup
      var btns = b.querySelectorAll('button,[role=button],a');
      var pick = null, close = null;
      for (var j = 0; j < btns.length; j++) {
        var bt = btns[j], l = ((bt.innerText || '') + ' ' + (bt.getAttribute('aria-label') || '')).trim().toLowerCase();
        if (/^(got it|ok|okay|continue|understood|i understand|dismiss|done|next|start listing|sounds good|confirm)\b/.test(l)) { pick = bt; break; }
        if (!close && /close|dismiss|^x$|×/.test(l)) close = bt;
      }
      var hit = pick || close;
      if (hit) { hit.click(); DiaLister.log('Closed Depop popup: ' + ((hit.innerText || hit.getAttribute('aria-label') || '').trim())); return true; }
    }
    return false;
  }
  function tick(){
    dismissPopups();
    var smartOk = smartPricingOff();
    // Depop: put the item's code in the SKU field (same code as the barcode label and website).
    if (data.sku && !window.__dlSkuDone) {
      var s = find('input', /\bsku\b|stock keeping/);
      if (!s) {
        var labels = document.querySelectorAll('label');
        for (var li = 0; li < labels.length && !s; li++) {
          if (!/\bsku\b/i.test(labels[li].textContent || '')) continue;
          var lab = labels[li];
          s = (lab.htmlFor && document.getElementById(lab.htmlFor)) || lab.querySelector('input') ||
              (lab.parentElement && lab.parentElement.querySelector('input:not([type=checkbox]):not([type=radio]):not([type=file])'));
        }
      }
      if (s && setVal(s, data.sku)) window.__dlSkuDone = true;
    }
    if (!done.title) { var t = find('input', /title|what are you selling|item name|name/); if (t && setVal(t, data.title)) done.title = true; }
    if (!done.desc) { var d = find('textarea', /desc|tell|about|detail/) || document.querySelector('textarea'); if (d && setVal(d, data.desc)) done.desc = true; }
    if (!done.price) {
      var p = find('input', /price|amount/);
      if (p && setVal(p, data.price)) { done.price = true; DiaLister.log('Price set'); }
      else if (!p && data.vinted && done.photos && done.title) priceRow();
    }
    if (!done.photos && !window.__dlPhotosDone) {
      var f = document.querySelector('input[type=file]');
      if (f) {
        window.__dlPhotosDone = true;
        try {
          var dt = new DataTransfer();
          var count = f.multiple ? data.n : 1;
          for (var i = 0; i < count; i++) dt.items.add(b64ToFile(DiaLister.photo(i), 'photo' + (i+1) + '.jpg'));
          f.files = dt.files;
          f.dispatchEvent(new Event('change', {bubbles:true}));
        } catch(e) { DiaLister.log('photo error ' + e); }
        done.photos = true;
      }
    }
    DiaLister.progress(done.title, done.desc, done.price, done.photos);
    if (done.title && done.desc && done.price && done.photos && smartOk) { window.__dlRunning = false; return; }
    window.__dlTries = (window.__dlTries || 0) + 1;
    if (window.__dlTries < 45) setTimeout(tick, 1000); else window.__dlRunning = false;
  }

  // Vinted: when Price is a row you tap (opens a box to type in) rather than a text field.
  async function priceRow(){
    if (window.__dlPriceBusy || userBusy() || (window.__dlPriceTries || 0) >= 3) return;
    window.__dlPriceBusy = true; window.__dlPriceTries = (window.__dlPriceTries || 0) + 1;
    try {
      var row = findText(['Price'], document, 'button,[role=button],a,li,label,div,span');
      if (!row) return;
      tapEl(row); await sleep(800);
      var inp = await waitFor(function(){
        var a = document.activeElement;
        return find('input', /price|amount/) ||
          (a && a.tagName === 'INPUT' && a.type !== 'file' && a.type !== 'checkbox' ? a : null) ||
          document.querySelector('[role=dialog] input[inputmode=decimal],[role=dialog] input[inputmode=numeric],[role=dialog] input[type=number],[role=dialog] input[type=text]');
      }, 3000);
      if (!inp) { closeMenus(); DiaLister.log('Price: tapped the Price row but no box opened'); return; }
      typeInto(inp, data.price); await sleep(400);
      var dlg = inp.closest('[role=dialog],[aria-modal=true]') || document;
      var okBtn = findText(['Done', 'Save', 'Confirm', 'Apply', 'Set price', 'OK', 'Continue'], dlg, 'button,[role=button]');
      if (okBtn) { tapEl(okBtn); await sleep(500); }
      else inp.dispatchEvent(new Event('change', {bubbles: true}));
      done.price = true; DiaLister.log('Price set');
    } catch (e) { DiaLister.log('Price error ' + e); }
    finally { window.__dlPriceBusy = false; }
  }

  // ---------- choices: condition, brand, package size, extra info (found by their labels) ----------
  function norm(s){ return (s || '').replace(/\s+/g, ' ').trim().toLowerCase(); }
  // Notice when you touch the page so the autofill doesn't open menus while you're using it.
  if (!window.__dlTouchWatch) {
    window.__dlTouchWatch = true;
    document.addEventListener('touchstart', function(){ window.__dlTouched = Date.now(); }, true);
  }
  function userBusy(){ return window.__dlTouched && Date.now() - window.__dlTouched < 6000; }
  function closeMenus(){
    var a = document.activeElement || document.body;
    ['keydown', 'keyup'].forEach(function(t){
      a.dispatchEvent(new KeyboardEvent(t, {key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true}));
    });
  }
  function visible(el){
    var r = el.getBoundingClientRect(); if (!(r.width > 0 && r.height > 0)) return false;
    var cs = getComputedStyle(el); return cs.visibility !== 'hidden' && cs.opacity !== '0';
  }
  function sleep(ms){ return new Promise(function(r){ setTimeout(r, ms); }); }
  async function waitFor(fn, ms){ var end = Date.now() + ms; while (Date.now() < end) { var v = fn(); if (v) return v; await sleep(250); } return null; }
  function clickEl(el){
    var t = el.closest('button,label,[role=radio],[role=option],[role=menuitem],li,a') || el;
    t.scrollIntoView({block: 'center'}); t.click();
  }
  // A full finger tap (pointer + mouse + click), for menus that only react to press/release, not a bare click.
  function tapEl(el){
    var t = el.closest('button,label,[role=radio],[role=option],[role=menuitem],li,a') || el;
    t.scrollIntoView({block: 'center'});
    var r = t.getBoundingClientRect();
    var o = {bubbles: true, cancelable: true, view: window, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, button: 0};
    var po = {pointerId: 1, pointerType: 'touch', isPrimary: true};
    for (var k in o) po[k] = o[k];
    try { t.dispatchEvent(new PointerEvent('pointerdown', po)); } catch (e) {}
    t.dispatchEvent(new MouseEvent('mousedown', o));
    try { t.dispatchEvent(new PointerEvent('pointerup', po)); } catch (e) {}
    t.dispatchEvent(new MouseEvent('mouseup', o));
    t.dispatchEvent(new MouseEvent('click', o));
  }
  // Types into a search-style dropdown without leaving it (setVal's blur would close and clear it).
  function typeInto(el, v){
    try {
      el.focus();
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(el, v);
      el.dispatchEvent(new Event('input', {bubbles: true}));
      return true;
    } catch (e) { return false; }
  }
  function key(el, k, code){
    ['keydown', 'keyup'].forEach(function(t){
      el.dispatchEvent(new KeyboardEvent(t, {key: k, code: k, keyCode: code, which: code, bubbles: true, cancelable: true}));
    });
  }
  function optionLike(el){ return !!(el && el.closest('[role=option],[role=menuitem],[role=listbox],[role=menu]')); }
  // Element whose own text matches one of the choices; exact matches win, then "starts with".
  function findText(cands, scope, sel, anyVis){
    sel = sel || 'button,[role=radio],[role=option],[role=menuitem],label,li,a,div,span,p';
    var els = (scope || document).querySelectorAll(sel), best = null, score = 1e9;
    for (var i = 0; i < els.length; i++) {
      var el = els[i]; if (!anyVis && !visible(el)) continue;
      // innerText is empty for things not laid out on screen, so fall back to textContent.
      var t = norm(el.innerText || el.textContent); if (!t || t.length > 70) continue;
      for (var k = 0; k < cands.length; k++) {
        var c = norm(cands[k]); var sc = -1;
        if (t === c) sc = t.length; else if (t.indexOf(c) === 0) sc = 100 + t.length;
        if (sc >= 0 && sc < score) { best = el; score = sc; }
      }
    }
    return best;
  }
  // The area of the form around a label like "Condition".
  function labelEl(re){
    var els = document.querySelectorAll('label,legend,h2,h3,h4,span,p,div');
    for (var i = 0; i < els.length; i++) {
      var t = norm(els[i].innerText || els[i].textContent);
      if (t && t.length < 40 && re.test(t) && visible(els[i])) return els[i];
    }
    return null;
  }
  function scopeOf(el, up){ var s = el; for (var i = 0; i < (up || 4) && s && s.parentElement; i++) s = s.parentElement; return s; }
  function control(re){
    var els = document.querySelectorAll('select,input,button,[role=combobox],[aria-haspopup]');
    for (var i = 0; i < els.length; i++) {
      var e = els[i]; if (!visible(e) || e.type === 'file' || e.type === 'hidden') continue;
      if (re.test(norm(attrs(e) + ' ' + (e.tagName === 'BUTTON' ? (e.innerText || '') : '')))) return e;
    }
    var lab = labelEl(re); if (!lab) return null;
    if (lab.htmlFor) { var f = document.getElementById(lab.htmlFor); if (f) return f; }
    // The first field after the label, looking a little wider each time.
    var sel = 'select,[role=combobox],[aria-haspopup],input:not([type=checkbox]):not([type=radio]):not([type=file]):not([type=hidden]),button';
    for (var up = 1; up <= 4; up++) {
      var fs = scopeOf(lab, up).querySelectorAll(sel);
      for (var k = 0; k < fs.length; k++) {
        if (visible(fs[k]) && (lab.compareDocumentPosition(fs[k]) & Node.DOCUMENT_POSITION_FOLLOWING)) return fs[k];
      }
    }
    return null;
  }
  // The box around one field: grows up from the field until the next step would take in another field.
  var FIELDS = 'input:not([type=hidden]):not([type=file]),select,textarea,[role=combobox],button[aria-haspopup]';
  function fieldBox(c){
    var box = c;
    for (var i = 0; i < 5 && box.parentElement; i++) {
      var up = box.parentElement, n = 0, fs = up.querySelectorAll(FIELDS);
      for (var j = 0; j < fs.length; j++) if (visible(fs[j])) n++;
      if (n > 1) break;
      box = up;
    }
    return box;
  }
  // What the field shows as picked: menus, labels, placeholders and search text left out.
  function shownValue(re){
    var c = control(re); if (!c) return '';
    var fb = fieldBox(c);
    // Searchable drop-downs (like Depop's) keep the picked value in its own element.
    var sv = fb.querySelector('[class*=singleValue],[class*=single-value],[class*=SingleValue]');
    if (sv && visible(sv)) return norm(sv.textContent);
    var ph = fb.querySelector('[class*=laceholder]');
    if (ph && visible(ph)) return '';
    var sc = fb.cloneNode(true);
    [].slice.call(sc.querySelectorAll('[role=listbox],[role=option],[role=menu],[role=menuitem],ul,select,option,label,button,[class*=-menu],[class*=Menu],[class*=laceholder]'))
      .forEach(function(n){ n.remove(); });
    var txt = norm(sc.textContent || '');
    // Leave out the field's own name ("Category") if it sits in the same box.
    var lt = labelEl(re), l = lt ? norm(lt.innerText || lt.textContent) : '';
    if (l && txt.indexOf(l) === 0) txt = txt.slice(l.length).trim();
    // A plain text box holds its value; a search box only holds what was typed, which isn't a choice.
    var search = c.getAttribute('role') === 'combobox' || c.hasAttribute('aria-autocomplete') || c.hasAttribute('aria-expanded');
    if (c.tagName === 'INPUT' && !search) txt += ' ' + (c.value || '');
    if (c.tagName === 'SELECT' && c.selectedIndex >= 0 && c.value) txt += ' ' + c.options[c.selectedIndex].text;
    return norm(txt);
  }
  function esc(s){ return s.split('').map(function(ch){ return '.*+?^$(){}|[]\\/'.indexOf(ch) >= 0 ? '\\' + ch : ch; }).join(''); }
  // Did the field keep the choice? Whole-word match on what the field shows.
  function chosen(re, cands){
    var txt = shownValue(re); if (!txt) return false;
    return cands.some(function(x){ var n = norm(x); return n && new RegExp('(^|[^a-z0-9])' + esc(n) + '(${'$'}|[^a-z0-9])').test(txt); });
  }
  // Was a button/radio-style choice switched on? null when the page doesn't say.
  function isOn(el){
    var t = el.closest('[role=radio],[aria-checked],[aria-pressed],[aria-selected],label') || el;
    var a = t.getAttribute('aria-checked') || t.getAttribute('aria-pressed') || t.getAttribute('aria-selected');
    if (a) return a === 'true';
    var i = t.querySelector && t.querySelector('input[type=radio],input[type=checkbox]');
    if (!i && t.htmlFor) i = document.getElementById(t.htmlFor);
    return i ? !!i.checked : null;
  }
  // Pick with the keyboard: type (if it's a search box) or arrow through the list, then Enter.
  async function byKeyboard(re, cands){
    var c = control(re); if (!c) return false;
    var inp = c.tagName === 'INPUT' ? c : (c.querySelector ? c.querySelector('input') : null);
    var target = inp || c;
    target.focus();
    var typed = false;
    if (inp && !inp.readOnly) { typeInto(inp, cands[0]); await sleep(700); typed = true; }
    else { key(target, 'ArrowDown', 40); await sleep(400); }
    for (var i = 0; i < 15; i++) {
      var id = target.getAttribute('aria-activedescendant');
      var act = (id && document.getElementById(id)) ||
        document.querySelector('[role=option][aria-selected=true],[role=option][data-highlighted],[role=option][data-focus],[role=option][class*=ocus],[role=option][class*=ighlight],[class*=option--is-focused],[class*=option][class*=is-focused]');
      if (!act && typed && i === 0) { key(target, 'ArrowDown', 40); await sleep(250); continue; }
      var t = act ? norm(act.innerText || act.textContent) : '';
      if (t && cands.some(function(x){ var n = norm(x); return t === n || t.indexOf(n) === 0; })) {
        key(target, 'Enter', 13); await sleep(500);
        return chosen(re, cands);
      }
      key(target, 'ArrowDown', 40); await sleep(150);
    }
    closeMenus();
    return false;
  }
  // Tap an option, then make sure it stuck; if not, try once more with the keyboard.
  async function pick(re, cands, name, opt){
    tapEl(opt); await sleep(500);
    if (chosen(re, cands)) { DiaLister.log(name + ' set'); return true; }
    if (await byKeyboard(re, cands)) { DiaLister.log(name + ' set'); return true; }
    DiaLister.log(name + ': picked it, but the menu didn\'t keep it'); return false;
  }
  async function choose(re, cands, name){
    if (!cands || !cands.length) return true;
    var lab = await waitFor(function(){ return labelEl(re) || control(re); }, 6000);
    if (!lab) { DiaLister.log(name + ': field not found'); return false; }
    // Depop menus: already showing the right choice? (Other sites list every choice on the form, so skip this there.)
    if (data.depop && chosen(re, cands)) { DiaLister.log(name + ' set'); return true; }
    var c = control(re);
    if (c && c.tagName === 'SELECT') {
      for (var i = 0; i < c.options.length; i++) {
        var ot = norm(c.options[i].text);
        if (cands.some(function(x){ var n = norm(x); return ot === n || ot.indexOf(n) === 0; })) {
          c.value = c.options[i].value; c.dispatchEvent(new Event('change', {bubbles: true})); DiaLister.log(name + ' set'); return true;
        }
      }
    }
    // Option buttons shown right on the form (like Mercari's condition)
    var direct = findText(cands, scopeOf(lab, 4), 'button,[role=radio],label,[role=option],li,div,span');
    if (direct && direct !== lab && !(c && c.contains(direct))) {
      if (optionLike(direct)) return await pick(re, cands, name, direct); // a menu that was already open
      if (!data.depop || /^(BUTTON|LABEL)${'$'}/.test(direct.tagName) || direct.closest('[role=radio],button,label')) {
        clickEl(direct); await sleep(300);
        var on = isOn(direct);
        if (on === false) { tapEl(direct); await sleep(300); on = isOn(direct); }
        if (on !== false) { DiaLister.log(name + ' set'); return true; }
      }
    }
    // A drop-down: open it, pick the option, check it stuck. Never while you're tapping the page yourself.
    if (c && !userBusy()) {
      var menuOpt = function(){ return findText(cands, document, '[role=option],[role=menuitem],li,button,label,div,span'); };
      tapEl(c); await sleep(400);
      var opt = await waitFor(menuOpt, 2000);
      if (!opt) { c.click(); await sleep(400); opt = await waitFor(menuOpt, 2000); } // menus that toggle on click only
      if (opt) return await pick(re, cands, name, opt);
      if (await byKeyboard(re, cands)) { DiaLister.log(name + ' set'); return true; }
      closeMenus(); // couldn't find the option: don't leave the menu open over the page
    }
    DiaLister.log(name + ': option not found'); return false;
  }
  // An option in the open menu (not the search box's own echo of what was typed): exact match first.
  function menuOption(cands, inp){
    var sel = '[role=option],[id*=-option-],[class*=option],[role=listbox] li,[role=listbox] div';
    var o = findText(cands, document, sel);
    if (o && inp && inp.parentElement && (inp.parentElement.contains(o) || o.contains(inp))) o = null;
    return o;
  }
  async function brand(){
    if (!data.brand) return true;
    var re = /brand/;
    var c = await waitFor(function(){ return control(re); }, 6000);
    if (!c) { DiaLister.log('Brand: field not found'); return false; }
    if (chosen(re, [data.brand])) { DiaLister.log('Brand set'); return true; }
    if (userBusy()) return false;
    var inp = c.tagName === 'INPUT' ? c : (c.querySelector ? c.querySelector('input') : null);
    if (!inp) { tapEl(c); await sleep(400); var a = document.activeElement; inp = a && a.tagName === 'INPUT' ? a : null; }
    if (!inp) { DiaLister.log('Brand: no search box'); return false; }
    typeInto(inp, data.brand); await sleep(900);
    var opt = await waitFor(function(){ return menuOption([data.brand], inp); }, 3000);
    if (opt) return await pick(re, [data.brand], 'Brand', opt);
    if (await byKeyboard(re, [data.brand])) { DiaLister.log('Brand set'); return true; }
    closeMenus();
    DiaLister.log('Brand: "' + data.brand + '" isn\'t in the list — pick it yourself');
    return false;
  }
  // Depop: take its suggested category (shown once it has looked at the photos) if none is picked yet.
  async function category(){
    var re = /^category${'$'}/;
    if (!control(re) && !labelEl(re)) return false;
    if (shownValue(re)) { DiaLister.log('Category set'); return true; }
    var lab = labelEl(/^suggested${'$'}/); if (!lab || userBusy()) return false;
    var btn = null;
    for (var up = 1; up <= 3 && !btn; up++) btn = scopeOf(lab, up).querySelector('button,[role=button]');
    if (!btn) return false;
    var name = (btn.innerText || '').replace(/^\s*\+\s*/, '').trim();
    tapEl(btn); await sleep(800);
    DiaLister.log('Category set from Depop\'s suggestion: ' + name);
    return true;
  }
  // Vinted: Size and Condition are buttons (#size, #condition) that open a picker. Open one, tap the
  // choice, check the button now shows it, and always close the picker. One failure stops all Vinted pickers.
  function vintedShown(id){ var b = document.getElementById(id); return b ? norm(b.innerText || b.textContent) : ''; }
  function vintedOverlay(){
    var ds = document.querySelectorAll('.ReactModal__Overlay,[role=dialog],[aria-modal=true]');
    for (var i = 0; i < ds.length; i++) if (visible(ds[i])) return ds[i];
    return null;
  }
  async function vintedClose(){
    for (var i = 0; i < 3; i++) {
      var d = vintedOverlay(); if (!d) return;
      closeMenus(); document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true}));
      await sleep(400); if (!vintedOverlay()) return;
      var x = d.querySelector('[data-testid${'$'}=close-button],[data-testid*=close],[aria-label*=lose],[aria-label*=ack],[data-testid*=back]');
      if (x) { x.click(); await sleep(400); }
    }
    if (vintedOverlay()) DiaLister.log('Vinted picker stayed open — tap outside it or press back');
  }
  async function vintedPick(id, cands, name){
    var b = document.getElementById(id); if (!b) return false;
    var has = function(){ var t = vintedShown(id); return cands.some(function(c){ return norm(c) === t; }); };
    if (has()) { DiaLister.log(name + ' set'); return true; }
    if (window.__dlVintedStop || userBusy() || vintedOverlay()) return false;
    b.scrollIntoView({block: 'center'}); b.click(); await sleep(900);
    // Vinted's picker is a pop-up; look for the choice inside it. It may not show on screen in the app, but it's there.
    var opt = await waitFor(function(){
      var m = vintedOverlay();
      var o = m ? findText(cands, m, '[role=option],[role=radio],[role=button],li,label,button,div,span', true)
                : findText(cands, document, '[role=option],[role=radio],[role=button],li,label,button,div,span');
      return o && o !== b && !b.contains(o) ? o : null;
    }, 3000);
    var save = function(){
      var m = vintedOverlay(); if (!m) return;
      var s = m.querySelector('[data-testid=input-dropdown-save-button]') || findText(['Save', 'Done', 'Apply', 'Confirm'], m, 'button');
      if (s) s.click();
    };
    if (opt) {
      clickEl(opt); await sleep(500); save(); await sleep(700);
      if (!has()) {
        if (!vintedOverlay()) { b.click(); await sleep(900); }
        var m2 = vintedOverlay();
        var o2 = (m2 && findText(cands, m2, '[role=option],[role=radio],[role=button],li,label,button,div,span', true)) || opt;
        tapEl(o2); await sleep(500); save(); await sleep(700);
      }
    }
    var ok = has();
    await vintedClose();
    if (ok) { DiaLister.log(name + ' set'); return true; }
    window.__dlVintedStop = true;
    DiaLister.log(name + ': ' + (opt ? 'didn\'t take' : 'no "' + cands[0] + '" option' + (vintedOverlay() ? '' : ' (picker didn\'t open)')) + ' — pick it yourself');
    return false;
  }

  // Depop's drop-downs: input #<id>-input, menu #<id>-menu, toggle #<id>-toggle-button, and a
  // "clear the selected value" button once something is picked. The input shows the picked value.
  function dsInput(id){ return document.getElementById(id + '-input'); }
  function dsBox(id){
    var b = dsInput(id); if (!b) return null;
    for (var k = 0; k < 4 && b.parentElement; k++) {
      var up = b.parentElement;
      if (up.querySelectorAll('[role=combobox]').length > 1) break;
      b = up;
    }
    return b;
  }
  function dsValue(id){
    var i = dsInput(id); if (!i) return '';
    var box = dsBox(id);
    if (box && box.querySelector('[aria-label^="clear the selected"],[data-testid${'$'}="__clear"]')) return norm(i.value);
    if (i.getAttribute('aria-expanded') === 'true' || document.activeElement === i) return ''; // still typing
    return norm(i.value);
  }
  function dsHas(id, cands){
    var v = dsValue(id);
    return !!v && cands.some(function(c){ var n = norm(c); return v === n || v.indexOf(n) === 0; });
  }
  function dsShut(id){
    var i = dsInput(id); if (!i) return;
    closeMenus(); key(i, 'Escape', 27);
    if (i.getAttribute('aria-expanded') === 'true') { var t = document.getElementById(id + '-toggle-button'); if (t) t.click(); }
  }
  // Open the menu (or type to search it), tap the matching option, check the field kept it.
  async function dsPick(id, cands, typeIt){
    var i = dsInput(id); if (!i) return false;
    if (dsHas(id, cands)) return true;
    if (userBusy()) return false;
    i.scrollIntoView({block: 'center'});
    if (typeIt) { i.focus(); typeInto(i, cands[0]); }
    else { var t = document.getElementById(id + '-toggle-button'); (t || i).click(); }
    await sleep(800);
    var opt = await waitFor(function(){
      var m = document.getElementById(id + '-menu'); if (!m) return null;
      var o = findText(cands, m, '[role=option],li,div,span');
      return o ? (o.closest('[role=option],li') || o) : null;
    }, 2500);
    if (opt) {
      opt.click(); await sleep(600);
      if (!dsHas(id, cands)) { tapEl(opt); await sleep(600); }
    }
    var ok = dsHas(id, cands);
    if (!ok) { if (typeIt) typeInto(i, ''); dsShut(id); await sleep(300); }
    return ok;
  }
  async function dsBrand(){
    var list = data.brands && data.brands.length ? data.brands : [data.brand];
    if (list.some(function(b){ return dsHas('brand', [b]); })) { DiaLister.log('Brand set'); return true; }
    for (var k = 0; k < list.length; k++) {
      if (await dsPick('brand', [list[k]], true)) {
        DiaLister.log('Brand set' + (k > 0 ? ' to ' + list[k] + ' (' + list[0] + ' isn\'t on Depop)' : ''));
        return true;
      }
    }
    dsShut('brand');
    DiaLister.log('Brand: none of ' + list.join(', ') + ' is in Depop\'s list — pick it yourself');
    return false;
  }
  // Category: take Depop's first suggestion (the "+ Everything else / …" buttons under the field).
  async function dsCategory(){
    if (!dsInput('group')) return false;
    if (dsValue('group')) { DiaLister.log('Category set'); return true; }
    if (userBusy()) return false;
    var start = document.getElementById('group-toggle-button') || dsInput('group');
    var stop = document.getElementById('brand-label') || dsInput('brand');
    var bs = document.querySelectorAll('button'), sug = [];
    for (var k = 0; k < bs.length; k++) {
      var b = bs[k], t = (b.innerText || b.textContent || '').trim();
      if (!t || t.indexOf('/') < 0 || !visible(b)) continue;
      if (!(start.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
      if (stop && !(b.compareDocumentPosition(stop) & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
      sug.push(b);
    }
    if (!sug.length) return false; // suggestions not shown yet; try again next pass
    var pickB = sug[0], name = (pickB.innerText || '').replace(/^\s*\+\s*/, '').trim();
    pickB.scrollIntoView({block: 'center'}); pickB.click(); await sleep(900);
    if (!dsValue('group')) { tapEl(pickB); await sleep(900); }
    if (dsValue('group')) { DiaLister.log('Category set: ' + name); return true; }
    DiaLister.log('Category: tapped "' + name + '" but it didn\'t take — tap it yourself');
    return false;
  }

  // Runs on its own (not tied to the main fill), in a few passes because these fields can appear late.
  async function extras(){
    var ok = window.__dlOk = window.__dlOk || {};
    for (var pass = 0; pass < (data.vinted || data.depop ? 12 : 6); pass++) {
      try {
        await sleep(pass === 0 ? 1500 : 4000);
        if (dismissPopups()) await sleep(800);
        if (!data.cond.length && !data.depop && !(data.vinted && data.size)) break; // nothing extra to fill on this site
        if (userBusy()) continue;
        if (data.vinted) {
          // Sizes depend on the category, so wait until Vinted has picked one.
          var catTxt = vintedShown('category');
          if (!catTxt || catTxt.indexOf('select') === 0) continue;
          if (!ok.size && data.size) ok.size = await vintedPick('size', [data.size], 'Size');
          if (!ok.cond && data.cond.length) ok.cond = await vintedPick('condition', data.cond, 'Condition');
          if (((ok.size || !data.size) && (ok.cond || !data.cond.length)) || window.__dlVintedStop) break;
          continue;
        }
        if (data.depop && !ok.more) {
          var more = findText(['More info', 'Item info', 'Additional info', 'Add more info', 'Add more details', 'More details', 'Show more'], document, 'button,[role=button],a,summary');
          if (more) { clickEl(more); ok.more = true; await sleep(700); }
        }
        // Depop's current form (named drop-downs): handled field by field, each one checked.
        // A field that fails twice is left for you (so it doesn't keep typing while you fix it).
        var ds = data.depop && !!dsInput('condition');
        if (ds) {
          var tr = window.__dlTry = window.__dlTry || {};
          var gaveUp = function(k){ tr[k] = (tr[k] || 0) + 1; return tr[k] >= 2; };
          // Picking a category makes Depop clear Condition and Brand, so the category goes first
          // and anything that got cleared afterwards is filled again.
          if (!ok.cat) {
            ok.cat = await dsCategory();
            if (ok.cat) { await sleep(1200); ok.cond = false; ok.brand = false; tr.cond = 0; }
            else if (pass >= 8) ok.cat = 'skip';
          }
          if (ok.cond === true && !dsHas('condition', data.cond)) { ok.cond = false; DiaLister.log('Condition was cleared by Depop — filling it again'); }
          if (ok.brand === true && !dsValue('brand')) { ok.brand = false; DiaLister.log('Brand was cleared by Depop — filling it again'); }
          var waitCat = !ok.cat && pass < 8; // give Depop's suggestion time to show up first
          if (!waitCat && !ok.cond && data.cond.length) {
            ok.cond = await dsPick('condition', data.cond, false);
            if (ok.cond) DiaLister.log('Condition set');
            else if (gaveUp('cond')) { ok.cond = 'skip'; DiaLister.log('Condition: couldn\'t pick ' + data.cond[0] + ' — pick it yourself'); }
          }
          if (!waitCat && !ok.brand && (data.brand || (data.brands && data.brands.length))) { ok.brand = await dsBrand(); if (!ok.brand) ok.brand = 'skip'; }
          if (!ok.ship && data.ship && dsInput('shippingMethods')) {
            ok.ship = await dsPick('shippingMethods', [data.ship], false);
            if (ok.ship) DiaLister.log('Package size set');
            else if (gaveUp('ship')) { ok.ship = 'skip'; DiaLister.log('Package size: couldn\'t pick ' + data.ship + ' — pick it yourself'); }
          }
          if (!ok.sku && data.sku && !(control(/\bsku\b/) || find('input', /\bsku\b/))) ok.sku = 'none'; // this form has no SKU box
        } else {
          if (data.depop && !ok.cat) { ok.cat = await category(); if (ok.cat) await sleep(800); }
          if (!ok.cond && data.cond.length) ok.cond = await choose(/^condition|item condition|condition${'$'}/, data.cond, 'Condition');
          if (data.depop && !ok.brand && data.brand) ok.brand = await brand();
          if (data.depop && !ok.ship && data.ship) ok.ship = await choose(/parcel size|package size|parcel|shipping size|package/, [data.ship], 'Package size');
        }
        if (data.depop) {
          if (!ok.sku && data.sku) {
            var s2 = control(/\bsku\b/) || find('input', /\bsku\b/);
            if (s2 && s2.tagName === 'INPUT' && setVal(s2, data.sku)) { ok.sku = true; window.__dlSkuDone = true; DiaLister.log('SKU set'); }
            else if (pass === 3) DiaLister.log('SKU: field not found');
          }
          if (!ok.qty && data.qty) {
            var q = control(/quantity|how many|\bqty\b/) || find('input', /quantity|\bqty\b/);
            if (q && q.tagName === 'INPUT' && setVal(q, data.qty)) { ok.qty = true; DiaLister.log('Quantity set to ' + data.qty); }
            else if (pass === 3) DiaLister.log('Quantity: field not found (set it to ' + data.qty + ' on Depop)');
          }
        }
        if ((ok.cond || !data.cond.length) && (!data.depop || ((ok.brand || !data.brand) && (ok.ship || !data.ship) && (ok.sku || !data.sku) && ok.cat))) {
          if (!data.depop || ok.confirmed) break;
          ok.confirmed = true; // one more look in a few seconds, in case Depop cleared something
        } else ok.confirmed = false;
      } catch (e) { DiaLister.log('extras error ' + e); }
    }
  }

  tick();
  if (!window.__dlExtras) { window.__dlExtras = true; extras(); }
})();
""".trimIndent()
    }
}
