package shop.diasplits.lister

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * When the Mercari, Depop or Vinted app tells you something sold, run a sale check right away
 * (instead of waiting for the hourly one). Only those apps' notifications are looked at.
 */
class SaleListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Anything still in the notification shade when the listener (re)starts. */
    override fun onListenerConnected() {
        runCatching { activeNotifications?.filter { it.packageName in APPS }?.sortedBy { it.postTime }?.forEach { onNotificationPosted(it) } }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == GMAIL) { gmail(sbn); return }
        if (sbn.packageName !in APPS) return
        val ex = sbn.notification?.extras ?: return
        val text = listOf("android.title", "android.text", "android.bigText", "android.subText")
            .joinToString(" ") { ex.getCharSequence(it)?.toString().orEmpty() }
        // Remember the buyer's username from sale notifications (for thank-you cards).
        runCatching { ThankYouCard.rememberBuyer(applicationContext, appName(sbn.packageName), sbn.postTime, text) }
        // "Your item is on its way" / "in transit": tick Shipped on To ship if you haven't yet.
        if (Transit.isTransit(text)) {
            val tkey = "t" + sbn.packageName + sbn.postTime
            if (tkey !in seen) {
                seen += tkey; if (seen.size > 50) seen.removeAt(0)
                val app = appName(sbn.packageName)
                scope.launch { runCatching { Transit.fromNotification(applicationContext, app, text, sbn.postTime) } }
            }
            return
        }
        // "Your order was delivered": celebrate it (you get paid once it arrives).
        if (Regex("deliver|has arrived|package arrived", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            val dkey = "d" + sbn.packageName + sbn.postTime
            if (dkey !in seen) {
                seen += dkey; if (seen.size > 50) seen.removeAt(0)
                val app = appName(sbn.packageName)
                scope.launch { runCatching { Delivery.fromNotification(applicationContext, app, text) } }
            }
            return
        }
        if (!SOLD.containsMatchIn(text)) return
        val key = sbn.packageName + sbn.postTime
        if (key in seen) return
        seen += key; if (seen.size > 50) seen.removeAt(0)
        // Saved as it arrives, so clearing the notification later doesn't lose it.
        ActivityLog.add("sale", "${appName(sbn.packageName)} notification: ${text.replace(Regex("\\s+"), " ").trim().take(160)}")
        val now = System.currentTimeMillis()
        if (now - last < 45_000) return
        last = now
        ActivityLog.add("check", "${appName(sbn.packageName)} app said something sold — checking now")
        scope.launch {
            delay(20_000) // give the marketplace a moment to mark the listing sold
            runCatching { SyncEngine.run(applicationContext) }
            // The sale email (buyer, label, proof it's paid) usually lands within a minute or two: read it too.
            for (wait in listOf(30_000L, 120_000L)) {
                delay(wait)
                val n = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { InvoiceMail.matchSaleEmails(applicationContext) } }.getOrDefault(0)
                if (n > 0) break
            }
        }
    }

    /** A UNiTY invoice email arrived in Gmail: nudge you to share its PDF into DiaLister. */
    private fun gmail(sbn: StatusBarNotification) {
        val ex = sbn.notification?.extras ?: return
        val text = listOf("android.title", "android.text", "android.bigText", "android.subText", "android.textLines")
            .joinToString(" ") { k -> ex.getCharSequence(k)?.toString() ?: ex.getCharSequenceArray(k)?.joinToString(" ").orEmpty() }
        val unity = Regex("unity", RegexOption.IGNORE_CASE).containsMatchIn(text)
        val invoice = Regex("ready for shipment|invoice", RegexOption.IGNORE_CASE).containsMatchIn(text)
        if (!unity || !invoice) return
        val key = sbn.key + sbn.postTime
        if (key == lastInvoice) return
        lastInvoice = key
        Notifier.notifyWith(
            applicationContext, "unity-invoice".hashCode(),
            "📦 New UNiTY invoice",
            "Tap to open the email, then tap the PDF → Share → DiaLister. The tariff gets split over those items for you.",
            sbn.notification.contentIntent,
        )
    }

    companion object {
        private const val GMAIL = "com.google.android.gm"
        @Volatile private var lastInvoice = ""
        @Volatile private var last = 0L
        private val APPS = setOf("com.depop", "com.mercariapp.mercari", "com.mercari.us", "fr.vinted", "com.vinted")
        private val SOLD = Regex("sold|bought|purchas|new order|order (?:received|placed)|paid for|ready to ship|ship (?:your|it)|made a sale|new sale|offer (?:was )?accepted|accepted (?:your|the|an) offer|shipping label", RegexOption.IGNORE_CASE)
        private val seen = mutableListOf<String>()
        private fun appName(pkg: String) = when { "depop" in pkg -> "Depop"; "mercari" in pkg -> "Mercari"; "vinted" in pkg -> "Vinted"; else -> pkg }

        fun enabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            val me = ComponentName(ctx, SaleListener::class.java).flattenToString()
            return flat.split(":").any { it == me }
        }
    }
}
