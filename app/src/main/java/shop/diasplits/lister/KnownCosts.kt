package shop.diasplits.lister

import android.content.Context
import org.json.JSONObject

/**
 * What you paid per item for stock from invoices you've sent me, with shipping and tariff split in.
 * Any listing that matches (by barcode, or by name) and has no cost yet gets it filled in when the app opens.
 */
object KnownCosts {
    data class Known(val barcode: String, val words: List<String>, val anyOf: List<String>, val costCents: Long, val source: String)

    // UNiTY invoices 000000321-4, 000000370-3, 000000385-1 (June 2025): 112 items, $1,720.50 of goods.
    // Shipping $90.91 split evenly (about $0.81 each); tariff $230.68 split by price (about 13.4%).
    private val list = listOf(
        Known("4582782366834", listOf("sonico"), listOf("winter memory", "trio-try-it", "trio try it"), 1896, "UNiTY Jun 2025"),
        Known("4582733438108", listOf("alice"), listOf("yumemirize"), 1612, "UNiTY Jun 2025"),
        Known("4582782364847", listOf("korone"), listOf("puppet"), 1782, "UNiTY Jun 2025"),
        Known("4582782364960", listOf("botan"), listOf("lying", "big plush"), 1782, "UNiTY Jun 2025"),
        Known("4582782368364", listOf("choco"), listOf("lying", "big plush"), 1782, "UNiTY Jun 2025"),
        Known("4582782368371", listOf("marine"), listOf("lying", "big plush"), 1782, "UNiTY Jun 2025"),
        // UNiTY 000000321-2 (Jan 2025): shipping $17.83 over 24 figures, no tariff.
        Known("4582782364359", listOf("sonico"), listOf("china dress"), 1674, "UNiTY Jan 2025"),
        // UNiTY 000000321-3, 000000370-2, 000000371-1 (Apr 2025): 119 items, $1,516.12 of goods,
        // shipping $89.15 split evenly (about $0.75 each), tariff $202.39 split by price (about 13.3%).
        Known("4582733438870", listOf("anis"), listOf("yumemirize"), 1605, "UNiTY Apr 2025"),
        Known("4582782366193", listOf("sonico"), listOf("summer memor", "noodle stopper"), 1707, "UNiTY Apr 2025"),
        Known("4573600140019", listOf("dorothy"), listOf("cup noodle", "noodle holder"), 2693, "UNiTY Apr 2025"),
        Known("4573600140026", listOf("modernia"), listOf("cup noodle", "noodle holder"), 2693, "UNiTY Apr 2025"),
        Known("4582733440194", listOf("miku"), listOf("fuwa petit", "attaching plush"), 1408, "UNiTY Apr 2025"),
        Known("4570194376909", listOf("nikke"), listOf("rich box"), 517, "UNiTY Apr 2025"),
        Known("4582733435480", listOf("aqua"), listOf("perching", "uniform pm"), 1533, "UNiTY Apr 2025"),
        Known("4582733435473", listOf("ruby"), listOf("perching", "uniform pm"), 1533, "UNiTY Apr 2025"),
        Known("840342403059", listOf("albedo"), listOf("cow", "desktop cute"), 1435, "UNiTY Apr 2025"),
        // NITRO Online Store order (Dec 2026): 15 stands, ¥20,460 + ¥5,400 shipping = ¥25,860, paid $167.56
        // by PayPal (1 USD = 154.331 JPY), plus $47.09 UPS import fees/tariff on delivery = $214.65, so $14.31 each.
        Known("", listOf("pochaco", "acrylic"), listOf("waitress"), 1431, "NITRO Dec 2026 + UPS tariff"),
        Known("", listOf("pochaco", "acrylic"), listOf("plump bikini", "bikini"), 1431, "NITRO Dec 2026 + UPS tariff"),
        Known("", listOf("pochaco", "acrylic"), listOf("gal ver", "gal ", "tapioca"), 1431, "NITRO Dec 2026 + UPS tariff"),
    )

