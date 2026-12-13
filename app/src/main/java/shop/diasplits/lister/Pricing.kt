package shop.diasplits.lister

import android.net.Uri
import android.util.Base64
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToLong

data class Comp(val title: String, val price: Double, val url: String, val source: String)

data class PriceReport(
    val suggested: Double?,
    val basis: String,
    val comps: List<Comp>,
    val lines: List<String>,
)

/**
 * Pricing uses only allowed sources:
 *  - your own past sales in this app
 *  - eBay's official Browse API (current asking prices)
 *  - eBay's Marketplace Insights API (sold prices) — only if eBay approves your developer account
 *  - buttons that open eBay / Mercari "sold" searches for you to look at yourself
 */
object Pricing {
    private var token = ""
    private var tokenScope = ""
    private var tokenExp = 0L

    private const val SCOPE_BASIC = "https://api.ebay.com/oauth/api_scope"
    private const val SCOPE_INSIGHTS = "https://api.ebay.com/oauth/api_scope/buy.marketplace.insights"

    fun ebayConfigured(s: Store) = s.str(K.EBAY_ID).isNotBlank() && s.str(K.EBAY_SECRET).isNotBlank()

    fun ebaySoldUrl(q: String) =
        "https://www.ebay.com/sch/i.html?_nkw=${Uri.encode(q)}&LH_Sold=1&LH_Complete=1"

    fun mercariSoldUrl(q: String) =
        "https://www.mercari.com/search/?keyword=${Uri.encode(q)}&itemStatuses=2"

    fun money(v: Double) = String.format(Locale.US, "$%.2f", v)

