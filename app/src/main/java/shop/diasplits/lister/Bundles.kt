package shop.diasplits.lister

import android.content.Context
import org.json.JSONObject

/**
 * Mercari bundles: the buyer gets one new "Bundle for …" listing made from your other listings.
 * This opens the bundle's order in your Mercari account, reads which items are in it, marks those
 * items sold in the app (so stock and your other sites update), and keeps one To ship entry for the package.
 */
object Bundles {
    private const val LINKS_JS = """
        async function(){
          var wait = function(ms){ return new Promise(function(r){ setTimeout(r, ms); }); };
          if (/login/.test(location.pathname)) return JSON.stringify({err: 'not logged in'});
          for (var i = 0; i < 10; i++) { if (document.querySelectorAll('a[href]').length > 20) break; await wait(700); }
          await wait(800);
          var links = [].slice.call(document.querySelectorAll('a[href]')).map(function(a){ return {h: a.href, t: (a.innerText || '').trim().slice(0, 140)}; });
          return JSON.stringify({url: location.href, links: links});
        }
    """

    private const val ORDER_JS = """
        async function(){
          var wait = function(ms){ return new Promise(function(r){ setTimeout(r, ms); }); };
          for (var i = 0; i < 12; i++) { if (/items? in bundle/i.test(document.body.innerText || '')) break; await wait(700); }
          // Open the "N items in bundle" section so the item names show.
          var els = [].slice.call(document.querySelectorAll('button, [role=button], div, span, h2, h3, p'));
          for (var j = 0; j < els.length; j++) {
            var e = els[j];
            if (/^\s*\d+\s+items? in bundle\s*$/i.test(e.innerText || '')) { try { e.click(); (e.parentElement || e).click(); } catch (x) {} break; }
          }
          await wait(1500);
          // The bundled items' own Mercari ids (m + digits), from the pictures and links in the bundle section only.
          var ids = [];
          var head = null, all = [].slice.call(document.querySelectorAll('button, [role=button], div, span, h2, h3, p'));
          for (var k = 0; k < all.length; k++) { if (/^\s*\d+\s+items? in bundle\s*$/i.test(all[k].innerText || '')) { head = all[k]; break; } }
          if (head) {
            var n = parseInt((head.innerText.match(/\d+/) || ['0'])[0], 10);
            var box = head;
            for (var up = 0; up < 6 && box.parentElement; up++) {
              box = box.parentElement;
              if (box.querySelectorAll('img').length >= n) break;
            }
            var bits = [].slice.call(box.querySelectorAll('img, a, [style*=background]')).map(function(e){
              return (e.getAttribute('src') || '') + ' ' + (e.getAttribute('srcset') || '') + ' ' + (e.getAttribute('href') || '') + ' ' + (e.getAttribute('style') || '');
            }).join(' ');
            (bits.match(/m\d{9,13}/g) || []).forEach(function(x){ if (ids.indexOf(x) < 0) ids.push(x); });
          }
          return JSON.stringify({url: location.href, text: (document.body.innerText || '').slice(0, 20000), ids: ids});
        }
    """

    class Read(val names: List<String>, val ids: List<String>)