    /** What the maker says about stock you've bought (so a listing can be written before it arrives). */
    fun productFacts(): String = """
        Stock the seller has bought (use these exact names and specs if the photos show one of them; preorder/arriving soon is fine to mention only if the seller says so):
        - SUPER POCHACO Acrylic Stand Waitress Ver. — maker NITRO ORIGIN (SUPER SONICO series, NITRO PLUS). 2024 Valentine's illustration by Tsujisanta: Pochaco as a waitress in a pastel yellow maid-style dress, carrying a dessert tray. Released Aug 30, 2024. Before assembly about 100 x 150 x 3 mm; stand about 65 x 134 x 3 mm; base 35 x 35 x 3 mm. Acrylic cutout included. Official, new.
        - SUPER POCHACO Acrylic Stand Plump Bikini Ver. — maker NITRO ORIGIN. Tsujisanta's illustration for SUPER POCHACO's 2019 birthday: Pochaco in a striped bikini with an orange cropped hoodie, glasses and white thigh-highs. Released Jul 18, 2025. Before assembly about 100 x 150 x 3 mm; stand about 50 x 131 x 3 mm; base 35 x 35 x 3 mm. Acrylic board cutout included. Official, new.
        - SUPER POCHACO Acrylic Stand Gal Ver. — maker NITRO ORIGIN. The "Tapioca Challenge" gal-style Pochaco by Tsujisanta (first shared on X): tanned, squatting with a bubble tea, pink tank top and denim shorts. Released Jul 18, 2025. Before assembly about 100 x 150 x 3 mm; stand about 78 x 103 x 3 mm; base 68 x 23 x 3 mm. Acrylic board cutout included. Official, new.
    """.trimIndent()

    // Buyee W2610094067 (Oct 2026): Madoka Magica movie prize figures, set of 24 (BANPRESTO).
    // ¥55,732 with shipping, fees and customs, about $14.20 each. Matched by name: every character has its own barcode.
    private const val MADOKA_CENTS = 1420L
    private val NOT_FIGURE = Regex("keychain|key chain|acrylic|plush|badge|pin\\b|button|sticker|card|clear file|strap|charm|rubber|towel|poster")
    private fun isMadokaFigure(item: Item): Boolean {
        val t = (item.title + " " + item.tagName + " " + item.category).lowercase()
        return "madoka" in t && !NOT_FIGURE.containsMatchIn(t)
    }

    /** Once: sets $14.20 on every Madoka figure, replacing whatever was there. */
    private fun madokaOnce(s: Store): Int {
        if (s.long("madoka_cost_1420", 0) != 0L) return 0
        s.setLong("madoka_cost_1420", System.currentTimeMillis())
        var n = 0
        for (item in s.items.value.filter { isMadokaFigure(it) && it.costCents != MADOKA_CENTS }) {
            s.update(item.id) { it.copy(cost = "14.20") }
            n++
        }
        if (n > 0) ActivityLog.add("info", "Set what you paid to $14.20 on $n Madoka figure listing(s) (Buyee W2610094067)")
        return n
    }

