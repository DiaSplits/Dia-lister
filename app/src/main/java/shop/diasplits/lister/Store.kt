package shop.diasplits.lister

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Setting keys. */
object K {
    const val GEMINI_KEY = "gemini_key"
    const val GEMINI_MODEL = "gemini_model"
    const val WIX_KEY = "wix_key"
    const val WIX_SITE = "wix_site"
    const val EBAY_ID = "ebay_id"
    const val EBAY_SECRET = "ebay_secret"
    const val EBAY_INSIGHTS = "ebay_insights"
    const val AUTO_DELIST = "auto_delist"
    const val MERCARI_SMART_OFF = "mercari_smart_pricing_off"
    const val LAST_WIX_CHECK = "last_wix_check"
    const val LAST_SYNC = "last_sync"
    const val LAST_SYNC_MSG = "last_sync_msg"
    const val STYLE_NOTES = "style_notes"
    const val EDITS_SINCE_NOTES = "edits_since_notes"
    const val GEMINI_NO_THINKING = "gemini_no_thinking"
    const val GEMINI_THINK_REFUSERS = "gemini_think_refusers_v2"
    const val GEMINI_BACKUP_MODEL = "gemini_backup_model"
    const val GEMINI_BACKUP_UNTIL = "gemini_backup_until"
    const val GEMINI_USED_UP = "gemini_used_up"
    const val DEFAULT_BACKUPS = "gemini-3.5-flash-lite, gemini-3.1-flash-lite"
    const val USER_AGENT = "user_agent"
    const val WIX_SEEN_ORDERS = "wix_seen_orders"
    const val STRIPE_KEY = "stripe_key"
    const val STRIPE_MAP = "stripe_map"
    const val STRIPE_SEEN = "stripe_seen_payments"
    const val STRIPE_LAST_CHECK = "stripe_last_check"
    const val MANUAL_PENDING = "manual_pending_sales"
    const val READER = "terminal_reader"
    const val RELIST_REMINDED = "relist_reminded"
    const val VINTED_PAUSED_UNTIL = "vinted_relist_paused_until"
    const val BACKUP_LAST = "backup_last"
    const val BACKUP_AUTO = "backup_auto"
    const val BACKUP_CHANNEL = "backup_channel"
    const val SHIP_TASKS = "ship_tasks"
    const val BOXES = "my_boxes"
    const val STALE_NUDGED = "stale_nudged"
    const val STALE_DAYS = "stale_days"
    const val NIGHT_MODE = "night_mode"
    const val UNITY_CONNECTED = "unity_connected"
    const val BUYEE_CONNECTED = "buyee_connected"
    const val TARIFF_PCT = "unity_tariff_pct"
    const val UNITY_LAST_SYNC = "unity_last_sync"
    const val SUPPLY_MONTH_NOTED = "supply_month_noted"
    const val CELEBRATE = "celebrate"
    const val DISCORD_TOKEN = "discord_token"
    const val DISCORD_GUILD = "discord_guild"
    const val DISCORD_GENERAL = "discord_general_channel"
    const val DISCORD_SHOWS_CAT = "discord_shows_category"
    const val DISCORD_LIVE = "discord_live_feed"
    const val DISCORD_ONLINE = "discord_online_alerts"
    const val DISCORD_RECAP = "discord_daily_recap"
    const val DISCORD_REPORT = "discord_show_report"
    const val DISCORD_WEEKLY = "discord_weekly"
    const val DISCORD_RECAPPED = "discord_recapped"
    const val DISCORD_REPORTED = "discord_reported"
    const val SALES_TAX = "sales_tax_percent"
    fun default(p: Platform) = "default_${p.name}"
    fun connected(p: Platform) = "connected_${p.name}"
    const val DEFAULT_MODEL = "gemini-3.8-flash"
    /** The default until 1.54. Google has closed it to newer keys. */
    const val OLD_DEFAULT_MODEL = "gemini-2.5-flash"
    const val MODEL_SWITCHED = "gemini_model_switched"
}

class Store private constructor(ctx: Context) {
    init { ActivityLog.init(ctx) }
    private val dir = ctx.filesDir
    private val itemsFile = File(dir, "items.json")
    private val styleFile = File(dir, "style.json")
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    init {
        // Settings saved the old default by name, so a new default alone wouldn't reach it. Done once: a model picked later is left alone.
        if (!prefs.getBoolean(K.MODEL_SWITCHED, false)) prefs.edit().putBoolean(K.MODEL_SWITCHED, true).apply {
            if (prefs.getString(K.GEMINI_MODEL, "").orEmpty().trim().equals(K.OLD_DEFAULT_MODEL, true)) putString(K.GEMINI_MODEL, K.DEFAULT_MODEL)
        }.apply()
    }

