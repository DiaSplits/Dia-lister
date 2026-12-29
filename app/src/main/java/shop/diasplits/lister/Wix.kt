package shop.diasplits.lister

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** diasplits.shop via the official Wix REST API (Stores, Media, eCommerce orders). All calls are blocking. */
object Wix {
    private const val BASE = "https://www.wixapis.com"
    private const val DEFAULT_VARIANT = "00000000-0000-0000-0000-000000000000"

    fun configured(s: Store) = s.str(K.WIX_KEY).isNotBlank() && s.str(K.WIX_SITE).isNotBlank()

    private fun req(s: Store, path: String): Request.Builder = Request.Builder()
        .url(BASE + path)
        .header("Authorization", s.str(K.WIX_KEY).trim())
        .header("wix-site-id", s.str(K.WIX_SITE).trim())

    private fun send(rb: Request.Builder, method: String, body: JSONObject?): JSONObject {
        val rbody = if (method == "GET") null else (body ?: JSONObject()).toString().toRequestBody(Http.JSON)
        val (code, text) = Http.call(rb.method(method, rbody).build())
        if (code !in 200..299) {
            val hint = if (text.contains("CATALOG_V3", true) || text.contains("V3", false))
                " (your store may use Wix's newer catalog — tell Claude this error)" else ""
            throw ApiException("Wix $code$hint: ${text.take(250)}")
        }
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    private fun toHtml(text: String): String =
        text.split("\n").joinToString("") { line ->
            val esc = line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            "<p>${esc.ifBlank { "&nbsp;" }}</p>"
        }

    fun post(s: Store, item: Item): PlatformListing {
        if (!configured(s)) throw ApiException("Add your Wix API key and site ID in Settings.")
        val price = item.price.toDoubleOrNull() ?: throw ApiException("Set a price first.")
        val product = JSONObject()
            .put("name", item.title.take(80))
            .put("productType", "physical")
            .put("priceData", JSONObject().put("price", price))
            .put("description", toHtml(item.description))
            .put("sku", "DL-" + item.id.take(8))
            .put("visible", true)
        if (item.brand.isNotBlank()) product.put("brand", item.brand.take(50))
        val res = send(req(s, "/stores/v1/products"), "POST", JSONObject().put("product", product))
        val p = res.getJSONObject("product")
        val pid = p.getString("id")
        val slug = p.optString("slug")

        var uploaded = 0
        val media = JSONArray()
        item.photos.forEachIndexed { i, path ->
            runCatching { uploadImage(s, path, "dl-${item.id.take(8)}-${i + 1}.jpg") }
                .onSuccess { media.put(JSONObject().put("url", it)); uploaded++ }
        }
        if (media.length() > 0) {
            runCatching { send(req(s, "/stores/v1/products/$pid/media"), "POST", JSONObject().put("media", media)) }
        }
        runCatching { setQuantity(s, pid, item.quantity.coerceAtLeast(1)) }
        runCatching { setIdentifiers(s, pid, item.barcode, item.brand) }

        val url = if (slug.isNotBlank()) "https://diasplits.shop/product-page/$slug" else "https://diasplits.shop"
        val msg = if (uploaded < item.photos.size) "${item.photos.size - uploaded} photo(s) didn't upload" else ""
        return PlatformListing(ListingState.LISTED, pid, url, msg)
    }

    private fun uploadImage(s: Store, path: String, name: String): String {
        val res = send(
            req(s, "/site-media/v1/files/generate-upload-url"), "POST",
            JSONObject().put("mimeType", "image/jpeg").put("fileName", name),
        )
        val uploadUrl = res.getString("uploadUrl").toHttpUrl().newBuilder()
            .addQueryParameter("filename", name).build()
        val put = Request.Builder().url(uploadUrl)
            .put(Images.jpegBytes(path).toRequestBody("image/jpeg".toMediaType()))
            .build()
        val (code, text) = Http.call(put)
        if (code !in 200..299) throw ApiException("Wix photo upload failed ($code)")
        val f = JSONObject(text).optJSONObject("file") ?: throw ApiException("Wix photo upload: no file")
        return f.optString("url").ifBlank { throw ApiException("Wix photo upload: no URL") }
    }

    fun setQuantity(s: Store, pid: String, q: Int) {
        val variant = JSONObject().put("variantId", DEFAULT_VARIANT).put("quantity", q)
        send(
            req(s, "/stores/v2/inventoryItems/product/$pid"), "PATCH",
            JSONObject().put(
                "inventoryItem",
                JSONObject().put("trackQuantity", true).put("variants", JSONArray().put(variant)),
            ),
        )
    }

    /** Changes the product's price on the website. */
    fun setPrice(s: Store, pid: String, price: Double) {
        try {
            send(req(s, "/stores/v1/products/$pid"), "PATCH", JSONObject().put("product", JSONObject().put("priceData", JSONObject().put("price", price))))
        } catch (e: Exception) {
            val p = getV3(s, pid)
            val vs = p.optJSONObject("variantsInfo")?.optJSONArray("variants") ?: JSONArray()
            val out = JSONArray()
            for (i in 0 until vs.length()) out.put(
                JSONObject().put("id", vs.getJSONObject(i).optString("id"))
                    .put("price", JSONObject().put("actualPrice", JSONObject().put("amount", "%.2f".format(java.util.Locale.US, price)))),
            )
            send(
                req(s, "/stores/v3/products/$pid"), "PATCH",
                JSONObject().put("product", JSONObject().put("revision", p.optString("revision")).put("variantsInfo", JSONObject().put("variants", out))),
            )
        }
    }

    /** A real JAN/UPC/EAN (8, 12, 13 or 14 digits with a valid check digit), or null. */
    fun gtin(raw: String): String? {
        val d = raw.filter { it.isDigit() }
        if (d.length !in setOf(8, 12, 13, 14) || d.all { it == '0' }) return null
        val body = d.dropLast(1).reversed()
        val sum = body.mapIndexed { i, c -> (c - '0') * (if (i % 2 == 0) 3 else 1) }.sum()
        return if ((10 - sum % 10) % 10 == d.last() - '0') d else null
    }

    /**
     * Puts the box barcode (JAN) on the product's variant in Wix, which Wix's Google feed sends as the GTIN,
     * and fixes the brand. Only Wix's newer catalog (V3) has a barcode field; on the older one only the brand is set.
     */
    fun setIdentifiers(s: Store, pid: String, barcode: String, brand: String): String {
        val code = gtin(barcode)
        return try {
            val p = getV3(s, pid)
            val vs = p.optJSONObject("variantsInfo")?.optJSONArray("variants") ?: JSONArray()
            if (code == null || vs.length() == 0) return "no barcode to add"
            val out = JSONArray()
            for (i in 0 until vs.length()) {
                val v = vs.getJSONObject(i)
                // Only what this change needs, plus the price and SKU unchanged (so nothing else gets reset).
                val o = JSONObject().put("id", v.optString("id")).put("barcode", code)
                for (k in listOf("price", "sku", "choices", "visible")) if (v.has(k)) o.put(k, v.get(k))
                out.put(o)
            }
            send(
                req(s, "/stores/v3/products/$pid"), "PATCH",
                JSONObject().put("product", JSONObject().put("revision", p.optString("revision")).put("variantsInfo", JSONObject().put("variants", out))),
            )
            "barcode $code added"
        } catch (e: Exception) {
            if (brand.isNotBlank()) {
                send(req(s, "/stores/v1/products/$pid"), "PATCH", JSONObject().put("product", JSONObject().put("brand", brand.take(50))))
                "brand set (older Wix catalog has no barcode field)"
            } else throw e
        }
    }

    /** Shows a product again (after a restock). */
    fun show(s: Store, pid: String) {
        try {
            send(req(s, "/stores/v1/products/$pid"), "PATCH", JSONObject().put("product", JSONObject().put("visible", true)))
        } catch (e: Exception) {
            val rev = getV3(s, pid).optString("revision")
            send(req(s, "/stores/v3/products/$pid"), "PATCH", JSONObject().put("product", JSONObject().put("revision", rev).put("visible", true)))
        }
    }

    /** Hides the product and sets stock to 0. */
    fun delist(s: Store, pid: String) {
        runCatching { setQuantity(s, pid, 0) }
        try {
            send(req(s, "/stores/v1/products/$pid"), "PATCH", JSONObject().put("product", JSONObject().put("visible", false)))
        } catch (e: Exception) {
            // Newer catalog (V3): updates need the product's current revision.
            val rev = getV3(s, pid).optString("revision")
            send(
                req(s, "/stores/v3/products/$pid"), "PATCH",
                JSONObject().put("product", JSONObject().put("revision", rev).put("visible", false)),
            )
        }
    }

    private fun iso(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(ms))

    /** One product line on a website order. */
    data class OrderLine(val orderId: String, val productId: String, val quantity: Int)

    /** Product lines bought on the website since the given time. */
    fun orderLinesSince(s: Store, sinceMs: Long): List<OrderLine> {
        val body = JSONObject().put(
            "search",
            JSONObject()
                .put("filter", JSONObject().put("createdDate", JSONObject().put("\$gt", iso(sinceMs))))
                .put("cursorPaging", JSONObject().put("limit", 100)),
        )
        val res = send(req(s, "/ecom/v1/orders/search"), "POST", body)
        val out = mutableListOf<OrderLine>()
        val orders = res.optJSONArray("orders") ?: return out
        for (i in 0 until orders.length()) {
            val o = orders.getJSONObject(i)
            if (o.optString("status") == "INITIALIZED") continue
            val oid = o.optString("id").ifBlank { o.optString("number") }
            val li = o.optJSONArray("lineItems") ?: continue
            for (j in 0 until li.length()) {
                val line = li.getJSONObject(j)
                val id = line.optJSONObject("catalogReference")?.optString("catalogItemId") ?: ""
                if (id.isNotBlank()) out += OrderLine(oid, id, line.optInt("quantity", 1).coerceAtLeast(1))
            }
        }
        return out
    }

    /** A website product, as needed to copy it elsewhere. */
    data class Product(
        val id: String, val name: String, val description: String, val price: Double,
        val images: List<String>, val visible: Boolean, val inStock: Boolean,
    )

    private fun parseProduct(p: JSONObject): Product {
        val imgs = mutableListOf<String>()
        val media = p.optJSONObject("media")
        media?.optJSONObject("mainMedia")?.optJSONObject("image")?.optString("url")?.takeIf { it.isNotBlank() }?.let { imgs += it }
        val items = media?.optJSONArray("items")
        if (items != null) for (j in 0 until items.length()) {
            val u = items.getJSONObject(j).optJSONObject("image")?.optString("url") ?: ""
            if (u.isNotBlank() && u !in imgs) imgs += u
        }
        val desc = p.optString("description")
            .replace(Regex("(?i)<br\\s*/?>|</p>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace(Regex("\n{3,}"), "\n\n").trim()
        val stock = p.optJSONObject("stock")
        return Product(
            id = p.getString("id"),
            name = p.optString("name"),
            description = desc,
            price = p.optJSONObject("priceData")?.optDouble("price") ?: p.optJSONObject("price")?.optDouble("price") ?: 0.0,
            images = imgs.take(8),
            visible = p.optBoolean("visible", true),
            inStock = stock?.optBoolean("inStock", true) ?: true,
        )
    }

    private fun parseV3(p: JSONObject): Product {
        val imgs = mutableListOf<String>()
        fun addMedia(m: JSONObject?) {
            if (m == null) return
            val u = m.optJSONObject("image")?.optString("url")?.ifBlank { null } ?: m.optString("url").ifBlank { null }
            if (u != null && u !in imgs) imgs += u
        }
        val media = p.optJSONObject("media")
        addMedia(media?.optJSONObject("main"))
        val items = media?.optJSONObject("itemsInfo")?.optJSONArray("items")
        if (items != null) for (j in 0 until items.length()) addMedia(items.optJSONObject(j))
        val desc = p.optString("plainDescription")
            .replace(Regex("(?i)<br\\s*/?>|</p>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace(Regex("\n{3,}"), "\n\n").trim()
        val price = p.optJSONObject("actualPriceRange")?.optJSONObject("minValue")?.optString("amount")?.toDoubleOrNull() ?: 0.0
        val status = p.optJSONObject("inventory")?.optString("availabilityStatus") ?: "IN_STOCK"
        return Product(
            id = p.getString("id"), name = p.optString("name"), description = desc, price = price,
            images = imgs.take(8), visible = p.optBoolean("visible", true), inStock = status != "OUT_OF_STOCK",
        )
    }

    private val V3_FIELDS = listOf("PLAIN_DESCRIPTION", "MEDIA_ITEMS_INFO")

    private fun getV3(s: Store, pid: String): JSONObject {
        val q = V3_FIELDS.joinToString("&") { "fields=$it" }
        return send(req(s, "/stores/v3/products/$pid?$q"), "GET", null).getJSONObject("product")
    }

    fun product(s: Store, pid: String): Product =
        try { parseV3(getV3(s, pid)) } catch (e: Exception) {
            parseProduct(send(req(s, "/stores/v1/products/$pid"), "GET", null).getJSONObject("product"))
        }

    /** Every product, using Wix's newer catalog (V3). */
    private fun allProductsV3(s: Store): List<Product> {
        val out = mutableListOf<Product>()
        var cursor: String? = null
        do {
            val paging = JSONObject().put("limit", 100)
            if (cursor != null) paging.put("cursor", cursor)
            val body = JSONObject()
                .put("query", JSONObject().put("cursorPaging", paging))
                .put("fields", org.json.JSONArray(V3_FIELDS))
            val res = send(req(s, "/stores/v3/products/query"), "POST", body)
            val arr = res.optJSONArray("products") ?: break
            for (i in 0 until arr.length()) out += parseV3(arr.getJSONObject(i))
            cursor = res.optJSONObject("pagingMetadata")?.optJSONObject("cursors")?.optString("next")?.ifBlank { null }
        } while (cursor != null && arr.length() > 0)
        return out
    }

    /** Every product in the store (newer catalog first, then the older one). */
    fun allProducts(s: Store): List<Product> =
        try { allProductsV3(s) } catch (e: Exception) {
            try { allProductsV1(s) } catch (e2: Exception) { throw e }
        }

    private fun allProductsV1(s: Store): List<Product> {
        val out = mutableListOf<Product>()
        var offset = 0
        while (true) {
            val body = JSONObject().put(
                "query", JSONObject().put("paging", JSONObject().put("limit", 100).put("offset", offset)),
            )
            val res = send(req(s, "/stores/v1/products/query"), "POST", body)
            val arr = res.optJSONArray("products") ?: break
            for (i in 0 until arr.length()) out += parseProduct(arr.getJSONObject(i))
            if (arr.length() < 100) break
            offset += 100
        }
        return out
    }
}
