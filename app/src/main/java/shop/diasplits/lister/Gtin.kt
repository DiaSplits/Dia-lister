package shop.diasplits.lister

import android.content.Context

/**
 * Sends each item's box barcode (JAN) to its diasplits.shop product, so Google Shopping can match it
 * (fewer "Not approved" / limited items in Merchant Center). Runs on each sale check: new items, items whose
 * barcode was added or changed, and a one-time pass over everything already on the site.
 */
object Gtin {
    private fun key(id: String) = "wix_gtin_$id"

    fun automatic(ctx: Context) {
        val s = Store.get(ctx)
        if (!Wix.configured(s)) return
        val todo = s.items.value.filter { item ->
            val l = item.listing(Platform.WIX)
            l.listingId.isNotBlank() && Wix.gtin(item.barcode) != null && s.str(key(item.id)) != Wix.gtin(item.barcode)
        }.take(40)
        if (todo.isEmpty()) return
        var ok = 0; var failed = 0
        for (item in todo) {
            val code = Wix.gtin(item.barcode) ?: continue
            runCatching { Wix.setIdentifiers(s, item.listing(Platform.WIX).listingId, code, item.brand) }
                .onSuccess { ok++; s.setStr(key(item.id), code) }
                .onFailure { failed++; if (failed <= 3) ActivityLog.add("error", "Wix barcode for ${item.title.take(40)}: ${it.message?.take(120)}") }
        }
        ActivityLog.add("info", "Google Shopping: added box barcodes (JAN) to $ok website product(s)" + (if (failed > 0) " · $failed failed" else ""))
    }
}