    /** Costs learned from invoices read later (newest wins): barcode → (cents, source). */
    private fun learned(s: Store): Map<String, Pair<Long, String>> = runCatching {
        val o = JSONObject(s.str("known_costs"))
        o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { it.optLong("c") to it.optString("src") } }
    }.getOrDefault(emptyMap())

    /**
     * Works out what each item on an invoice cost you: shipping split evenly over every item,
     * tariff split by price. Remembers it by barcode and fills in matching listings.
     */
    fun learn(ctx: Context, lines: List<Unity.InvLine>, tariffCents: Long, shippingCents: Long, source: String): Int {
        val s = Store.get(ctx)
        val units = lines.sumOf { it.qty }.coerceAtLeast(1)
        val value = lines.sumOf { it.priceCents * it.qty }.coerceAtLeast(1)
        val o = runCatching { JSONObject(s.str("known_costs")) }.getOrDefault(JSONObject())
        for (l in lines) {
            if (l.sku.isBlank() || l.priceCents <= 0) continue
            val c = l.priceCents + shippingCents / units.toDouble() + tariffCents * l.priceCents / value.toDouble()
            o.put(l.sku.trimStart('0'), JSONObject().put("c", Math.round(c)).put("src", source))
        }
        s.setStr("known_costs", o.toString())
        return apply(ctx)
    }

    private fun matchesBarcode(item: Item, code: String) = item.barcode.isNotBlank() && item.barcode.trimStart('0') == code.trimStart('0')

    private fun matches(item: Item, k: Known): Boolean {
        if (item.barcode.isNotBlank() && k.barcode.isNotBlank()) return item.barcode.trimStart('0') == k.barcode.trimStart('0')
        val t = (item.title + " " + item.tagName).lowercase()
        return k.words.all { it in t } && k.anyOf.any { it in t }
    }

    // UNiTY Dec 21, 2026 invoices (orders 2707, 2711, 2780, 2838, 2839, 3227, 4753 + tariff B-1001872): picked up, so
    // no shipping. The invoice email was read as $153.16 shipping; the real total is $3,296.00 + $140.56 tariff.
    private val DEC21_PRICES = mapOf(
        "4573628560967" to 610L, "4571623515111" to 1350L, "4571623515142" to 1350L, "4573628565054" to 980L,
        "4570194446787" to 1540L, "4573628563074" to 1070L, "4573628563081" to 1070L, "4550451387299" to 330L,
        "4550451387305" to 580L, "4570194421555" to 780L, "4570194421562" to 780L, "4570194421579" to 780L,
        "4570194421586" to 780L, "4570194421593" to 780L,
    )
    private fun dec21Once(ctx: Context): Int {
        val s = Store.get(ctx)
        if (s.long("fix_unity_1221_noship", 0) != 0L) return 0
        s.setLong("fix_unity_1221_noship", System.currentTimeMillis())
        val goods = 329_600L; val tariff = 14_056L
        val o = runCatching { JSONObject(s.str("known_costs")) }.getOrDefault(JSONObject())
        var n = 0
        for ((sku, price) in DEC21_PRICES) {
            val key = sku.trimStart('0')
            val old = o.optJSONObject(key)?.optLong("c", -1L) ?: -1L
            val now = Math.round(price + tariff * price / goods.toDouble())
            o.put(key, JSONObject().put("c", now).put("src", "UNiTY Dec 21, 2026 (picked up)"))
            // Listings that got the old (with-shipping) cost, or none yet.
            for (item in s.items.value.filter { matchesBarcode(it, key) }) {
                val had = item.cost.toDoubleOrNull()?.let { Math.round(it * 100) }
                if (item.cost.isBlank() || (old > 0 && had == old)) {
                    s.update(item.id) { it.copy(cost = "%.2f".format(now / 100.0)) }; n++
                }
            }
        }
        s.setStr("known_costs", o.toString())
        // The invoice on On the way: no shipping, and each item's landed cost without it.
        runCatching {
            val ss = SupplyStore.get(ctx)
            ss.shipments.value.filter { it.tariffCents == tariff && it.shippingCents > 0 }.forEach { sh ->
                ss.addShipment(sh.copy(shippingCents = 0))
                val lines = ss.lines.value.filter { it.shipment == sh.id }
                val value = lines.sumOf { it.unitCents * it.arrivedQty.coerceAtLeast(1) }.coerceAtLeast(1)
                lines.forEach { l -> ss.update(l.key) { it.copy(landedCents = l.unitCents + tariff * l.unitCents / value) } }
            }
        }
        ActivityLog.add("info", "UNiTY Dec 21 invoice: removed the \$153.16 shipping (you're picking it up). Total \$3,436.56. Updated cost on $n listing(s).")
        return n
    }

    /** Once: Pochaco stands already listed at $11.17 get the $3.14 UPS tariff share added ($14.31). */
    private fun pochacoTariffOnce(s: Store): Int {
        if (s.long("fix_pochaco_tariff", 0) != 0L) return 0
        s.setLong("fix_pochaco_tariff", System.currentTimeMillis())
        var n = 0
        for (item in s.items.value) {
            val t = (item.title + " " + item.tagName).lowercase()
            if ("pochaco" in t && "acrylic" in t && (item.cost.isBlank() || item.cost == "11.17")) {
                s.update(item.id) { it.copy(cost = "14.31") }; n++
            }
        }
        if (n > 0) ActivityLog.add("info", "Added the \$47.09 UPS tariff to $n SUPER POCHACO stand listing(s): now \$14.31 each")
        return n
    }

    /** Fills in "What I paid" on listings that don't have it yet. Returns how many it filled. */
    fun apply(ctx: Context): Int {
        val s = Store.get(ctx)
        runCatching { pochacoTariffOnce(s) }
        runCatching { dec21Once(ctx) }
        val learnedCosts = learned(s)
        var n = madokaOnce(s)
        for (item in s.items.value) {
            if (item.cost.isNotBlank()) continue
            if (isMadokaFigure(item)) { // new Madoka listings from the same set
                s.update(item.id) { it.copy(cost = "14.20") }
                ActivityLog.add("info", "Filled in cost $14.20 for ${item.title.take(50)} (Buyee W2610094067)")
                n++; continue
            }
            val fromInvoice = learnedCosts.entries.firstOrNull { matchesBarcode(item, it.key) }
            if (fromInvoice != null) {
                val c = fromInvoice.value.first
                s.update(item.id) { it.copy(cost = "%.2f".format(c / 100.0)) }
                ActivityLog.add("info", "Filled in cost $${"%.2f".format(c / 100.0)} for ${item.title.take(50)} (${fromInvoice.value.second})")
                n++; continue
            }
            val k = list.firstOrNull { matches(item, it) } ?: continue
            s.update(item.id) { it.copy(cost = "%.2f".format(k.costCents / 100.0), barcode = it.barcode.ifBlank { k.barcode }) }
            ActivityLog.add("info", "Filled in cost $${"%.2f".format(k.costCents / 100.0)} for ${item.title.take(50)} (${k.source})")
            n++
        }
        return n
    }
}
