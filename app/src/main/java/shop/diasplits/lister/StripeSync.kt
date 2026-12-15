package shop.diasplits.lister

import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import kotlin.math.roundToLong

/**
 * Copies products into your Stripe product catalog, so in-person POS apps that read it
 * (like "Payment for Stripe") show them. Uses a restricted Stripe key that can only manage products.
 * All calls are blocking.
 */
object StripeSync {
    private const val BASE = "https://api.stripe.com/v1"

    fun configured(s: Store) = s.str(K.STRIPE_KEY).isNotBlank()

    internal fun call(s: Store, method: String, path: String, form: Map<String, String> = emptyMap(), query: Map<String, String> = emptyMap()): JSONObject {
        val url = (BASE + path).toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val rb = Request.Builder().url(url).header("Authorization", "Bearer ${s.str(K.STRIPE_KEY).trim()}")
        if (method == "POST") {
            val fb = FormBody.Builder(); form.forEach { (k, v) -> fb.add(k, v) }
            rb.post(fb.build())
        } else rb.get()
        val (code, text) = Http.call(rb.build())
        if (code !in 200..299) {
            val m = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrNull() ?: text.take(200)
            throw ApiException("Stripe $code: $m")
        }
        return JSONObject(text)
    }

    // Remembers which Stripe product belongs to which website product / app item, so nothing is copied twice.
    private fun map(s: Store): JSONObject = runCatching { JSONObject(s.str(K.STRIPE_MAP)) }.getOrDefault(JSONObject())
    private fun remember(s: Store, key: String, stripeId: String) {
        synchronized(this) { val m = map(s); m.put(key, stripeId); s.setStr(K.STRIPE_MAP, m.toString()) }
    }
    fun stripeIdFor(s: Store, key: String): String? = map(s).optString(key).ifBlank { null }

    private fun findByMetadata(s: Store, field: String, value: String): String? = runCatching {
        val r = call(s, "GET", "/products/search", query = mapOf("query" to "metadata['$field']:'$value'", "limit" to "1"))
        r.optJSONArray("data")?.optJSONObject(0)?.optString("id")?.ifBlank { null }
    }.getOrNull()

    private fun cents(price: Double) = (price * 100).roundToLong().toString()

    /** Creates (or reactivates) a Stripe product. Returns its ID and whether it was new. */
    private fun upsert(
        s: Store, key: String, metaField: String, metaValue: String,
        name: String, description: String, price: Double, images: List<String>, active: Boolean,
    ): Pair<String, Boolean> {
        val existing = stripeIdFor(s, key) ?: findByMetadata(s, metaField, metaValue)
        if (existing != null) {
            remember(s, key, existing)
            val f = mutableMapOf("name" to name.take(250), "active" to active.toString())
            if (description.isNotBlank()) f["description"] = description.take(5000)
            images.take(8).forEachIndexed { i, u -> f["images[$i]"] = u }
            runCatching { call(s, "POST", "/products/$existing", f) }
            updatePrice(s, existing, price)
            return existing to false
        }
        val f = mutableMapOf(
            "name" to name.take(250).ifBlank { "Item" },
            "active" to active.toString(),
            "default_price_data[currency]" to "usd",
            "default_price_data[unit_amount]" to cents(price),
            "metadata[$metaField]" to metaValue,
            "metadata[source]" to "dialister",
        )
        if (description.isNotBlank()) f["description"] = description.take(5000)
        images.take(8).forEachIndexed { i, u -> f["images[$i]"] = u }
        val id = call(s, "POST", "/products", f).getString("id")
        remember(s, key, id)
        return id to true
    }

    /** Stripe prices can't be edited, so a changed price gets a new default price. */
    private fun updatePrice(s: Store, productId: String, price: Double) {
        runCatching {
            val p = call(s, "GET", "/products/$productId", query = mapOf("expand[]" to "default_price"))
            val cur = p.optJSONObject("default_price")?.optLong("unit_amount") ?: -1
            if (cur == cents(price).toLong()) return
            val newPrice = call(
                s, "POST", "/prices",
                mapOf("product" to productId, "currency" to "usd", "unit_amount" to cents(price)),
            ).getString("id")
            call(s, "POST", "/products/$productId", mapOf("default_price" to newPrice))
        }
    }

    /** Copies one website product. */
    fun syncWixProduct(s: Store, wp: Wix.Product): Boolean =
        upsert(
            s, "wix:${wp.id}", "wix_id", wp.id, wp.name, wp.description, wp.price, wp.images,
            active = wp.visible && wp.inStock,
        ).second

    /** Copies every website product. Returns a short summary. */
    fun copyWholeShop(s: Store, onProgress: (Int, Int) -> Unit): String {
        val products = Wix.allProducts(s)
        var added = 0; var updated = 0; var failed = 0
        products.forEachIndexed { i, wp ->
            onProgress(i + 1, products.size)
            try { if (syncWixProduct(s, wp)) added++ else updated++ } catch (e: Exception) { failed++ }
        }
        return buildString {
            append("Done: $added added to Stripe")
            if (updated > 0) append(", $updated already there (updated)")
            if (failed > 0) append(", $failed couldn't be copied")
            append(". Hidden or sold-out products were added as inactive.")
        }
    }

