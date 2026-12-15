package shop.diasplits.lister

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Platform(
    val label: String,
    val short: String,
    val home: String,
    val loginUrl: String,
    val sellUrl: String,
) {
    WIX("diasplits.shop", "Shop", "https://diasplits.shop", "", ""),
    MERCARI("Mercari", "Mercari", "https://www.mercari.com", "https://www.mercari.com/login/", "https://www.mercari.com/sell/"),
    DEPOP("Depop", "Depop", "https://www.depop.com", "https://www.depop.com/login/", "https://www.depop.com/products/create/"),
    VINTED("Vinted", "Vinted", "https://www.vinted.com", "https://www.vinted.com/member/signup/select_type?ref_url=%2F", "https://www.vinted.com/items/new");

    val isMarketplace: Boolean get() = this != WIX
}

enum class ListingState(val label: String) {
    NONE("Not posted"),
    POSTING("Posting…"),
    LISTED("Live"),
    SOLD("Sold here"),
    NEEDS_DELIST("Remove by hand"),
    DELISTED("Removed"),
    ERROR("Error"),
}

data class PlatformListing(
    val state: ListingState = ListingState.NONE,
    val listingId: String = "",
    val url: String = "",
    val message: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("state", state.name)
        .put("listingId", listingId)
        .put("url", url)
        .put("message", message)

    companion object {
        fun fromJson(o: JSONObject) = PlatformListing(
            runCatching { ListingState.valueOf(o.optString("state")) }.getOrDefault(ListingState.NONE),
            o.optString("listingId"),
            o.optString("url"),
            o.optString("message"),
        )
    }
}

data class Item(
    val id: String = UUID.randomUUID().toString(),
    val createdAt: Long = System.currentTimeMillis(),
    val photos: List<String> = emptyList(),
    val title: String = "",
    val description: String = "",
    val price: String = "",
    val condition: String = "",
    val brand: String = "",
    val category: String = "",
    val searchQuery: String = "",
    val aiTitle: String = "",
    val aiDescription: String = "",
    val platforms: Map<Platform, PlatformListing> = emptyMap(),
    val sold: Boolean = false,
    val soldOn: Platform? = null,
    val soldAt: Long = 0,
    val soldPrice: String = "",
    /** Units still available to sell. */
    val quantity: Int = 1,
    /** Units sold so far. */
    val soldCount: Int = 0,
    /** Short name for price tags, focused on the character. */
    val tagName: String = "",
    /** What you paid for it (optional, blank if you don't know). */
    val cost: String = "",
    /** Box you ship it in, e.g. "10x6x6" (optional; blank = suggest one). */
    val box: String = "",
    /** The product's own barcode (JAN/UPC on the box), so restocks find this listing. */
    val barcode: String = "",
) {
    fun listing(p: Platform): PlatformListing = platforms[p] ?: PlatformListing()

    val costCents: Long? get() = cost.trim().removePrefix("$").toDoubleOrNull()?.let { Math.round(it * 100) }
    val ageDays: Int get() = ((System.currentTimeMillis() - createdAt) / 86_400_000L).toInt()

    /** Marketplaces where one sold but there's stock left, so it should be posted again. */
    val needsRelist: List<Platform>
        get() = if (sold || quantity <= 0) emptyList()
        else Platform.values().filter { it.isMarketplace && listing(it).state == ListingState.SOLD }
    fun withListing(p: Platform, l: PlatformListing): Item = copy(platforms = platforms + (p to l))

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("createdAt", createdAt)
        o.put("photos", JSONArray(photos))
        o.put("title", title)
        o.put("description", description)
        o.put("price", price)
        o.put("condition", condition)
        o.put("brand", brand)
        o.put("category", category)
        o.put("searchQuery", searchQuery)
        o.put("aiTitle", aiTitle)
        o.put("aiDescription", aiDescription)
        val pl = JSONObject()
        platforms.forEach { (k, v) -> pl.put(k.name, v.toJson()) }
        o.put("platforms", pl)
        o.put("sold", sold)
        o.put("soldOn", soldOn?.name ?: "")
        o.put("soldAt", soldAt)
        o.put("soldPrice", soldPrice)
        o.put("quantity", quantity)
        o.put("soldCount", soldCount)
        o.put("tagName", tagName)
        o.put("cost", cost)
        o.put("box", box)
        o.put("barcode", barcode)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): Item {
            val ph = o.optJSONArray("photos")
            val photos = if (ph == null) emptyList() else (0 until ph.length()).map { ph.getString(it) }
            val map = mutableMapOf<Platform, PlatformListing>()
            val pl = o.optJSONObject("platforms")
            if (pl != null) {
                val keys = pl.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val p = runCatching { Platform.valueOf(k) }.getOrNull() ?: continue
                    map[p] = PlatformListing.fromJson(pl.getJSONObject(k))
                }
            }
            return Item(
                id = o.optString("id"),
                createdAt = o.optLong("createdAt"),
                photos = photos,
                title = o.optString("title"),
                description = o.optString("description"),
                price = o.optString("price"),
                condition = o.optString("condition"),
                brand = o.optString("brand"),
                category = o.optString("category"),
                searchQuery = o.optString("searchQuery"),
                aiTitle = o.optString("aiTitle"),
                aiDescription = o.optString("aiDescription"),
                platforms = map,
                sold = o.optBoolean("sold"),
                soldOn = runCatching { Platform.valueOf(o.optString("soldOn")) }.getOrNull(),
                soldAt = o.optLong("soldAt"),
                soldPrice = o.optString("soldPrice"),
                quantity = o.optInt("quantity", if (o.optBoolean("sold")) 0 else 1),
                soldCount = o.optInt("soldCount", if (o.optBoolean("sold")) 1 else 0),
                tagName = o.optString("tagName"),
                cost = o.optString("cost"),
                box = o.optString("box"),
                barcode = o.optString("barcode"),
            )
        }
    }
}

data class StyleExample(val itemId: String, val aiDraft: String, val title: String, val final: String)

class ApiException(message: String) : Exception(message)
