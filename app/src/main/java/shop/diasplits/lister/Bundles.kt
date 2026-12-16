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
          return JSON.stringify({url: location.href, text: (document.body.innerText || '').slice(0, 20000)});
        }
    """

    /** The names of the items in a Mercari bundle order, or null if the order couldn't be read. */
    suspend fun mercariItems(ctx: Context, bundleId: String, title: String): List<String>? {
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
            val text = runCatching { JSONObject(raw).optString("text") }.getOrNull() ?: continue
            val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() }
            val start = lines.indexOfFirst { Regex("^\\d+\\s+items? in bundle$", RegexOption.IGNORE_CASE).matches(it) }
            if (start < 0) continue
            val end = lines.drop(start + 1).indexOfFirst { Regex("^(Shipping information|Ship from|Ship to|Order details|Payment)", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                .let { if (it < 0) lines.size else start + 1 + it }
            val names = lines.subList(start + 1, end)
                .filter { !Regex("^\\$[0-9.,]+$").matches(it) && it.length > 4 && !it.equals(title, true) }
            if (names.isNotEmpty()) return names.distinct()
        }
        return null
    }

    private fun words(x: String) = x.lowercase().split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 3 && it !in setOf("the", "and", "ver", "figure", "furyu", "for", "with") }.toSet()

    private fun score(a: String, b: String): Double {
        val wa = words(a); val wb = words(b)
        if (wa.isEmpty() || wb.isEmpty()) return 0.0
        return wa.count { it in wb }.toDouble() / minOf(wa.size, wb.size)
    }

    /**
     * Marks each bundled item sold on Mercari and replaces their separate To ship entries with one
     * for the whole package. Returns a short message, or null if the items couldn't be matched.
     */
    suspend fun applyMercari(ctx: Context, names: List<String>, ext: ShipTask): String? {
        val s = Store.get(ctx)
        val matched = mutableListOf<Item>()
        for (n in names) {
            val best = s.items.value.filter { !it.sold && it.id !in matched.map { m -> m.id } }
                .map { it to maxOf(score(n, it.title), score(n, it.tagName)) }
                .filter { it.second >= 0.6 }
                .sortedByDescending { (it0, sc) -> sc + if (it0.listing(Platform.MERCARI).state == ListingState.LISTED) 0.5 else 0.0 }
                .firstOrNull()?.first
            if (best != null) matched += best
        }
        if (matched.isEmpty()) return null
        val before = Shipping.load(s).map { it.soldAt to it.itemId }.toSet()
        for (it in matched) runCatching { SyncEngine.markSold(ctx, it.id, Platform.MERCARI, "") }
        // One package: drop the per-item entries just made and the "not in app" one, add a bundle entry.
        val fresh = Shipping.load(s).filter { (it.soldAt to it.itemId) !in before && it.itemId in matched.map { m -> m.id } }
        fresh.forEach { Shipping.remove(s, it.soldAt, it.itemId) }
        Shipping.remove(s, ext.soldAt, ext.itemId)
        val name = "Bundle (${matched.size}): " + matched.joinToString(" + ") { it.tagName.ifBlank { it.title.take(30) } }
        Shipping.addExternal(s, matched.first().id, name.take(120), "Mercari", ext.buyer, ext.place, ext.labelUrl,
            alsoItems = matched.drop(1).map { it.id }, box = Shipping.suggestBox(s, matched.first(), matched.size))
        val msg = "Mercari bundle: marked ${matched.size} of ${names.size} item(s) sold — " + matched.joinToString(", ") { it.title.take(30) } +
            if (matched.size < names.size) ". Not found in the app: " + names.filter { n -> matched.none { score(n, it.title) >= 0.6 } }.joinToString(", ") { it.take(30) } else ""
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
            if (names.isNullOrEmpty()) { ActivityLog.add("check", "Couldn't read the items in ${t.name.take(40)} yet (Mercari logged in?)"); continue }
            if (applyMercari(ctx, names, t) != null) n++
        }
        return n
    }
}
