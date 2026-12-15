package shop.diasplits.lister

import android.content.Context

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
    )

    private fun matches(item: Item, k: Known): Boolean {
        if (item.barcode.isNotBlank()) return item.barcode.trimStart('0') == k.barcode.trimStart('0')
        val t = (item.title + " " + item.tagName).lowercase()
        return k.words.all { it in t } && k.anyOf.any { it in t }
    }

    fun apply(ctx: Context) {
        val s = Store.get(ctx)
        var n = 0
        for (item in s.items.value) {
            if (item.cost.isNotBlank()) continue
            val k = list.firstOrNull { matches(item, it) } ?: continue
            s.update(item.id) { it.copy(cost = "%.2f".format(k.costCents / 100.0), barcode = it.barcode.ifBlank { k.barcode }) }
            ActivityLog.add("info", "Filled in cost $${"%.2f".format(k.costCents / 100.0)} for ${item.title.take(50)} (${k.source})")
            n++
        }
    }
}
