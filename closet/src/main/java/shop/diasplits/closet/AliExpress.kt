package shop.diasplits.closet

/**
 * Reads AliExpress order emails on the phone: no AI, so nothing about the order or the address on it is sent anywhere.
 * Each item in them sits in cells named EDM-ORDER-LOGISTICS-*.
 */
object AliExpress {
    private const val CELL = "EDM-ORDER-LOGISTICS-"
    /** What an email is about. [drafts] can be empty: a delivery update only says that the order moved. */
    data class Read(val orderNo: String, val stage: Stage, val drafts: List<Orders.Draft>)

    fun isFrom(sender: String) = Regex("@([\\w-]+\\.)*aliexpress\\.com(?![\\w.-])", RegexOption.IGNORE_CASE).containsMatchIn(sender)

    /** From the subject, e.g. "Order 82…: collected by the carrier". Null when it's about something else. */
    fun stage(subject: String): Stage? {
        val s = subject.lowercase()
        fun has(r: String) = Regex(r).containsMatchIn(s)
        return when {
            has("refund|cancel|clos(ed|ing)|dispute|return|awaiting payment|unpaid|payment (failed|reminder|pending)|pay now|review|feedback") -> null
            has("out for delivery|ready for (pick ?up|collection)|to be delivered|will be delivered|delivery (update|attempt|scheduled)|arriv(ed|ing) (in|at)|shipped|collected|dispatched|in transit|on (its|the) way|customs|departed|left ") -> Stage.SHIPPED
            has("deliver(ed|y complete)|received|completed|finished") -> Stage.ARRIVED
            has("confirmed|placed|paid|payment (received|success)|getting your order ready") -> Stage.ORDERED
            else -> null
        }
    }

    /** The order an email is about. Parcel numbers have letters in them, so tracking emails give null. */
    fun orderIn(subject: String): String? = Regex("(?<![\\p{L}\\d])\\d{14,20}(?![\\p{L}\\d])").find(subject)?.value
    fun cancelled(subject: String) = Regex("cancell?ed|order closed", RegexOption.IGNORE_CASE).containsMatchIn(subject)
    /** The kinds that list the pieces. */
    fun details(subject: String) = stage(subject) == Stage.ORDERED || (stage(subject) == Stage.SHIPPED && Regex("order shipped", RegexOption.IGNORE_CASE).containsMatchIn(subject))

    private fun clean(html: String) = html.replace(Regex("(?s)<[^>]*>"), " ").replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()
    private fun cell(html: String, name: String) = Regex("(?s)class=\"[^\"]*$CELL$name\"[^>]*>(.*?)</td>").findAll(html).map { clean(it.groupValues[1]) }

    /** Null when the email isn't laid out like an order, so something else can have a go at it. */
    fun read(subject: String, html: String, received: Long): Read? {
        val stage = stage(subject) ?: return null
        val order = Regex("(?<!\\d)\\d{14,20}(?!\\d)").find(subject)?.value ?: Regex("orderId=(\\d{14,20})").find(html)?.groupValues?.get(1) ?: return null
        val parts = html.split(Regex("class=\"[^\"]*${CELL}product-name\"[^>]*>"))
        val totals = cell(html, "price").toList()
        // Two totals would be two orders in one email, and any other currency needs a closer look.
        if (totals.size > 1 || totals.any { !Regex("(US ?)?\\$ ?[\\d.,]+").matches(it) }) return null
        val total = totals.firstOrNull()?.let { Money.parse(it) }
        val items = parts.drop(1).mapIndexedNotNull { i, x ->
            val name = clean(x.substringBefore("</td>")); if (name.isBlank()) return@mapIndexedNotNull null
            val sku = Regex("(?s)class=\"${CELL}sku\"[^>]*>(.*?)</td>").find(x)?.let { clean(it.groupValues[1]) }.orEmpty()
            val qty = cell(x, "number").firstOrNull()?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() } ?: 1
            val image = Regex("(?s)<img\\b[^>]*?\\bsrc=\"(https?://[^\"]+)\"").findAll(parts[i]).lastOrNull()?.groupValues?.get(1)?.replace("&amp;", "&").orEmpty()
            org.json.JSONObject().put("name", name).put("variant", sku).put("qty", qty).put("line_total", org.json.JSONObject.NULL).put("kind", kind("$name $sku").name) to image
        }
        if (items.isEmpty()) return if (stage == Stage.ORDERED) null else Read(order, stage, emptyList())
        val o = org.json.JSONObject().put("store", "AliExpress").put("order_no", order).put("currency", "USD").put("status", stage.name.lowercase()).put("shipping", 0)
            .put("total", total?.let { Money.plain(it) } ?: org.json.JSONObject.NULL).put("items", org.json.JSONArray(items.map { it.first }))
        val url = "https://www.aliexpress.com/p/order/detail.html?orderId=$order"
        val drafts = Orders.parse(org.json.JSONObject().put("orders", org.json.JSONArray().put(o)).toString()).mapIndexed { i, d -> Orders.Draft(d.purchase.copy(date = received, url = url), items.getOrNull(i)?.second.orEmpty()) }
        return Read(order, stage, drafts)
    }

    private fun kind(t: String): Kind {
        fun has(r: String) = Regex("\\b($r)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)
        return when {
            has("costumes?|cosplay suit|uniforms?|dress|outfits?|jumpsuit|kimono|full set") -> Kind.OUTFIT
            has("wigs?") -> Kind.WIG
            has("shoes|boots?|heels|sneakers") -> Kind.SHOES
            has("props?|swords?|staff|wand|weapon") -> Kind.PROP
            has("contact lens(es)?|makeup|eyelash(es)?") -> Kind.MAKEUP
            has("tights|stockings|bodysuit|pantyhose") -> Kind.BASE
            has("fabric|zippers?|eva foam|thread") -> Kind.MATERIAL
            has("ears|gloves|necklace|earrings?|choker|headwear|hairpin|belt|headband|socks") -> Kind.ACCESSORY
            else -> Kind.OTHER
        }
    }

    /** For the AI, when it's needed: without the address and the "You may also like" ads. */
    fun trim(text: String): String = text.lines().let { l -> l.indexOfFirst { Regex("ship(ping)? (to|address)|deliver(y|s)? (to|address)|you may also like", RegexOption.IGNORE_CASE).matches(it.trim().trimEnd(':')) }.let { if (it > 0) l.take(it) else l } }.joinToString("\n")
}
