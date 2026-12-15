package shop.diasplits.lister

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One thing the app did (or tried to do). */
data class LogEntry(val time: Long, val kind: String, val text: String)

/**
 * What the app did and when: sales found, delistings, failed checks, AI fallbacks, backups.
 * Kept on the phone (last 400 entries) so a missed sale can be traced.
 */
object ActivityLog {
    private const val MAX = 400
    @Volatile private var file: File? = null
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries

    fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.applicationContext.filesDir, "activity_log.json")
        file = f
        _entries.value = runCatching {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { a.getJSONObject(it).let { o -> LogEntry(o.optLong("t"), o.optString("k"), o.optString("x")) } }
        }.getOrDefault(emptyList())
    }

    /** kind: sale, delist, check, error, ai, backup, unity, info */
    @Synchronized fun add(kind: String, text: String) {
        val list = (listOf(LogEntry(System.currentTimeMillis(), kind, text.take(500))) + _entries.value).take(MAX)
        _entries.value = list
        val f = file ?: return
        runCatching {
            f.writeText(JSONArray().apply { list.forEach { put(JSONObject().put("t", it.time).put("k", it.kind).put("x", it.text)) } }.toString())
        }
    }

    @Synchronized fun clear() { _entries.value = emptyList(); file?.delete() }

    fun asText(): String = _entries.value.joinToString("\n") {
        java.text.SimpleDateFormat("MMM d h:mm a", java.util.Locale.US).format(java.util.Date(it.time)) + " [${it.kind}] " + it.text
    }
}