    private fun tokens(s: String): Set<String> =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }.toSet()

    fun score(q: String, title: String): Double {
        val qt = tokens(q)
        if (qt.isEmpty()) return 0.0
        val tt = tokens(title)
        return qt.count { it in tt }.toDouble() / qt.size
    }

    private fun median(list: List<Comp>): Double {
        val s = list.map { it.price }.sorted()
        if (s.isEmpty()) return 0.0
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    private fun filterMatches(q: String, list: List<Comp>): List<Comp> {
        val strict = list.filter { score(q, it.title) >= 0.6 }
        if (strict.size >= 3) return strict
        return list.filter { score(q, it.title) >= 0.4 }
    }

    @Synchronized
    private fun ebayToken(s: Store, scope: String): String {
        if (token.isNotBlank() && tokenScope == scope && System.currentTimeMillis() < tokenExp) return token
        val basic = Base64.encodeToString(
            "${s.str(K.EBAY_ID).trim()}:${s.str(K.EBAY_SECRET).trim()}".toByteArray(),
            Base64.NO_WRAP,
        )
        val req = Request.Builder()
            .url("https://api.ebay.com/identity/v1/oauth2/token")
            .header("Authorization", "Basic $basic")
            .post(FormBody.Builder().add("grant_type", "client_credentials").add("scope", scope).build())
            .build()
        val (code, text) = Http.call(req)
        if (code !in 200..299) throw ApiException("eBay sign-in failed ($code). Check your eBay keys.")
        val o = JSONObject(text)
        token = o.getString("access_token")
        tokenScope = scope
        tokenExp = System.currentTimeMillis() + (o.optLong("expires_in", 3600) - 120) * 1000
        return token
    }

    /** Current fixed-price eBay listings (official Browse API). Blocking. */
    fun ebayActive(s: Store, q: String): List<Comp> {
        val url = "https://api.ebay.com/buy/browse/v1/item_summary/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("limit", "50")
            .addQueryParameter("filter", "buyingOptions:{FIXED_PRICE}")
            .build()
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer ${ebayToken(s, SCOPE_BASIC)}")
            .header("X-EBAY-C-MARKETPLACE-ID", "EBAY_US")
            .build()
        val (code, text) = Http.call(req)
        if (code !in 200..299) throw ApiException("eBay search error $code")
        val arr = JSONObject(text).optJSONArray("itemSummaries") ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            val o = arr.getJSONObject(it)
            val p = o.optJSONObject("price")?.optString("value")?.toDoubleOrNull() ?: return@mapNotNull null
            Comp(o.optString("title"), p, o.optString("itemWebUrl"), "eBay asking")
        }
    }

    /** eBay sold items (Marketplace Insights — needs eBay approval). Blocking. */
    fun ebaySold(s: Store, q: String): List<Comp> {
        val url = "https://api.ebay.com/buy/marketplace_insights/v1_beta/item_sales/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("limit", "50")
            .build()
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer ${ebayToken(s, SCOPE_INSIGHTS)}")
            .header("X-EBAY-C-MARKETPLACE-ID", "EBAY_US")
            .build()
        val (code, text) = Http.call(req)
        if (code !in 200..299) throw ApiException("not approved yet ($code)")
        val arr = JSONObject(text).optJSONArray("itemSales") ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            val o = arr.getJSONObject(it)
            val p = o.optJSONObject("lastSoldPrice")?.optString("value")?.toDoubleOrNull() ?: return@mapNotNull null
            Comp(o.optString("title"), p, o.optString("itemWebUrl"), "eBay sold")
        }
    }

    fun ownHistory(s: Store, q: String, excludeId: String): List<Comp> =
        s.items.value.filter { it.sold && it.id != excludeId }.mapNotNull {
            val p = it.soldPrice.ifBlank { it.price }.toDoubleOrNull() ?: return@mapNotNull null
            val sc = maxOf(score(q, it.title), score(q, it.searchQuery))
            if (sc >= 0.5) Comp(it.title, p, "", "You sold (${it.soldOn?.short ?: "?"})") else null
        }

    /** Blocking. */
    fun report(s: Store, q: String, excludeId: String, aiEstimate: Double?): PriceReport {
        val lines = mutableListOf<String>()
        val own = ownHistory(s, q, excludeId)
        var sold: List<Comp> = emptyList()
        var active: List<Comp> = emptyList()

        if (ebayConfigured(s)) {
            if (s.bool(K.EBAY_INSIGHTS, false)) {
                sold = try { filterMatches(q, ebaySold(s, q)) } catch (e: Exception) {
                    lines += "eBay sold data: ${e.message}"; emptyList()
                }
            }
            active = try { filterMatches(q, ebayActive(s, q)) } catch (e: Exception) {
                lines += "eBay: ${e.message}"; emptyList()
            }
        } else {
            lines += "Add eBay developer keys in Settings to see live eBay prices."
        }

        if (own.isNotEmpty()) lines += "Your past sales: ${own.size} (middle price ${money(median(own))})"
        if (sold.isNotEmpty()) lines += "eBay sold, last 90 days: ${sold.size} (middle ${money(median(sold))})"
        if (active.isNotEmpty()) {
            val ps = active.map { it.price }.sorted()
            lines += "eBay asking now: ${active.size} listings, ${money(ps.first())} – ${money(median(active))} – ${money(ps.last())}"
        }
        if (aiEstimate != null) lines += "AI's guess: ${money(aiEstimate)}"

        val pick: Pair<Double?, String> = when {
            own.size >= 2 -> median(own) to "your own past sales"
            sold.size >= 3 -> median(sold) to "eBay sold prices"
            active.size >= 3 -> median(active) * 0.9 to "eBay asking prices, minus 10% (asks usually run above what things sell for)"
            own.size == 1 -> own[0].price to "your last sale of this item"
            active.isNotEmpty() -> median(active) * 0.9 to "the few eBay listings found (weak match)"
            aiEstimate != null -> aiEstimate to "the AI's guess only — check sold listings"
            else -> null to "not enough data — check sold listings"
        }
        val suggested = pick.first?.let { maxOf(1.0, it.roundToLong().toDouble()) }
        return PriceReport(suggested, pick.second, own + sold + active.take(12), lines)
    }
}
