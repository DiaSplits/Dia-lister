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

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName !in APPS) return
        val ex = sbn.notification?.extras ?: return
        val text = listOf("android.title", "android.text", "android.bigText", "android.subText")
            .joinToString(" ") { ex.getCharSequence(it)?.toString().orEmpty() }
        if (!SOLD.containsMatchIn(text)) return
        val now = System.currentTimeMillis()
        if (now - last < 45_000) return
        last = now
        scope.launch {
            delay(20_000) // give the marketplace a moment to mark the listing sold
            runCatching { SyncEngine.run(applicationContext) }
        }
    }

    companion object {
        @Volatile private var last = 0L
        private val APPS = setOf("com.depop", "com.mercariapp.mercari", "com.mercari.us", "fr.vinted", "com.vinted")
        private val SOLD = Regex("sold|bought|purchas|new order|order (?:received|placed)|paid for|ready to ship|ship (?:your|it)", RegexOption.IGNORE_CASE)

        fun enabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            val me = ComponentName(ctx, SaleListener::class.java).flattenToString()
            return flat.split(":").any { it == me }
        }
    }
}
