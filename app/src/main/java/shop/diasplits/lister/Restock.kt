package shop.diasplits.lister

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * New stock of something you already list (from UNiTY or anywhere else): adds to the quantity,
 * averages the cost, puts it back on your website and in the POS, and flags marketplaces to relist.
 */
object Restock {
    suspend fun add(ctx: Context, itemId: String, units: Int, costEachCents: Long?): String {
        val store = Store.get(ctx)
        val before = store.get(itemId) ?: return "Listing not found."
        if (units <= 0) return "Nothing to add."
        val had = if (before.sold) 0 else before.quantity
        val newQty = had + units
        // Average cost: what's left at the old cost plus the new batch at its cost.
        val cost = when {
            costEachCents == null -> before.cost
            before.costCents == null || had == 0 -> "%.2f".format(costEachCents / 100.0)
            else -> "%.2f".format((before.costCents!! * had + costEachCents * units) / newQty / 100.0)
        }
        val wasSoldOut = before.sold
        val item = store.update(itemId) { cur ->
            var next = cur.copy(quantity = newQty, cost = cost, sold = false, soldOn = null, soldAt = 0)
            if (wasSoldOut) {
                // Marketplace listings came down when it sold out: mark them to post again.
                for (p in Platform.values().filter { it.isMarketplace }) {
                    val l = cur.listing(p)
                    if (l.state in setOf(ListingState.SOLD, ListingState.DELISTED, ListingState.NEEDS_DELIST))
                        next = next.withListing(p, l.copy(state = ListingState.SOLD, message = "Restocked — relist to sell here again"))
                }
            }
            next
        } ?: return "Listing not found."
        val notes = mutableListOf("Now ${newQty} in stock.")
        val wix = item.listing(Platform.WIX)
        if (Wix.configured(store) && wix.listingId.isNotBlank() && wix.state in setOf(ListingState.LISTED, ListingState.DELISTED, ListingState.SOLD)) {
            val ok = withContext(Dispatchers.IO) {
                runCatching { Wix.setQuantity(store, wix.listingId, newQty); if (wasSoldOut) Wix.show(store, wix.listingId) }.isSuccess
            }
            if (ok) {
                store.update(itemId) { it.withListing(Platform.WIX, it.listing(Platform.WIX).copy(state = ListingState.LISTED, message = "")) }
                notes += "Website updated."
            } else notes += "Couldn't update the website stock."
        }
        if (StripeSync.configured(store)) withContext(Dispatchers.IO) { runCatching { StripeSync.syncItem(store, store.get(itemId) ?: item) } }
        val depop = item.listing(Platform.DEPOP)
        if (!wasSoldOut && depop.state == ListingState.LISTED) notes += "Change the quantity on Depop to $newQty."
        if (wasSoldOut && item.needsRelist.isNotEmpty()) notes += "Relist on ${item.needsRelist.joinToString(" & ") { it.label }}."
        DiaWidget.refresh(ctx)
        return ("Restocked ${item.title.take(40)} +$units. " + notes.joinToString(" ")).also { ActivityLog.add("info", it) }
    }
}
