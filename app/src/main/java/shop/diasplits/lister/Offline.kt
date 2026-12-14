package shop.diasplits.lister

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Keeps market sales working with bad convention wifi: sales made offline are saved on the phone,
 * and the website/marketplace/Discord updates happen as soon as the internet comes back.
 */
object Offline {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var watching = false
    @Volatile var app: Context? = null

    fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Catch up as soon as the phone is back online. */
    fun watch(ctx: Context) {
        if (watching) return
        watching = true
        val app = ctx.applicationContext
        this.app = app
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) && pendingCount(app) > 0) {
                    scope.launch { runCatching { SyncEngine.run(app) } }
                }
            }
        })
    }

    // ---- sales waiting for internet ----
    private fun queueFile(ctx: Context) = File(ctx.filesDir, "offline_queue.json")

    @Synchronized fun add(ctx: Context, itemId: String, kind: String, soldOn: Platform?) {
        val a = read(ctx)
        a.put(JSONObject().put("id", itemId).put("kind", kind).put("on", soldOn?.name ?: "").put("at", System.currentTimeMillis()))
        queueFile(ctx).writeText(a.toString())
    }

    @Synchronized fun take(ctx: Context): List<JSONObject> {
        val a = read(ctx)
        queueFile(ctx).delete()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    @Synchronized fun putBack(ctx: Context, items: List<JSONObject>) {
        if (items.isEmpty()) return
        val a = read(ctx); items.forEach { a.put(it) }
        queueFile(ctx).writeText(a.toString())
    }

    fun pendingCount(ctx: Context): Int = read(ctx).length() + outboxCount(ctx)

    private fun read(ctx: Context): JSONArray =
        runCatching { JSONArray(queueFile(ctx).readText()) }.getOrDefault(JSONArray())

    // ---- Discord messages that couldn't be sent ----
    private fun outbox(ctx: Context) = File(ctx.filesDir, "discord_outbox.json")
    @Synchronized fun queueDiscord(ctx: Context, channel: String, text: String) {
        val a = runCatching { JSONArray(outbox(ctx).readText()) }.getOrDefault(JSONArray())
        if (a.length() < 300) a.put(JSONObject().put("c", channel).put("t", text))
        outbox(ctx).writeText(a.toString())
    }
    private fun outboxCount(ctx: Context) = runCatching { JSONArray(outbox(ctx).readText()).length() }.getOrDefault(0)

    @Synchronized fun flushDiscord(ctx: Context) {
        val a = runCatching { JSONArray(outbox(ctx).readText()) }.getOrNull() ?: return
        outbox(ctx).delete()
        val s = Store.get(ctx)
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            try { Discord.post(s, o.getString("c"), o.getString("t")) } catch (e: Exception) {
                // still failing: keep this and the rest for next time
                for (j in i until a.length()) queueDiscord(ctx, a.getJSONObject(j).getString("c"), a.getJSONObject(j).getString("t"))
                return
            }
        }
    }
}
