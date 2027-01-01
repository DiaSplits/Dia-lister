package shop.diasplits.lister

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.webkit.WebSettings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val store = Store.get(this)
        runCatching {
            val ua = WebSettings.getDefaultUserAgent(this).replace("; wv", "")
            Http.userAgent = ua
            store.setStr(K.USER_AGENT, ua)
        }
        Notifier.createChannel(this)
        SyncWorker.schedule(this)
    }
}

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ua = Store.get(applicationContext).str(K.USER_AGENT)
        if (ua.isNotBlank()) Http.userAgent = ua
        // Quiet overnight (midnight–7 AM) to save battery and data. Instant checks still work.
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        if (hour < 7) return Result.success()
        return try {
            SyncEngine.run(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(2, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("hourly-sync", ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}

object SyncEngine {
    private val mutex = Mutex()

    /** Checks every platform for sales, then delists sold items everywhere else. */
    /** [quick]: return as soon as sales are checked; reminders, Discord, backups and UNiTY finish in the background. */
    suspend fun run(ctx: Context, quick: Boolean = false): String = mutex.withLock { runInner(ctx, quick) }

    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    private class SaleEvent(val itemId: String, val platform: Platform?, val units: Int)

    /** Remembers a sale you marked by scanning, so the matching POS payment isn't counted again. */
    fun notePendingInPerson(store: Store, itemId: String) {
        val o = runCatching { org.json.JSONObject(store.str(K.MANUAL_PENDING)) }.getOrDefault(org.json.JSONObject())
        val a = o.optJSONArray(itemId) ?: org.json.JSONArray()
        a.put(System.currentTimeMillis())
        o.put(itemId, a)
        store.setStr(K.MANUAL_PENDING, o.toString())
    }

    /** True (and uses it up) if a scanner sale for this item from the last 12 hours is waiting to be matched. */
    private fun consumePending(store: Store, itemId: String): Boolean {
        val o = runCatching { org.json.JSONObject(store.str(K.MANUAL_PENDING)) }.getOrDefault(org.json.JSONObject())
        val a = o.optJSONArray(itemId) ?: return false
        val cutoff = System.currentTimeMillis() - 12L * 3600_000
        val keep = (0 until a.length()).map { a.getLong(it) }.filter { it > cutoff }.toMutableList()
        val hit = keep.isNotEmpty()
        if (hit) keep.removeAt(0)
        if (keep.isEmpty()) o.remove(itemId) else o.put(itemId, org.json.JSONArray(keep))
        store.setStr(K.MANUAL_PENDING, o.toString())
        return hit
    }

    private suspend fun runInner(ctx: Context, quick: Boolean = false): String {
        val store = Store.get(ctx)
        val log = mutableListOf<String>()
        catchUpOffline(ctx, log)
        // Depop listings with a quantity stay live: clear old "relist on Depop" prompts.
        store.items.value.filter { !it.sold && it.quantity > 0 && it.listing(Platform.DEPOP).state == ListingState.SOLD && it.listing(Platform.DEPOP).let { l -> l.url.isNotBlank() || l.listingId.isNotBlank() } }
            .forEach { i -> store.update(i.id) { it.withListing(Platform.DEPOP, it.listing(Platform.DEPOP).copy(state = ListingState.LISTED, message = "")) } }
        withContext(Dispatchers.IO) { runCatching { Offline.flushDiscord(ctx) } }
        val active = store.items.value.filter { !it.sold }
        val events = mutableListOf<SaleEvent>()
        val now = System.currentTimeMillis()

        // 1. Website orders (official API — exact, counts units).
        if (Wix.configured(store) && active.any { it.listing(Platform.WIX).state == ListingState.LISTED }) {
            try {
                val since = store.long(K.LAST_WIX_CHECK, now - 3L * 24 * 3600_000) - 2L * 3600_000
                val lines = withContext(Dispatchers.IO) { Wix.orderLinesSince(store, since) }
                val seen = store.str(K.WIX_SEEN_ORDERS).split(",").filter { it.isNotBlank() }.toMutableList()
                val byProduct = active.associateBy { it.listing(Platform.WIX).listingId }
                for (line in lines) {
                    val key = "${line.orderId}:${line.productId}"
                    if (key in seen) continue
                    val item = byProduct[line.productId]
                    if (item != null && item.listing(Platform.WIX).state == ListingState.LISTED) {
                        events += SaleEvent(item.id, Platform.WIX, line.quantity)
                    }
                    seen += key
                }
                store.setStr(K.WIX_SEEN_ORDERS, seen.takeLast(300).joinToString(","))
                store.setLong(K.LAST_WIX_CHECK, now)
            } catch (e: Exception) {
                log += "Shop check failed: ${e.message}"
                ActivityLog.add("error", "Website orders check failed: ${e.message}")
            }
        }

        // 2a. Vinted: read your whole wardrobe at once. Also links up listings the app didn't get a link for
        //     (e.g. drafts you finished in the Vinted app).
        var vintedDone = false
        val vintedActive = active.filter { it.listing(Platform.VINTED).state in setOf(ListingState.LISTED, ListingState.POSTING, ListingState.ERROR) }
        if (vintedActive.isNotEmpty() && store.bool(K.connected(Platform.VINTED), false)) {
            val wardrobe = runCatching { Marketplaces.vintedWardrobe(ctx) }.getOrNull()
            if (wardrobe == null) ActivityLog.add("error", "Couldn't read your Vinted closet (logged out of Vinted in the app?). Checked listing by listing instead.")
            if (wardrobe != null) {
                vintedDone = true
                var linked = 0
                for (item in vintedActive) {
                    val l = item.listing(Platform.VINTED)
                    val id = l.listingId.ifBlank { Marketplaces.parseListing(Platform.VINTED, l.url).orEmpty() }
                    val w = (if (id.isNotBlank()) wardrobe.firstOrNull { it.id == id } else null) ?: Marketplaces.matchVinted(item, wardrobe)
                    if (w == null) continue
                    if (id != w.id || l.state != ListingState.LISTED) {
                        store.update(item.id) {
                            it.withListing(Platform.VINTED, l.copy(state = ListingState.LISTED, listingId = w.id, url = w.url.ifBlank { l.url }, message = ""))
                        }
                        linked++
                    }
                    val undoneKey = "undone_vinted_" + w.id
                    if (w.sold) {
                        if (now - store.long("undo_${item.id}_VINTED", 0) < 3L * 24 * 3600_000) store.setLong(undoneKey, now)
                        events += SaleEvent(item.id, Platform.VINTED, 1)
                    } else if (store.long(undoneKey, 0) > 0) store.setLong(undoneKey, 0) // live again: a later sale counts
                }
                if (linked > 0) log += "Linked $linked Vinted listing(s)."
            }
        }

        // 2b. Mercari: read your sold lists once instead of opening every listing.
        var mercariDone = false
        val mercariActive = active.filter { it.listing(Platform.MERCARI).let { l -> l.state == ListingState.LISTED && (l.url.isNotBlank() || l.listingId.isNotBlank()) } }
        if (mercariActive.isNotEmpty() && store.bool(K.connected(Platform.MERCARI), false)) {
            val soldIds = runCatching { Marketplaces.mercariSoldIds(ctx) }.getOrNull()
            if (soldIds == null) ActivityLog.add("error", "Couldn't read your Mercari sold pages (logged out of Mercari in the app?). Checked listing by listing instead.")
            if (soldIds != null) {
                mercariDone = true
                for (item in mercariActive) {
                    val l = item.listing(Platform.MERCARI)
                    val id = l.listingId.ifBlank { Marketplaces.parseListing(Platform.MERCARI, l.url).orEmpty() }
                    if (id.isNotBlank() && id in soldIds) events += SaleEvent(item.id, Platform.MERCARI, 1)
                }
            }
        }

        // (Depop's Sold items page isn't used to mark sales: it marked unsold listings by mistake.)
        val depopDone = mutableSetOf<String>()

        // 2. Other marketplace listings, a few at a time. Each listing there is one unit (Depop: see below).
        var unknown = 0
        val unreadable = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val jobs = active.flatMap { item ->
            listOf(Platform.MERCARI, Platform.DEPOP, Platform.VINTED).mapNotNull { p ->
                if (p == Platform.VINTED && vintedDone) return@mapNotNull null
                if (p == Platform.MERCARI && mercariDone) return@mapNotNull null
                if (p == Platform.DEPOP && item.id in depopDone) return@mapNotNull null
                val l = item.listing(p)
                if (l.state != ListingState.LISTED || (l.url.isBlank() && l.listingId.isBlank())) null else Triple(item, p, l)
            }
        }
        val gate = Semaphore(4)
        val results: List<Triple<Item, Platform, SoldCheck>> = coroutineScope {
            jobs.map { (item, p, l) ->
                async {
                    gate.acquire()
                    try { Triple(item, p, try { Marketplaces.checkSold(ctx, p, l) } catch (e: Exception) { SoldCheck.UNKNOWN }) }
                    finally { gate.release() }
                }
            }.map { it.await() }
        }
        // Depop: a listing can look sold while an accepted offer is still unpaid. Only what's on your
        // Selling hub → Sold items page counts; anything else waits for the next check.
        var soldPage: Marketplaces.DepopSoldPage? = null
        var soldPageTried = false
        suspend fun loadSoldPage() {
            if (!soldPageTried) { soldPageTried = true; soldPage = runCatching { Marketplaces.depopSoldPage(ctx) }.getOrNull()
                if (soldPage == null) ActivityLog.add("check", "Couldn't read your Depop Sold items page — Depop sales will be confirmed next check")
                else ActivityLog.add("check", "Depop Sold items page: ${soldPage!!.summary}") }
        }
        suspend fun onDepopSoldPage(item: Item): Boolean { loadSoldPage(); return soldPage?.has(item) == true }
        // Depop sends no "on its way" alert: the Sold items page shows "Shipped" under each buyer instead.
        runCatching {
            val openDepop = Shipping.open(store).filter { it.platform == "Depop" && it.buyer.contains("@") }
            if (openDepop.isNotEmpty()) {
                loadSoldPage()
                val page = soldPage
                if (page != null) {
                    val done = page.shippedTo()
                    val waiting = page.waitingFor()
                    fun handleOf(t: ShipTask) = Regex("@([A-Za-z0-9_.\\-]+)").find(t.buyer)?.groupValues?.get(1)?.lowercase()?.trimEnd('.')
                    val marked = openDepop.filter { handleOf(it) in done }
                    marked.forEach { Transit.markShipped(ctx, it, "Depop Sold page says Shipped") }
                    val notOnPage = openDepop.mapNotNull { handleOf(it) }.filter { it !in done && it !in waiting }.distinct()
                    ActivityLog.add("check", "Depop Sold page (${page.tabSummary}): shipped ${done.size} buyer(s), waiting ${waiting.size}" +
                        (if (marked.isNotEmpty()) " · marked shipped: " + marked.mapNotNull { handleOf(it) }.distinct().joinToString { "@$it" } else "") +
                        (if (notOnPage.isNotEmpty()) " · not found on page: " + notOnPage.joinToString { "@$it" } else ""))
                    // Show what Depop's card says for each package still waiting here, so a wrong read is easy to spot.
                    openDepop.filter { it !in marked }.mapNotNull { handleOf(it) }.distinct().take(4).forEach { h ->
                        page.blockFor(h)?.let { ActivityLog.add("check", "Depop card for @$h: " + it.take(300)) }
                    }
                    if (page.rowsByBuyer().isEmpty() && page.rows > 0)
                        ActivityLog.add("check", "Depop Sold page rows (couldn't read status): " + page.blocks.take(3).joinToString(" | ").ifBlank { page.text.take(300).replace("\n", " / ") })
                }
            }
        }
        for ((item, p, r) in results) {
            if (true) {
                val l = item.listing(p)
                if (r == SoldCheck.UNKNOWN) { unknown++; unreadable += "${item.title.take(30)} (${p.label})"; ActivityLog.add("check", "Couldn't read ${p.label} listing for ${item.title.take(50)}") }
                if (p == Platform.DEPOP) {
                    // Depop listings can have a quantity: each drop in Depop's count is a sale there.
                    val key = "depop_qty_" + item.id
                    val now = Marketplaces.depopQtyById.remove(l.listingId.ifBlank { Marketplaces.parseListing(p, l.url).orEmpty() })
                    val before = store.long(key, -1L).toInt()
                    val looksSold = r == SoldCheck.SOLD || (now != null && before > now)
                    if (looksSold && !onDepopSoldPage(item)) {
                        ActivityLog.add("check", "Depop: ${item.title.take(40)} looks sold but isn't on your Sold items page yet (unpaid offer?) — not counted")
                        continue
                    }
                    if (r == SoldCheck.SOLD) {
                        events += SaleEvent(item.id, p, if (before > 0) before else 1)
                        store.setLong(key, 0)
                    } else if (now != null) {
                        if (before > now) events += SaleEvent(item.id, p, before - now)
                        store.setLong(key, now.toLong())
                    }
                    continue
                }
                if (r == SoldCheck.SOLD) events += SaleEvent(item.id, p, 1)
            }
        }

        // 3. In-person sales rung up in your Stripe POS app.
        if (StripeSync.configured(store)) {
            try {
                val since = store.long(K.STRIPE_LAST_CHECK, now / 1000 - 24L * 3600) - 3600
                val payments = withContext(Dispatchers.IO) { StripeSync.inPersonPayments(store, since) }
                val seen = store.str(K.STRIPE_SEEN).split(",").filter { it.isNotBlank() }.toMutableList()
                var unmatched = 0
                val es = EventStore.get(ctx)
                for (p in payments.reversed()) {
                    if (p.id in seen) continue
                    seen += p.id
                    val hits = StripeSync.match(store, store.items.value, p)
                    // Count it in your show totals (cash/card by day), matched to the show by date.
                    if (!es.hasPayment(p.id)) {
                        val time = if (p.created > 0) p.created else now
                        val lines = if (hits.isEmpty()) listOf(SaleLine(null, "Payment app sale", 1, p.amount))
                        else {
                            val its = hits.map { (id, q) -> store.get(id) to q }
                            val listed = its.sumOf { (it0, q) -> Math.round((it0?.price?.toDoubleOrNull() ?: 0.0) * 100) * q }
                            its.map { (it0, q) ->
                                // Split the paid amount over the items by their prices (so totals match what you were paid).
                                val each = Math.round((it0?.price?.toDoubleOrNull() ?: 0.0) * 100)
                                val share = if (listed > 0) p.amount * each / listed else p.amount / its.size / q
                                SaleLine(it0?.id, it0?.tagName?.ifBlank { it0.title.take(60) } ?: "Item", q, share)
                            }
                        }
                        val rec = SaleRecord(
                            eventId = es.eventFor(time), time = time, method = "card",
                            subtotalCents = p.amount, taxCents = 0, totalCents = p.amount, lines = lines, paymentId = p.id,
                        )
                        es.addSale(rec)
                        ActivityLog.add("sale", "Payment app sale ${EventStore.money(p.amount)}" +
                            (rec.eventId?.let { id -> " → ${es.event(id)?.name}" } ?: " (no show that day)"))
                        if (rec.eventId != null) DiscordFeed.sale(ctx, rec)
                    }
                    if (hits.isEmpty()) { unmatched++; continue }
                    for ((itemId, units) in hits) {
                        var left = units
                        while (left > 0 && consumePending(store, itemId)) left-- // already marked with the scanner
                        if (left > 0) events += SaleEvent(itemId, null, left)
                    }
                }
                store.setStr(K.STRIPE_SEEN, seen.takeLast(300).joinToString(","))
                store.setLong(K.STRIPE_LAST_CHECK, now / 1000)
                if (unmatched > 0) log += "$unmatched in-person payment(s) didn't say which item was sold"
            } catch (e: Exception) {
                log += "Stripe check failed: ${e.message}"
                ActivityLog.add("error", "Stripe (in-person sales) check failed: ${e.message}")
            }
        }

        // Skip a sale you undid in the last 3 days (an unpaid offer can still show as sold for a while).
        events.removeAll { e -> now - store.long("undo_${e.itemId}_${e.platform?.name}", 0) < 3L * 24 * 3600_000 }
        // Vinted can keep showing an undone listing as sold: don't count it again after those 3 days either.
        events.removeAll { e -> e.platform == Platform.VINTED && vintedUndone(store, e.itemId) }
        for (e in events) log += markSold(ctx, e.itemId, e.platform, "", e.units).also { if (it.isNotBlank()) ActivityLog.add("sale", it) }

        DiaWidget.refresh(ctx)
        suspend fun extras() {
            // Remind once a day about anything that still needs relisting.
            runCatching { remindRelists(ctx) }
            runCatching { Shipping.remind(ctx) }
            runCatching { nudgeStale(ctx) }
            // Discord: recaps for finished days, reports for finished shows. Weekly backup. UNiTY orders.
            withContext(Dispatchers.IO) { runCatching { DiscordFeed.automatic(ctx) } }
            withContext(Dispatchers.IO) { runCatching { Backup.automatic(ctx) } }
            runCatching { Unity.automatic(ctx) }
            runCatching { Revenue.automatic(ctx) }
            runCatching { Suppliers.automatic(ctx) }
            runCatching { Picks.automatic(ctx) }
            runCatching { withContext(Dispatchers.IO) { InvoiceMail.automatic(ctx) } }
            // "In transit" emails tick Shipped on To ship.
            runCatching { withContext(Dispatchers.IO) { Transit.automatic(ctx) } }
            // Box barcodes → website products (Google Shopping GTIN).
            runCatching { withContext(Dispatchers.IO) { Gtin.automatic(ctx) } }
        }
        if (quick) background.launch { extras() } else extras()

        val units = events.sumOf { it.units }
        val summary = when {
            events.isEmpty() -> "No new sales"
            else -> "$units new sale(s)"
        } + when {
            unknown == 0 -> ""
            unknown <= 2 -> " · couldn't read " + unreadable.joinToString(", ")
            else -> " · $unknown listing(s) couldn't be read (see Activity log)"
        }
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        val full = (listOf("Last check $stamp: $summary") + log).joinToString("\n")
        ActivityLog.add("check", "Sale check: $summary" + if (log.isNotEmpty()) " · " + log.joinToString(" · ").take(300) else "")
        store.setStr(K.LAST_SYNC_MSG, full)
        store.setLong(K.LAST_SYNC, now)
        return full
    }

    /**
     * Records [units] sold on [soldOn] (null = sold in person).
     * If stock is left, everything else stays up and the website's stock count is updated.
     * If that was the last one, the item comes down everywhere else.
     */
    /**
     * Adds your recent Payment app (card reader) sales to your show totals, matched to shows by date.
     * Only adds sale records: stock was already handled when they happened.
     */
    suspend fun importPastPayments(ctx: Context, days: Int = 120): String {
        val store = Store.get(ctx)
        if (!StripeSync.configured(store)) return "Add your Stripe key in Settings first."
        val es = EventStore.get(ctx)
        val since = System.currentTimeMillis() / 1000 - days * 86_400L
        val payments = withContext(Dispatchers.IO) { StripeSync.inPersonPayments(store, since, limit = 100) }
        var added = 0; var matched = 0
        for (p in payments) {
            if (es.hasPayment(p.id) || p.created <= 0) continue
            val ev = es.eventFor(p.created)
            es.addSale(SaleRecord(eventId = ev, time = p.created, method = "card", subtotalCents = p.amount, taxCents = 0,
                totalCents = p.amount, lines = listOf(SaleLine(null, "Payment app sale", 1, p.amount)), paymentId = p.id))
            added++; if (ev != null) matched++
        }
        return ("Added $added Payment app sale(s); $matched matched a show by date." +
            if (added > matched) " Add dates to your shows and the rest will join them." else "").also { ActivityLog.add("sale", it) }
    }

    /** Once a week: point out listings that have been up a long time without selling. */
    private fun nudgeStale(ctx: Context) {
        val store = Store.get(ctx)
        val days = store.str(K.STALE_DAYS).toIntOrNull() ?: 30
        if (days <= 0) return
        val now = System.currentTimeMillis()
        if (now - store.long(K.STALE_NUDGED, 0L) < 7L * 24 * 3600_000) return
        val old = store.items.value.filter { !it.sold && it.ageDays >= days }
        store.setLong(K.STALE_NUDGED, now)
        if (old.isEmpty()) return
        Notifier.notify(
            ctx, "stale".hashCode(),
            "🕰️ ${old.size} listing${if (old.size == 1) "" else "s"} up $days+ days",
            "Try a small price drop, a fresh relist, or bring ${if (old.size == 1) "it" else "them"} to your next show. Open DiaLister → Old.",
            null, old.singleOrNull()?.id,
        )
    }

    private fun vintedUndone(s: Store, itemId: String): Boolean {
        val listing = s.get(itemId)?.listing(Platform.VINTED)?.listingId.orEmpty()
        return listing.isNotBlank() && s.long("undone_vinted_$listing", 0) > 0
    }

    private fun remindRelists(ctx: Context) {
        val store = Store.get(ctx)
        // Vinted copies still in their one-day wait, or while Vinted reminders are paused, don't count yet.
        fun due(i: Item) = i.needsRelist.filter { p -> p != Platform.VINTED || !Marketplaces.VintedPace.waiting(ctx, i.id) }
        val waiting = store.items.value.filter { due(it).isNotEmpty() }
        if (waiting.isEmpty()) return
        val now = System.currentTimeMillis()
        val last = store.long(K.RELIST_REMINDED, 0L)
        if (now - last < 20L * 3600_000) return
        // Don't nag right after the sale alert itself.
        store.setLong(K.RELIST_REMINDED, now)
        if (last == 0L) return
        val names = waiting.take(3).joinToString(", ") { it.tagName.ifBlank { it.title.take(25) } }
        Notifier.notify(
            ctx, "relist".hashCode(),
            "${waiting.size} item${if (waiting.size == 1) "" else "s"} to relist",
            "$names${if (waiting.size > 3) " and more" else ""}. Open DiaLister → Relist.",
            null, waiting.singleOrNull()?.id,
        )
        val s = store
        if (Discord.configured(s) && s.bool(K.DISCORD_ONLINE, true)) Discord.later(ctx, "relist reminder") { st ->
            Discord.post(st, Discord.generalChannel(st), "🔁 **Still to relist:**\n" + waiting.take(20).joinToString("\n") { i ->
                "• ${i.tagName.ifBlank { i.title.take(50) }} on ${due(i).joinToString { it.label }} (${i.quantity} left)"
            })
        }
    }

    suspend fun markSold(ctx: Context, id: String, soldOn: Platform?, price: String, units: Int = 1): String {
        val store = Store.get(ctx)
        val before = store.get(id) ?: return ""
        val where = soldOn?.label ?: "in person"
        // Keep every sale for the insights page and weekly summary.
        runCatching {
            val each = price.toDoubleOrNull() ?: before.price.toDoubleOrNull() ?: 0.0
            Ledger.add(ctx, LedgerEntry(id, before.title, if (soldOn == null) "Market" else if (soldOn == Platform.WIX) "Website" else soldOn.label,
                units.coerceAtLeast(1), Math.round(each * 100), System.currentTimeMillis(), before.createdAt))
        }

        // Already sold out — this is an extra sale. Record it and warn.
        if (before.sold) {
            if (soldOn != null) store.update(id) {
                it.withListing(soldOn, it.listing(soldOn).copy(state = ListingState.SOLD, message = "Sold here after you ran out"))
            }
            val title = "Oversold: ${before.title.take(40)}"
            val text = "It also sold $where, but you had none left. You may need to cancel that order."
            Notifier.notify(ctx, (id + where).hashCode(), title, text, null, id)
            return "$title — $text"
        }

        val remaining = (before.quantity - units).coerceAtLeast(0)
        val soldPriceNow = price.ifBlank { before.price }

        // ---- Stock left: keep everything else live. ----
        if (remaining > 0) {
            var item = store.update(id) {
                var next = it.copy(quantity = remaining, soldCount = it.soldCount + units, soldPrice = soldPriceNow)
                if (soldOn != null && soldOn.isMarketplace && soldOn != Platform.DEPOP) {
                    // Mercari/Vinted listings are single items: that one is finished, so it can be posted again.
                    // (Depop listings have a quantity, so they stay up.)
                    next = next.withListing(
                        soldOn, it.listing(soldOn).copy(state = ListingState.SOLD, message = "Sold one — relist to sell another"),
                    )
                }
                next
            } ?: return ""

            var shopNote = ""
            val wix = item.listing(Platform.WIX)
            if (!Offline.online(ctx)) {
                Offline.add(ctx, id, "stock", soldOn)
                shopNote = " Website stock will update when you're back online."
            } else if (wix.state == ListingState.LISTED && wix.listingId.isNotBlank() && Wix.configured(store)) {
                val ok = runCatching { withContext(Dispatchers.IO) { Wix.setQuantity(store, wix.listingId, remaining) } }.isSuccess
                shopNote = if (ok) " Website stock set to $remaining." else " Couldn't update website stock."
            }

            if (soldOn != null) {
                DiscordFeed.onlineSale(ctx, item, soldOn, units); Shipping.add(ctx, item, soldOn, units)
                shop.diasplits.lister.ui.Celebrate.fire(ctx, "Sold on ${soldOn.label}! ✿")
            }
            DiaWidget.refresh(ctx)
            if (soldOn == Platform.VINTED) Marketplaces.VintedPace.sold(ctx, id)
            val vintedPaused = soldOn == Platform.VINTED && Marketplaces.VintedPace.paused(ctx)
            val title = if (soldOn != null && soldOn.isMarketplace && soldOn != Platform.DEPOP && !vintedPaused) "Relist on ${soldOn.label}: ${item.title.take(40)}"
                else "Sold $units $where: ${item.title.take(40)}"
            val text = buildString {
                append("$remaining left, still listed everywhere else.")
                append(shopNote)
                if (vintedPaused) append(" Vinted relist reminders are paused until ${Marketplaces.VintedPace.pausedText(ctx)}.")
                else if (soldOn == Platform.VINTED) append(" Relist it on Vinted after ${Marketplaces.VintedPace.readyText(ctx, id)} (waiting a day keeps identical listings from looking like spam).")
                else if (soldOn != null && soldOn.isMarketplace && soldOn != Platform.DEPOP) append(" Tap to relist it on ${soldOn.label}.")
                if (soldOn == Platform.DEPOP) append(" Still live on Depop.")
            }
            Notifier.notify(ctx, (id + System.currentTimeMillis()).hashCode(), title, text, null, id)
            return "$title — $text"
        }

        // ---- Last one: take it down everywhere else. ----
        var item = store.update(id) {
            var next = it.copy(
                sold = true, soldOn = soldOn, soldAt = System.currentTimeMillis(),
                soldPrice = soldPriceNow, quantity = 0, soldCount = it.soldCount + units,
            )
            if (soldOn != null) next = next.withListing(soldOn, it.listing(soldOn).copy(state = ListingState.SOLD, message = ""))
            next
        } ?: return ""

        if (soldOn != null) {
            Shipping.add(ctx, item, soldOn, units)
            shop.diasplits.lister.ui.Celebrate.fire(ctx, "Sold on ${soldOn.label}! ✿")
        }
        DiaWidget.refresh(ctx)
        if (!Offline.online(ctx)) {
            Offline.add(ctx, id, "sold", soldOn)
            val t = "Sold $where (saved offline): ${item.title.take(40)}"
            Notifier.notify(ctx, id.hashCode(), t, "It'll come off your other sites as soon as you're back online.", null, id)
            return t
        }
        return takeDown(ctx, item, soldOn, where)
    }

    /**
     * Takes back a sale that didn't happen (an accepted offer that was never paid, a mis-tap):
     * puts the stock back, removes it from To ship and your sales, and brings listings back up where it can.
     * With [channel] and [time] it takes back that exact sale; without them, the item's newest one.
     */
    suspend fun undoSale(ctx: Context, id: String, channel: String? = null, time: Long = 0): String {
        val store = Store.get(ctx)
        val before = store.get(id) ?: return ""
        if (before.soldCount <= 0 && !before.sold) return "That item has no sale to undo."
        val exact = channel != null
        val entry = if (channel == null) Ledger.removeLatest(ctx, id)
            else Ledger.removeNear(ctx, id, if (channel == Platform.WIX.label) "Website" else channel, time)
                ?: return "Couldn't find that $channel sale, so nothing was changed."
        val units = (entry?.units ?: 1).coerceAtLeast(1)
        val entryOn = entry?.channel?.let { c -> if (c == "Website") Platform.WIX else Platform.values().firstOrNull { it.label == c } }
        val on = if (exact) entryOn else before.soldOn ?: entryOn
        if (!exact) Shipping.removeLatestFor(store, id)
        else if (on != null) Shipping.removeNear(store, id, on.label, time)
        store.setLong("undo_${id}_${on?.name}", System.currentTimeMillis())
        store.setLong("depop_qty_$id", -1)
        val wasSoldOut = before.sold
        val back = mutableListOf<String>(); val byHand = mutableListOf<Platform>()
        var item = store.update(id) {
            var n = it.copy(
                sold = false, soldOn = null, soldAt = 0, soldPrice = "",
                quantity = it.quantity + units, soldCount = (it.soldCount - units).coerceAtLeast(0),
            )
            for (p in Platform.values()) {
                val l = n.listing(p)
                n = when {
                    // Where it "sold": the listing is still there once the sale falls through.
                    l.state == ListingState.SOLD && (p == on || (wasSoldOut && !exact)) -> n.withListing(p, l.copy(state = ListingState.LISTED, message = "Sale undone — check it's still live"))
                    // Never got removed by hand: it's still up.
                    wasSoldOut && l.state == ListingState.NEEDS_DELIST -> n.withListing(p, l.copy(state = ListingState.LISTED, message = ""))
                    else -> n
                }
            }
            n
        } ?: return ""
        if (wasSoldOut) {
            // Bring back what was taken down when it sold out.
            for (p in Platform.values()) {
                val l = item.listing(p)
                if (l.state != ListingState.DELISTED) continue
                if (p == Platform.WIX && Wix.configured(store) && l.listingId.isNotBlank()) {
                    val ok = runCatching { withContext(Dispatchers.IO) { Wix.setQuantity(store, l.listingId, item.quantity); Wix.show(store, l.listingId) } }.isSuccess
                    item = store.update(id) { it.withListing(p, l.copy(state = if (ok) ListingState.LISTED else ListingState.DELISTED, message = if (ok) "" else "Couldn't bring it back — post it again")) } ?: item
                    if (ok) back += p.label else byHand += p
                } else {
                    item = store.update(id) { it.withListing(p, l.copy(state = ListingState.SOLD, message = "Taken down when it sold — relist it")) } ?: item
                    byHand += p
                }
            }
            if (StripeSync.configured(store)) withContext(Dispatchers.IO) { runCatching { StripeSync.syncItem(store, item) } }
        } else {
            val wix = item.listing(Platform.WIX)
            if (wix.state == ListingState.LISTED && wix.listingId.isNotBlank() && Wix.configured(store))
                withContext(Dispatchers.IO) { runCatching { Wix.setQuantity(store, wix.listingId, item.quantity) } }
        }
        DiaWidget.refresh(ctx)
        val msg = "Undid the sale of ${item.title.take(40)}" + (on?.let { " on ${it.label}" } ?: "") + ". ${item.quantity} in stock." +
            (if (back.isNotEmpty()) " Back up on ${back.joinToString()}." else "") +
            (if (byHand.isNotEmpty()) " Relist it on ${byHand.joinToString { it.label }} (button on the item)." else "")
        ActivityLog.add("sale", msg)
        return msg
    }

    /** Depop sales recorded by versions 0.89–0.90 (Dec 15, 2026 evening), which marked unsold listings as sold. */
    /** Last one sold: hide it from the POS and take it down everywhere else. */
    private suspend fun takeDown(ctx: Context, start: Item, soldOn: Platform?, where: String): String {
        val store = Store.get(ctx)
        val id = start.id
        var item = start
        // Hide it in the Stripe catalog so it doesn't show in the in-person POS.
        if (StripeSync.configured(store)) withContext(Dispatchers.IO) { runCatching { StripeSync.deactivate(store, item) } }

        val removed = mutableListOf<Platform>()
        val manual = mutableListOf<Pair<Platform, PlatformListing>>()
        for (p in Platform.values()) {
            if (p == soldOn) continue
            val l = item.listing(p)
            if (l.state != ListingState.LISTED && l.state != ListingState.NEEDS_DELIST) continue
            val ok = try {
                when (p) {
                    Platform.WIX -> { withContext(Dispatchers.IO) { Wix.delist(store, l.listingId) }; true }
                    else -> store.bool(K.AUTO_DELIST, true) && Marketplaces.autoDelist(p, l)
                }
            } catch (e: Exception) { false }
            item = store.update(id) {
                it.withListing(
                    p, it.listing(p).copy(
                        state = if (ok) ListingState.DELISTED else ListingState.NEEDS_DELIST,
                        message = if (ok) "Removed automatically" else "Sold out — remove this listing",
                    ),
                )
            } ?: item
            if (ok) removed += p else manual += p to l
            ActivityLog.add("delist", if (ok) "Removed ${item.title.take(50)} from ${p.label}" else "Couldn't remove ${item.title.take(50)} from ${p.label} automatically — needs you")
        }

        val title = (if (item.soldCount > 1) "Sold out ($where): " else "Sold $where: ") + item.title.take(40)
        val text = buildString {
            if (removed.isNotEmpty()) append("Removed from ${removed.joinToString(", ") { it.label }}. ")
            if (manual.isNotEmpty()) append("Tap to remove it from ${manual.joinToString(", ") { it.first.label }}.")
            if (isEmpty()) append("It wasn't listed anywhere else.")
        }
        Notifier.notify(ctx, id.hashCode(), title, text, manual.firstOrNull()?.second?.url, id)
        DiscordFeed.soldOut(ctx, item, where, removed, manual.map { it.first })
        return "$title — $text"
    }

    /** Sales made without internet: finish the website/marketplace updates now. */
    private suspend fun catchUpOffline(ctx: Context, log: MutableList<String>) {
        val jobs = Offline.take(ctx)
        if (jobs.isEmpty()) return
        val store = Store.get(ctx)
        val failed = mutableListOf<org.json.JSONObject>()
        for (j in jobs) {
            val item = store.get(j.getString("id")) ?: continue
            val on = j.optString("on").takeIf { it.isNotBlank() }?.let { n -> Platform.values().firstOrNull { it.name == n } }
            try {
                when (j.getString("kind")) {
                    "sold" -> if (item.sold) log += takeDown(ctx, item, on, on?.label ?: "in person")
                    "stock" -> {
                        val wix = item.listing(Platform.WIX)
                        if (wix.state == ListingState.LISTED && wix.listingId.isNotBlank() && Wix.configured(store)) {
                            withContext(Dispatchers.IO) { Wix.setQuantity(store, wix.listingId, item.quantity) }
                        }
                    }
                }
            } catch (e: Exception) { failed += j }
        }
        Offline.putBack(ctx, failed)
        if (jobs.size > failed.size) log += "Caught up on ${jobs.size - failed.size} offline sale(s)."
    }
}

object Notifier {
    private const val CHANNEL = "sales"

    /** A notification that opens someone else's screen (e.g. the UNiTY email in Gmail). */
    fun notifyWith(ctx: Context, nid: Int, title: String, text: String, open: PendingIntent?) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        createChannel(ctx)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .apply { if (open != null) setContentIntent(open) }
            .build()
        NotificationManagerCompat.from(ctx).notify(nid, n)
    }

    fun createChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Sales & delisting", NotificationManager.IMPORTANCE_HIGH),
            )
        }
    }

    fun notify(ctx: Context, nid: Int, title: String, text: String, url: String?, itemId: String?) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_url", url)
            putExtra("item_id", itemId)
        }
        val pi = PendingIntent.getActivity(
            ctx, nid, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(nid, n)
        } catch (_: SecurityException) {
        }
    }
}