    /** The names (and Mercari ids) of the items in a Mercari bundle order, or null if the order couldn't be read. */
    suspend fun mercariItems(ctx: Context, bundleId: String, title: String): Read? {
        var orderUrl: String? = null
        for (page in listOf("https://www.mercari.com/mypage/listings/in_progress/", "https://www.mercari.com/mypage/listings/in_progress/?page=2")) {
            val raw = PageReader.evalAsync(ctx, page, LINKS_JS, timeoutMs = 30_000) ?: continue
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            if (o.has("err")) return null
            val a = o.optJSONArray("links") ?: continue
            for (i in 0 until a.length()) {
                val l = a.optJSONObject(i) ?: continue
                val h = l.optString("h"); val t = l.optString("t")
                if ((bundleId.isNotBlank() && h.contains(bundleId)) || t.contains(title.take(30), ignoreCase = true)) {
                    // Prefer the order page ("View order") over the listing page.
                    if (orderUrl == null || Regex("transaction|order", RegexOption.IGNORE_CASE).containsMatchIn(h)) orderUrl = h
                }
            }
            if (orderUrl != null) break
        }
        val candidates = listOfNotNull(
            orderUrl,
            if (bundleId.isNotBlank()) "https://www.mercari.com/transaction/order_status/$bundleId/" else null,
            if (bundleId.isNotBlank()) "https://www.mercari.com/us/item/$bundleId/" else null,
        ).distinct()
        for (u in candidates) {
            val raw = PageReader.evalAsync(ctx, u, ORDER_JS, timeoutMs = 35_000) ?: continue
            val jo = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            val text = jo.optString("text")
            val ids = jo.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                .filter { it.isNotBlank() && it != bundleId }
            val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() }
            val start = lines.indexOfFirst { Regex("^\\d+\\s+items? in bundle$", RegexOption.IGNORE_CASE).matches(it) }
            if (start < 0) continue
            // Stop at the next section; on the listing page that includes "Meet the seller" / "More from this seller".
            val end = lines.drop(start + 1).indexOfFirst {
                Regex("^(Shipping information|Ship from|Ship to|Order details|Payment|Meet the seller|More from|About this|Description|Item details|Get the app|Sell or buy)", RegexOption.IGNORE_CASE).containsMatchIn(it)
            }
                .let { if (it < 0) lines.size else start + 1 + it }
            val names = lines.subList(start + 1, end)
                .filter { !Regex("^\\$[0-9.,]+$").matches(it) && it.length > 12 && !it.equals(title, true) && !it.startsWith("@") }
            if (names.isNotEmpty() || ids.isNotEmpty()) return Read(names.distinct(), ids)
        }
        return null
    }

    // Words lots of different items share: they can't tell two figures apart ("Noodle Stopper" matched the wrong one).
    private val GENERIC = setOf(
        "the", "and", "ver", "version", "for", "with", "new", "box", "boxed", "sealed", "official", "anime", "japan", "japanese", "authentic",
        "figure", "figures", "prize", "noodle", "stopper", "acrylic", "stand", "keychain", "plush", "statue", "pvc",
        "furyu", "sega", "taito", "banpresto", "bandai", "spirits", "good", "smile", "kadokawa",
        "luminasta", "desktop", "decorate", "pop", "parade", "trio", "try", "chokonose", "sitting", "premium", "series", "collection",
    )
    private fun words(x: String) = x.lowercase().split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 3 && it !in GENERIC }.toSet()

    private fun score(a: String, b: String): Double {
        val wa = words(a); val wb = words(b)
        if (wa.isEmpty() || wb.isEmpty()) return 0.0
        val same = wa.count { it in wb }
        if (same == 0) return 0.0
        return same.toDouble() / minOf(wa.size, wb.size)
    }

    private fun mercariIdOf(item: Item): String {
        val l = item.listing(Platform.MERCARI)
        return l.listingId.ifBlank { Regex("m\\d{9,13}").find(l.url)?.value.orEmpty() }
    }

    /**
     * Marks each bundled item sold on Mercari and replaces their separate To ship entries with one
     * for the whole package. Returns a short message, or null if the items couldn't be matched.
     */
    suspend fun applyMercari(ctx: Context, read: Read, ext: ShipTask): String? {
        val s = Store.get(ctx)
        val names = read.names
        val matched = mutableListOf<Item>()
        // Sure matches first: the bundle shows each item's own Mercari listing.
        for (id in read.ids) {
            val it = s.items.value.firstOrNull { item -> mercariIdOf(item) == id } ?: continue
            if (matched.none { m -> m.id == it.id }) matched += it
        }
        if (read.ids.isNotEmpty() && matched.size >= read.ids.size) return finish(ctx, matched, ext, read.ids.size, emptyList())
        for (n in names) {
            if (matched.any { score(n, it.title) >= 0.6 }) continue
            val best = s.items.value.filter { !it.sold && it.id !in matched.map { m -> m.id } }
                .map { it to maxOf(score(n, it.title), score(n, it.tagName)) }
                .filter { it.second >= 0.6 }
                .sortedByDescending { (it0, sc) -> sc + if (it0.listing(Platform.MERCARI).state == ListingState.LISTED) 0.5 else 0.0 }
                .firstOrNull()?.first
            if (best != null) matched += best
        }
        if (matched.isEmpty()) return null
        val total = maxOf(names.size, read.ids.size)
        return finish(ctx, matched, ext, total, names.filter { n -> matched.none { score(n, it.title) >= 0.6 } })
    }

    private suspend fun finish(ctx: Context, matched: List<Item>, ext: ShipTask, total: Int, missing: List<String>): String {
        val s = Store.get(ctx)
        val before = Shipping.load(s).map { it.soldAt to it.itemId }.toSet()
        for (it in matched) runCatching { SyncEngine.markSold(ctx, it.id, Platform.MERCARI, "") }
        // One package: drop the per-item entries just made and the "not in app" one, add a bundle entry.
        val fresh = Shipping.load(s).filter { (it.soldAt to it.itemId) !in before && it.itemId in matched.map { m -> m.id } }
        fresh.forEach { Shipping.remove(s, it.soldAt, it.itemId) }
        Shipping.remove(s, ext.soldAt, ext.itemId)
        val name = "Bundle (${matched.size}): " + matched.joinToString(" + ") { it.tagName.ifBlank { it.title.take(30) } }
        Shipping.addExternal(s, matched.first().id, name.take(120), "Mercari", ext.buyer, ext.place, ext.labelUrl,
            alsoItems = matched.drop(1).map { it.id }, box = Shipping.suggestBox(s, matched.first(), matched.size))
        val msg = "Mercari bundle: marked ${matched.size} of $total item(s) sold — " + matched.joinToString(", ") { it.title.take(30) } +
            (if (missing.isNotEmpty()) ". Not found in the app: " + missing.joinToString(", ") { it.take(30) } else "") +
            (if (matched.size < total) ". Wrong or missing? ⋯ → Fix items in this bundle." else "")
        ActivityLog.add("sale", msg)
        return msg
    }

    /**
     * "⋯ → Fix items in this bundle": you pick the items that are really in the package.
     * Items added are marked sold; items taken out get their sale undone (back in stock and relisted where it can).
     */
    suspend fun reassign(ctx: Context, t: ShipTask, ids: List<String>): String {
        val s = Store.get(ctx)
        if (ids.isEmpty()) return "Pick at least one item."
        val old = (listOf(t.itemId) + t.alsoItems).filter { !it.startsWith("ext-") }
        val add = ids.filter { it !in old }
        val drop = old.filter { it !in ids }
        val platform = Platform.values().firstOrNull { it.label == t.platform } ?: Platform.MERCARI
        // Swap in the new package first, so undoing a dropped item can't take the package with it.
        Shipping.remove(s, t.soldAt, t.itemId)
        val before = Shipping.load(s).map { it.soldAt to it.itemId }.toSet()
        for (id in add) runCatching { SyncEngine.markSold(ctx, id, platform, "") }
        Shipping.load(s).filter { (it.soldAt to it.itemId) !in before && it.itemId in add }.forEach { Shipping.remove(s, it.soldAt, it.itemId) }
        for (id in drop) runCatching { SyncEngine.undoSale(ctx, id) }
        val items = ids.mapNotNull { s.get(it) }
        val name = if (items.size == 1) items[0].title.take(80)
            else "Bundle (${items.size}): " + items.joinToString(" + ") { it.tagName.ifBlank { it.title.take(30) } }
        Shipping.addExternal(s, items.first().id, name.take(120), t.platform, t.buyer, t.place, t.labelUrl,
            alsoItems = items.drop(1).map { it.id }, box = Shipping.suggestBox(s, items.first(), items.size))
        val msg = (if (items.size == 1) "Picked the item that sold: " else "Fixed bundle: ") + items.joinToString(" + ") { it.title.take(30) } +
            (if (add.isNotEmpty()) ". Marked sold: ${add.size}" else "") + (if (drop.isNotEmpty()) ". Put back in stock: ${drop.size}" else "") + "."
        ActivityLog.add("sale", msg)
        return msg
    }

    /** Looks at To ship entries for Mercari bundles that aren't split into items yet. */
    suspend fun resolvePending(ctx: Context): Int {
        val s = Store.get(ctx)
        val pending = Shipping.open(s).filter { it.itemId.startsWith("ext-") && it.platform == "Mercari" && it.name.startsWith("Bundle for", true) }
        var n = 0
        for (t in pending) {
            val key = "bundle_tried_" + t.itemId
            if (System.currentTimeMillis() - s.long(key, 0) < 3 * 3600_000L) continue
            s.setLong(key, System.currentTimeMillis())
            val id = s.str("bundle_id_" + t.itemId)
            val names = runCatching { mercariItems(ctx, id, t.name) }.getOrNull()
            if (names == null || (names.names.isEmpty() && names.ids.isEmpty())) { ActivityLog.add("check", "Couldn't read the items in ${t.name.take(40)} yet (Mercari logged in?)"); continue }
            if (applyMercari(ctx, names, t) != null) n++
        }
        return n
    }
}
