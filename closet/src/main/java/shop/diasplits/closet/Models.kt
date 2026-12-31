package shop.diasplits.closet

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Kind(val label: String) {
    OUTFIT("Main outfit"), WIG("Wig"), SHOES("Shoes"), PROP("Prop"), ACCESSORY("Accessory"), BASE("Tights & base layers"),
    MATERIAL("Fabric & materials"), MAKEUP("Makeup & contacts"), SHIPPING("Shipping & fees"), OTHER("Other"),
}

enum class How(val label: String) {
    BOUGHT("Bought new"), AGENT("Through an agent"), USED("Bought secondhand"), COMMISSION("Commissioned"), MADE("Made it"), GIFT("Gift"),
}

enum class Stage(val label: String) { TO_BUY("To buy"), ORDERED("Ordered"), SHIPPED("Shipped"), ARRIVED("Arrived"), REFUNDED("Refunded") }

/** Whether a purchase was found to be cosplay, for asking about new costumes. */
enum class Look { UNKNOWN, COSPLAY, OTHER }

enum class Status(val label: String) { PLANNING("Planning"), READY("Ready to wear"), REPAIR("Needs repair"), SELLING("Selling"), SOLD("Sold") }

val CONDITIONS = listOf("New", "Like new", "Good", "Fair", "Poor") // the same words DiaLister uses

/** One thing paid for: a wig, a fabric order, a parcel's shipping. Files are names inside the app's media folder. */
data class Purchase(
    val id: String = UUID.randomUUID().toString(),
    val costumeId: String = "",
    val name: String = "",
    val kind: Kind = Kind.OTHER,
    val how: How = How.BOUGHT,
    val stage: Stage = Stage.ORDERED,
    val store: String = "",
    val seller: String = "",
    val orderNo: String = "",
    val url: String = "",
    val date: Long = 0,
    val currency: String = "USD",
    /** Price of the whole line (all units), then this line's share of shipping and of tax, fees and discounts. */
    val price: Long = 0,
    val shipping: Long = 0,
    val fees: Long = 0,
    val qty: Int = 1,
    /** US dollars for one unit of [currency]; 0 = not known yet. */
    val rate: Double = 0.0,
    val tracking: String = "",
    val note: String = "",
    val photos: List<String> = emptyList(),
    val receipts: List<String> = emptyList(),
    /** Pictures of the listing's size chart, and the row for the size that was bought. */
    val charts: List<String> = emptyList(),
    val size: String = "",
    val measures: String = "",
    /** For a parcel's shipping: the pieces that travelled in it. The cost is shared between them. */
    val splitTo: List<String> = emptyList(),
    /** The name in the shop, kept so a renamed piece is still recognised when its order is read again. */
    val listed: String = "",
    /** What the reading made of it: is it cosplay, from what, and who could it be. */
    val look: Look = Look.UNKNOWN,
    val series: String = "",
    val character: String = "",
    val cast: List<String> = emptyList(),
    /** Something to check before trusting this entry. */
    val flag: String = "",
    val createdAt: Long = System.currentTimeMillis(),
) {
    val total: Long get() = price + shipping + fees
    val counts: Boolean get() = stage != Stage.TO_BUY && stage != Stage.REFUNDED

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("costumeId", costumeId).put("name", name).put("kind", kind.name).put("how", how.name).put("stage", stage.name)
        .put("store", store).put("seller", seller).put("orderNo", orderNo).put("url", url).put("date", date).put("currency", currency)
        .put("price", price).put("shipping", shipping).put("fees", fees).put("qty", qty).put("rate", rate).put("tracking", tracking)
        .put("note", note).put("photos", JSONArray(photos)).put("receipts", JSONArray(receipts)).put("splitTo", JSONArray(splitTo))
        .put("charts", JSONArray(charts)).put("size", size).put("measures", measures).put("flag", flag).put("createdAt", createdAt)
        .put("listed", listed).put("look", look.name).put("series", series).put("character", character).put("cast", JSONArray(cast))

    companion object {
        fun fromJson(o: JSONObject) = Purchase(
            id = o.getString("id"), costumeId = o.optString("costumeId"), name = o.optString("name"),
            kind = pick(o.optString("kind"), Kind.OTHER), how = pick(o.optString("how"), How.BOUGHT), stage = pick(o.optString("stage"), Stage.ORDERED),
            store = o.optString("store"), seller = o.optString("seller"), orderNo = o.optString("orderNo"), url = o.optString("url"),
            date = o.optLong("date"), currency = o.optString("currency", "USD"), price = o.optLong("price"), shipping = o.optLong("shipping"),
            fees = o.optLong("fees"), qty = o.optInt("qty", 1), rate = o.optDouble("rate", 0.0), tracking = o.optString("tracking"),
            note = o.optString("note"), photos = o.optJSONArray("photos").strings(), receipts = o.optJSONArray("receipts").strings(),
            charts = o.optJSONArray("charts").strings(), size = o.optString("size"), measures = o.optString("measures"),
            splitTo = o.optJSONArray("splitTo").strings(), flag = o.optString("flag"), createdAt = o.optLong("createdAt"),
            listed = o.optString("listed"), look = pick(o.optString("look"), Look.UNKNOWN), series = o.optString("series"), character = o.optString("character"), cast = o.optJSONArray("cast").strings(),
        )
    }
}

