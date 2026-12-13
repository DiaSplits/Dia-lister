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
        return try {
            SyncEngine.run(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("hourly-sync", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

object SyncEngine {
    private val mutex = Mutex()

    /** Checks every platform for sales, then delists sold items everywhere else. */
    suspend fun run(ctx: Context): String = mutex.withLock { runInner(ctx) }

    private suspend fun runInner(ctx: Context): String {
        val store = Store.get(ctx)
        val log = mutableListOf<String>()
        val active = store.items.value.filter { !it.sold }
        val soldEvents = mutableListOf<Pair<String, Platform>>()
        val now = System.currentTimeMillis()

        // 1. Website orders (official API — exact).
        if (Wix.configured(store) && active.any { it.listing(Platform.WIX).state == ListingState.LISTED }) {
            try {
                val since = store.long(K.LAST_WIX_CHECK, now - 3L * 24 * 3600_000) - 2L * 3600_000
                val ids = withContext(Dispatchers.IO) { Wix.soldProductIdsSince(store, since) }
                active.forEach {
                    val l = it.listing(Platform.WIX)
                    if (l.state == ListingState.LISTED && l.listingId in ids) soldEvents += it.id to Platform.WIX
                }
                store.setLong(K.LAST_WIX_CHECK, now)
            } catch (e: Exception) {
                log += "Shop check failed: ${e.message}"
            }
        }

        // 2. Marketplace listings (reads each listing page).
        var unknown = 0
        for (item in active) {
            if (soldEvents.any { it.first == item.id }) continue
            for (p in listOf(Platform.MERCARI, Platform.DEPOP, Platform.VINTED)) {
                val l = item.listing(p)
                if (l.state != ListingState.LISTED || (l.url.isBlank() && l.listingId.isBlank())) continue
                val r = try { Marketplaces.checkSold(p, l) } catch (e: Exception) { SoldCheck.UNKNOWN }
                if (r == SoldCheck.UNKNOWN) unknown++
                if (r == SoldCheck.SOLD) { soldEvents += item.id to p; break }
            }
        }

        for ((id, p) in soldEvents) log += markSold(ctx, id, p, "")

        val summary = when {
            soldEvents.isEmpty() -> "No new sales"
            else -> "${soldEvents.size} new sale(s)"
        } + if (unknown > 0) " · $unknown listing(s) couldn't be read" else ""
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        val full = (listOf("Last check $stamp: $summary") + log).joinToString("\n")
        store.setStr(K.LAST_SYNC_MSG, full)
        store.setLong(K.LAST_SYNC, now)
        return full
    }

    /** Marks an item sold on one platform and takes it down everywhere else. */
    suspend fun markSold(ctx: Context, id: String, soldOn: Platform, price: String): String {
        val store = Store.get(ctx)
        var item = store.update(id) {
            it.copy(
                sold = true, soldOn = soldOn, soldAt = System.currentTimeMillis(),
                soldPrice = price.ifBlank { it.price },
            ).withListing(soldOn, it.listing(soldOn).copy(state = ListingState.SOLD))
        } ?: return ""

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
                        message = if (ok) "Removed automatically" else "Sold elsewhere — remove this listing",
                    ),
                )
            } ?: item
            if (ok) removed += p else manual += p to l
        }

        val title = "Sold on ${soldOn.label}: ${item.title.take(40)}"
        val text = buildString {
            if (removed.isNotEmpty()) append("Removed from ${removed.joinToString(", ") { it.label }}. ")
            if (manual.isNotEmpty()) append("Tap to remove it from ${manual.joinToString(", ") { it.first.label }}.")
            if (isEmpty()) append("It wasn't listed anywhere else.")
        }
        Notifier.notify(ctx, id.hashCode(), title, text, manual.firstOrNull()?.second?.url, id)
        return "$title — $text"
    }
}

object Notifier {
    private const val CHANNEL = "sales"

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
