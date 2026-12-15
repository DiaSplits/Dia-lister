package shop.diasplits.lister

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Your other sources besides UNiTY: Maki (lots by series, paid by PayPal) and Buyee (Japanese auctions). */
object Suppliers {
    const val BUYEE_LOGIN = "https://buyee.jp/mypage"

    // ---------------- Maki: lot orders read from a screenshot of her list ----------------

    data class LotRow(val series: String, val qty: Int, val eachCents: Long)

    /** Reads Maki's order table (series / quantity / price per item) from screenshots. */
    fun readLot(ctx: Context, images: List<Uri>): List<LotRow> {
        val s = Store.get(ctx)
        val parts = JSONArray()
        for (u in images.take(4)) {
            val path = Images.importUri(ctx, u) ?: continue
            val bytes = Images.jpegBytes(path, 1600, 85).also { java.io.File(path).delete() }
            parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))))
        }
        if (parts.length() == 0) throw Exception("Couldn't open those pictures.")
        parts.put(JSONObject().put("text", """
            This is a wholesale order list of anime merchandise grouped by series, with quantity and price per item.
            Return ONLY JSON: {"rows":[{"series":"name","qty":number,"each":dollars}]}
            Skip rows with quantity 0 and the total row.
        """.trimIndent()))
        val out = Gemini.generate(s, parts, json = true, maxTokens = 1500, lite = true)
        val o = JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1))
        val a = o.optJSONArray("rows") ?: JSONArray()
        return (0 until a.length()).mapNotNull { i ->
            val r = a.optJSONObject(i) ?: return@mapNotNull null
            val q = r.optInt("qty"); if (q <= 0) return@mapNotNull null
            LotRow(r.optString("series").trim(), q, Math.round(r.optDouble("each", 0.0) * 100))
        }
    }

    /** Saves a Maki lot as order lines (one per series). Shipping and PayPal fees are spread over it by price. */
    fun addLot(ctx: Context, rows: List<LotRow>, extraCents: Long, month: String, note: String): String {
        val ss = SupplyStore.get(ctx)
        val now = System.currentTimeMillis()
        val id = "maki-$now"
        val value = rows.sumOf { it.eachCents * it.qty }.coerceAtLeast(1)
        ss.upsert(rows.map { r ->
            SupplyLine(
                key = "$id:${r.series}", orderNo = id, orderDate = now, sku = "", name = "${r.series} (Maki lot)",
                qty = r.qty, unitCents = r.eachCents,
                landedCents = if (extraCents > 0) r.eachCents + extraCents * r.eachCents / value else 0,
                arrival = month, dateNote = if (month.isNotBlank()) "Set by you" else "", series = r.series,
                source = "Maki", status = "ordered", looked = true,
            )
        })
        val total = rows.sumOf { it.eachCents * it.qty } + extraCents
        return ("Added Maki's lot: ${rows.sumOf { it.qty }} items in ${rows.size} series, ${EventStore.money(total)}" +
            (if (note.isNotBlank()) " ($note)" else "") + ".").also { ActivityLog.add("unity", it) }
    }

    // ---------------- Buyee: read your account with your login ----------------

    internal const val TEXT_JS = """
        async function(){
          var wait = function(ms){ return new Promise(function(r){ setTimeout(r, ms); }); };
          var last = -1, same = 0;
          for (var i = 0; i < 20; i++) {
            var n = (document.body && document.body.innerText || '').length;
            if (n > 300 && n === last) { same++; if (same >= 2) break; } else same = 0;
            last = n; await wait(600);
          }
          var links = [].slice.call(document.querySelectorAll('a[href]')).map(function(a){ return {h: a.href, t: (a.innerText || '').trim().slice(0, 60)}; });
          return JSON.stringify({url: location.href, text: (document.body.innerText || '').slice(0, 12000), links: links.slice(0, 400)});
        }
    """

    internal suspend fun page(ctx: Context, url: String): JSONObject? =
        PageReader.evalAsync(ctx, url, TEXT_JS, timeoutMs = 35_000)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** Today's yen → dollar rate (falls back to a typical rate if it can't be fetched). */
    private fun jpyToUsd(): Double = runCatching {
        val r = okhttp3.Request.Builder().url("https://open.er-api.com/v6/latest/JPY").build()
        val (code, body) = Http.call(r)
        if (code in 200..299) JSONObject(body).getJSONObject("rates").getDouble("USD") else null
    }.getOrNull() ?: 0.0066

    suspend fun syncBuyee(ctx: Context, progress: (String) -> Unit = {}): String {
        val s = Store.get(ctx)
        progress("Opening your Buyee account…")
        val home = page(ctx, BUYEE_LOGIN) ?: throw Exception("Buyee didn't load.")
        if (home.optString("url").contains("login", true) || home.optString("url").contains("signup", true)) {
            s.setBool(K.BUYEE_CONNECTED, false); throw Exception("Log in to Buyee first.")
        }
        // Follow the account's own links to won auctions, packages and shipping.
        val links = home.optJSONArray("links") ?: JSONArray()
        val want = Regex("won|auction/list|myauction|baggage|package|shipment|shipping|purchase|order", RegexOption.IGNORE_CASE)
        val urls = (0 until links.length()).mapNotNull { links.optJSONObject(it)?.optString("h") }
            .filter { it.contains("buyee.jp") && want.containsMatchIn(it) && !it.contains("help", true) && !it.contains("guide", true) }
            .distinct().take(5)
        val texts = mutableListOf("PAGE ${home.optString("url")}\n${home.optString("text")}")
        urls.forEachIndexed { i, u ->
            progress("Reading Buyee (${i + 1} of ${urls.size})…")
            page(ctx, u)?.let { texts += "PAGE ${it.optString("url")}\n${it.optString("text")}" }
        }
        ActivityLog.add("check", "Read ${texts.size} Buyee page(s): " + texts.joinToString { it.lineSequence().first().removePrefix("PAGE ").substringAfter("buyee.jp").take(40) })
        if (!Gemini.configured(s)) throw Exception("Add a Gemini key to read Buyee.")
        progress("Reading your auctions and packages…")
        val prompt = """
            These are pages from the buyer's own Buyee (Japanese proxy service) account. List every item they won or bought
            that hasn't been delivered to them yet, plus recently delivered ones.
            Return ONLY JSON:
            {"items":[{"id":"auction or order id","title_en":"short English name","title_jp":"original title",
                       "date":"YYYY-MM-DD won/bought or empty","price_jpy":number,"fees_jpy":Buyee/domestic shipping/payment fees for this item or 0,
                       "status":"waiting|warehouse|shipped|delivered","package":"package id or empty","tracking":"tracking number or empty"}],
             "packages":[{"package":"id","intl_shipping_jpy":number,"tracking":"","status":"preparing|shipped|delivered"}]}
            Only use what's on the pages.

            ${texts.joinToString("\n\n").take(30000)}
        """.trimIndent()
        val out = withContext(Dispatchers.IO) { Gemini.generate(s, JSONArray().put(JSONObject().put("text", prompt)), json = true, maxTokens = 3000, lite = true) }
        val o = JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1))
        val rate = withContext(Dispatchers.IO) { jpyToUsd() }
        val pkgs = o.optJSONArray("packages") ?: JSONArray()
        val pkgShip = mutableMapOf<String, Pair<Double, String>>()
        for (i in 0 until pkgs.length()) pkgs.optJSONObject(i)?.let { p -> pkgShip[p.optString("package")] = p.optDouble("intl_shipping_jpy", 0.0) to p.optString("tracking") }
        val items = o.optJSONArray("items") ?: JSONArray()
        val parsed = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
        // International shipping of a package is split over its items by price.
        val pkgValue = parsed.groupBy { it.optString("package") }.mapValues { (_, l) -> l.sumOf { it.optDouble("price_jpy", 0.0) } }
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US); val mfmt = SimpleDateFormat("yyyy-MM", Locale.US)
        val lines = parsed.map { it0 ->
            val id = it0.optString("id").ifBlank { it0.optString("title_jp").hashCode().toString() }
            val price = it0.optDouble("price_jpy", 0.0)
            val pkg = it0.optString("package")
            val ship = pkgShip[pkg]?.first?.let { total -> if ((pkgValue[pkg] ?: 0.0) > 0) total * price / pkgValue[pkg]!! else 0.0 } ?: 0.0
            val all = price + it0.optDouble("fees_jpy", 0.0) + ship
            val date = runCatching { fmt.parse(it0.optString("date"))!!.time }.getOrDefault(System.currentTimeMillis())
            val st = it0.optString("status")
            SupplyLine(
                key = "buyee:$id", orderNo = id, orderDate = date, sku = "",
                name = it0.optString("title_en").ifBlank { it0.optString("title_jp") }.take(90),
                qty = 1, unitCents = Math.round(price * rate * 100), landedCents = Math.round(all * rate * 100),
                arrival = mfmt.format(Date(date + 30L * 86_400_000)), dateNote = "Estimate: about a month after winning",
                source = "Buyee", looked = true, series = it0.optString("title_jp").take(60),
                status = when (st) { "delivered" -> "arrived"; "shipped" -> "shipped"; else -> "ordered" },
                arrivedQty = if (st == "delivered") 1 else 0,
                tracking = it0.optString("tracking").ifBlank { pkgShip[pkg]?.second.orEmpty() },
            )
        }
        val ss = SupplyStore.get(ctx)
        // Keep what you've done with a line; update its status, costs and tracking from Buyee.
        val existing = ss.lines.value.associateBy { it.key }
        ss.upsert(lines.filter { it.key !in existing })
        ss.updateAll { l -> lines.firstOrNull { it.key == l.key }?.let { n ->
            l.copy(status = if (l.status == "arrived") "arrived" else n.status, landedCents = n.landedCents, tracking = n.tracking.ifBlank { l.tracking })
        } ?: l }
        s.setLong("buyee_last_sync", System.currentTimeMillis())
        return ("Buyee: ${lines.size} item(s), ${lines.count { it.status != "arrived" }} still on the way " +
            "(¥1 = $${"%.4f".format(rate)}).").also { ActivityLog.add("unity", it) }
    }

    /** Daily, from the background check. */
    suspend fun automatic(ctx: Context) {
        val s = Store.get(ctx)
        if (!s.bool(K.BUYEE_CONNECTED, false) || System.currentTimeMillis() - s.long("buyee_last_sync", 0) < 20L * 3600_000) return
        runCatching { syncBuyee(ctx) }.onFailure { ActivityLog.add("error", "Buyee: ${it.message}") }
    }
}