data class Costume(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val character: String = "",
    val series: String = "",
    val status: Status = Status.PLANNING,
    val size: String = "",
    val condition: String = "Good",
    /** Where it hangs: "Hall closet, bag 4". */
    val location: String = "",
    val worn: String = "",
    val notes: String = "",
    val photos: List<String> = emptyList(),
    val askPrice: Long = 0,
    val soldPrice: Long = 0,
    val soldOn: String = "",
    val soldAt: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
) {
    /** The code printed on the garment bag label. */
    val code: String get() = "CC-" + id.take(8).uppercase()

    /** Every typed word shows up somewhere: "lucy cyber" finds Lucy from Cyberpunk. */
    fun matches(q: String): Boolean = "$name $character $series $location $code".lowercase().let { t -> q.lowercase().split(" ").all { it in t } }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("character", character).put("series", series).put("status", status.name).put("size", size)
        .put("condition", condition).put("location", location).put("worn", worn).put("notes", notes).put("photos", JSONArray(photos))
        .put("askPrice", askPrice).put("soldPrice", soldPrice).put("soldOn", soldOn).put("soldAt", soldAt).put("createdAt", createdAt)

    companion object {
        fun fromJson(o: JSONObject) = Costume(
            id = o.getString("id"), name = o.optString("name"), character = o.optString("character"), series = o.optString("series"),
            status = pick(o.optString("status"), Status.PLANNING), size = o.optString("size"), condition = o.optString("condition"),
            location = o.optString("location"), worn = o.optString("worn"), notes = o.optString("notes"), photos = o.optJSONArray("photos").strings(),
            askPrice = o.optLong("askPrice"), soldPrice = o.optLong("soldPrice"), soldOn = o.optString("soldOn"), soldAt = o.optLong("soldAt"),
            createdAt = o.optLong("createdAt"),
        )
    }
}