    /** Adds an app item to Stripe (uses the website's photo links when it's on the website). */
    fun syncItem(s: Store, item: Item) {
        val wixId = item.listing(Platform.WIX).listingId
        if (wixId.isNotBlank() && Wix.configured(s)) {
            val wp = Wix.product(s, wixId)
            syncWixProduct(s, wp)
            return
        }
        upsert(
            s, "item:${item.id}", "dialister_id", item.id, item.title, item.description,
            item.price.toDoubleOrNull() ?: 0.0, emptyList(), active = !item.sold,
        )
    }

    /** Hides a sold-out item in Stripe so it no longer shows in the POS. */
    fun deactivate(s: Store, item: Item) {
        val wixId = item.listing(Platform.WIX).listingId
        val id = (if (wixId.isNotBlank()) stripeIdFor(s, "wix:$wixId") else null) ?: stripeIdFor(s, "item:${item.id}") ?: return
        call(s, "POST", "/products/$id", mapOf("active" to "false"))
    }

    /** One in-person card payment, with whatever it tells us about what was sold. */
    data class Payment(val id: String, val text: String, val lines: List<Pair<String, Int>>, val amount: Long, val created: Long = 0)

    /** In-person (card-present) payments since the given time, newest first. Needs PaymentIntents: Read. */
    fun inPersonPayments(s: Store, sinceSec: Long, limit: Int = 50): List<Payment> {
        val r = call(
            s, "GET", "/payment_intents",
            query = mapOf("limit" to "$limit", "created[gte]" to "$sinceSec"),
        )
        val out = mutableListOf<Payment>()
        val data = r.optJSONArray("data") ?: return out
        for (i in 0 until data.length()) {
            val pi = data.getJSONObject(i)
            if (pi.optString("status") != "succeeded") continue
            val types = pi.optJSONArray("payment_method_types")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            if (types.none { it.endsWith("_present") }) continue // online payments (like your website) are handled elsewhere
            val meta = pi.optJSONObject("metadata")
            if (meta?.optString("source") == "dialister") continue // checkout in DiaLister already updated stock
            val metaText = meta?.let { m -> m.keys().asSequence().joinToString(" ") { k -> "$k: ${m.optString(k)}" } } ?: ""
            val text = listOf(pi.optString("description"), metaText, pi.optString("statement_descriptor")).joinToString(" | ")
            val lines = mutableListOf<Pair<String, Int>>()
            val inv = pi.optString("invoice").takeIf { it.startsWith("in_") }
            if (inv != null) runCatching {
                val l = call(s, "GET", "/invoices/$inv/lines", query = mapOf("limit" to "100"))
                val arr = l.optJSONArray("data")
                if (arr != null) for (j in 0 until arr.length()) {
                    val line = arr.getJSONObject(j)
                    val prod = line.optJSONObject("price")?.optString("product")
                        ?: line.optJSONObject("pricing")?.optJSONObject("price_details")?.optString("product") ?: ""
                    if (prod.isNotBlank()) lines += prod to line.optInt("quantity", 1).coerceAtLeast(1)
                }
            }
            out += Payment(pi.getString("id"), text, lines, pi.optLong("amount"), pi.optLong("created") * 1000)
        }
        return out
    }

    /** Works out which app items a payment was for. Returns item ID to units. */
    fun match(s: Store, items: List<Item>, p: Payment): Map<String, Int> {
        val reverse = mutableMapOf<String, String>() // stripe product -> key
        val m = map(s)
        m.keys().forEach { k -> reverse[m.optString(k)] = k }
        fun itemForKey(key: String): Item? = when {
            key.startsWith("wix:") -> items.firstOrNull { it.listing(Platform.WIX).listingId == key.removePrefix("wix:") }
            key.startsWith("item:") -> items.firstOrNull { it.id == key.removePrefix("item:") }
            else -> null
        }
        val found = mutableMapOf<String, Int>()
        // 1. Invoice line items (exact).
        for ((prod, qty) in p.lines) reverse[prod]?.let(::itemForKey)?.let { found[it.id] = (found[it.id] ?: 0) + qty }
        if (found.isNotEmpty()) return found
        // 2. Stripe product IDs written in the description or metadata.
        Regex("prod_[A-Za-z0-9]+").findAll(p.text).forEach { mr ->
            reverse[mr.value]?.let(::itemForKey)?.let { found[it.id] = (found[it.id] ?: 0) + 1 }
        }
        if (found.isNotEmpty()) return found
        // 3. Barcode or item name written in the description.
        val t = p.text.lowercase()
        items.filter { !it.sold }.forEach { item ->
            val name = item.title.trim().lowercase()
            if (Barcodes.code(item).lowercase() in t || (name.length >= 6 && name in t)) found[item.id] = 1
        }
        return found
    }

    /** Raw view of the newest in-person payment, to see what the POS app records. */
    fun describeLatest(s: Store): String {
        val p = inPersonPayments(s, System.currentTimeMillis() / 1000 - 30L * 24 * 3600, 10).firstOrNull()
            ?: return "No in-person card payments in the last 30 days. (Check the key has PaymentIntents: Read.)"
        return buildString {
            append("Latest in-person payment: $${"%.2f".format(p.amount / 100.0)}\n")
            append("Details: ${p.text.ifBlank { "(none)" }}\n")
            append("Items listed: ${if (p.lines.isEmpty()) "(none)" else p.lines.joinToString { "${it.first} ×${it.second}" }}")
        }
    }
}