    private val _items = MutableStateFlow(loadItems())
    val items: StateFlow<List<Item>> = _items

    // ---------- items ----------
    private fun loadItems(): List<Item> = try {
        if (!itemsFile.exists()) emptyList() else {
            val a = JSONArray(itemsFile.readText())
            (0 until a.length()).map { Item.fromJson(a.getJSONObject(it)) }
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun saveItems(list: List<Item>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        val tmp = File(dir, "items.json.tmp")
        tmp.writeText(a.toString())
        if (!tmp.renameTo(itemsFile)) {
            itemsFile.writeText(a.toString())
            tmp.delete()
        }
    }

    fun get(id: String): Item? = _items.value.firstOrNull { it.id == id }

    @Synchronized
    fun upsert(item: Item) {
        val list = _items.value.toMutableList()
        val i = list.indexOfFirst { it.id == item.id }
        if (i >= 0) list[i] = item else list.add(0, item)
        _items.value = list
        saveItems(list)
    }

    @Synchronized
    fun update(id: String, f: (Item) -> Item): Item? {
        val cur = get(id) ?: return null
        val next = f(cur)
        upsert(next)
        return next
    }

    @Synchronized
    fun delete(id: String) {
        val item = get(id)
        val list = _items.value.filter { it.id != id }
        _items.value = list
        saveItems(list)
        item?.photos?.forEach { runCatching { File(it).delete() } }
    }

    // ---------- settings ----------
    fun str(key: String, def: String = ""): String = prefs.getString(key, def) ?: def
    fun setStr(key: String, v: String) = prefs.edit().putString(key, v).apply()
    fun bool(key: String, def: Boolean): Boolean = prefs.getBoolean(key, def)
    fun setBool(key: String, v: Boolean) = prefs.edit().putBoolean(key, v).apply()
    fun long(key: String, def: Long): Long = prefs.getLong(key, def)
    fun setLong(key: String, v: Long) = prefs.edit().putLong(key, v).apply()
    fun int(key: String, def: Int): Int = prefs.getInt(key, def)
    fun setInt(key: String, v: Int) = prefs.edit().putInt(key, v).apply()

    fun defaultOn(p: Platform): Boolean = bool(K.default(p), p == Platform.MERCARI || p == Platform.WIX)

    // ---------- writing-style memory ----------
    @Synchronized
    fun examples(): List<StyleExample> = try {
        if (!styleFile.exists()) emptyList() else {
            val a = JSONArray(styleFile.readText())
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                StyleExample(o.optString("itemId"), o.optString("ai"), o.optString("title"), o.optString("final"))
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    private fun saveExamples(list: List<StyleExample>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("itemId", it.itemId).put("ai", it.aiDraft).put("title", it.title).put("final", it.final))
        }
        styleFile.writeText(a.toString())
    }

    /** Adds or replaces the example for this item. Returns true if it was new information. */
    @Synchronized
    fun addExample(ex: StyleExample): Boolean {
        val list = examples().toMutableList()
        val i = list.indexOfFirst { it.itemId == ex.itemId && ex.itemId.isNotBlank() }
        if (i >= 0) {
            if (list[i].final == ex.final && list[i].title == ex.title) return false
            list.removeAt(i)
        }
        list.add(ex)
        while (list.size > 40) list.removeAt(0)
        saveExamples(list)
        setInt(K.EDITS_SINCE_NOTES, int(K.EDITS_SINCE_NOTES, 0) + 1)
        return true
    }

    @Synchronized
    fun replaceSamples(samples: List<String>) {
        val kept = examples().filter { !it.itemId.startsWith("sample-") }
        val added = samples.mapIndexed { i, s -> StyleExample("sample-$i", "", "", s.trim()) }
        saveExamples(added + kept)
        setInt(K.EDITS_SINCE_NOTES, 99)
    }

    fun samplesText(): String =
        examples().filter { it.itemId.startsWith("sample-") }.joinToString("\n---\n") { it.final }

    @Synchronized
    fun clearStyle() {
        styleFile.delete()
        setStr(K.STYLE_NOTES, "")
        setInt(K.EDITS_SINCE_NOTES, 0)
    }

    companion object {
        @Volatile private var inst: Store? = null
        fun get(ctx: Context): Store =
            inst ?: synchronized(this) { inst ?: Store(ctx.applicationContext).also { inst = it } }
    }
}