data class Closet(
    val costumes: List<Costume> = emptyList(),
    val purchases: List<Purchase> = emptyList(),
    /** Imported orders marked "not cosplay", so they don't come back. */
    val dismissed: List<String> = emptyList(),
) {
    fun costume(id: String) = costumes.firstOrNull { it.id == id }
    fun purchase(id: String) = purchases.firstOrNull { it.id == id }
    fun pieces(costumeId: String) = purchases.filter { it.costumeId == costumeId }.sortedWith(compareBy({ it.kind.ordinal }, { it.date }))
    /** Imported or added, but not on a costume yet. A shared parcel is already dealt with, and things that aren't cosplay stay out of the way (under All). */
    val inbox: List<Purchase> get() = purchases.filter { it.costumeId.isBlank() && it.splitTo.isEmpty() && it.look != Look.OTHER }.sortedByDescending { it.date }

    fun put(c: Costume) = copy(costumes = if (costume(c.id) == null) listOf(c) + costumes else costumes.map { if (it.id == c.id) c else it })
    fun put(p: Purchase) = copy(purchases = if (purchase(p.id) == null) listOf(p) + purchases else purchases.map { if (it.id == p.id) p else it })
    fun dropPurchase(id: String) = copy(purchases = purchases.filter { it.id != id }.map { if (id in it.splitTo) it.copy(splitTo = it.splitTo - id) else it })
    /** Deleting a costume keeps its purchases (they go back to the unsorted list). */
    fun dropCostume(id: String) = copy(costumes = costumes.filter { it.id != id }, purchases = purchases.map { if (it.costumeId == id) it.copy(costumeId = "") else it })

    val files: Set<String> get() = (costumes.flatMap { it.photos } + purchases.flatMap { it.photos + it.receipts + it.charts }).toSet()

    fun toJson(): JSONObject = JSONObject().put("version", 1)
        .put("costumes", JSONArray().apply { costumes.forEach { put(it.toJson()) } })
        .put("purchases", JSONArray().apply { purchases.forEach { put(it.toJson()) } })
        .put("dismissed", JSONArray(dismissed))

    companion object {
        fun fromJson(o: JSONObject) = Closet(
            o.optJSONArray("costumes").objects().map { Costume.fromJson(it) },
            o.optJSONArray("purchases").objects().map { Purchase.fromJson(it) },
            o.optJSONArray("dismissed").strings(),
        )
    }
}

inline fun <reified T : Enum<T>> pick(s: String, def: T): T = enumValues<T>().firstOrNull { it.name == s } ?: def
fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** What everything really cost, in US cents. */
object Costs {
    /** [missing] = part of the cost is in a currency with no exchange rate yet, so [cents] is too low. */
    data class Cost(val cents: Long, val missing: Boolean = false) {
        operator fun plus(o: Cost) = Cost(cents + o.cents, missing || o.missing)
    }

    /** One purchase by itself. Null when it needs an exchange rate. */
    fun own(p: Purchase): Long? = when {
        !p.counts || p.total == 0L -> 0L
        p.currency == "USD" -> p.total
        p.rate > 0 -> Math.round(p.total * p.rate)
        else -> null
    }

    /** Every purchase's cost with its share of split parcels. A split parcel itself counts as 0, so nothing is counted twice. */
    fun landed(c: Closet): Map<String, Cost> {
        val byId = c.purchases.associateBy { it.id }
        fun targets(p: Purchase) = p.splitTo.mapNotNull { byId[it] }.filter { it.counts && it.id != p.id && it.splitTo.isEmpty() }
        val out = HashMap<String, Cost>()
        for (p in c.purchases) {
            if (targets(p).isNotEmpty()) out[p.id] = Cost(0)
            else out[p.id] = own(p).let { Cost(it ?: 0L, it == null) }
        }
        for (p in c.purchases) {
            val t = targets(p)
            if (t.isEmpty()) continue
            val total = own(p)
            if (total == null) t.forEach { out[it.id] = out.getValue(it.id).copy(missing = true) }
            else {
                val shares = Money.split(total, t.map { own(it) ?: 0L })
                t.forEachIndexed { i, x -> out[x.id] = out.getValue(x.id) + Cost(shares[i]) }
            }
        }
        return out
    }

    fun of(c: Closet, costumeId: String, landed: Map<String, Cost> = landed(c)): Cost =
        c.purchases.filter { it.costumeId == costumeId }.fold(Cost(0)) { a, p -> a + (landed[p.id] ?: Cost(0)) }

    fun byKind(c: Closet, costumeId: String, landed: Map<String, Cost> = landed(c)): List<Pair<Kind, Long>> =
        c.purchases.filter { it.costumeId == costumeId }.groupBy { it.kind }
            .map { (k, l) -> k to l.sumOf { landed[it.id]?.cents ?: 0L } }.filter { it.second != 0L }.sortedByDescending { it.second }
}
