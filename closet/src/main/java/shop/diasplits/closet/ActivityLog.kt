package shop.diasplits.closet

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the app did and what went wrong, like DiaLister's. Stays on the phone unless it's shared. Never holds keys or passwords. */
object ActivityLog {
    data class Entry(val time: Long, val problem: Boolean, val text: String)
    private const val MAX = 400
    @Volatile private var file: File? = null
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries

    @Synchronized fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.filesDir, "activity_log.json")
        _entries.value = runCatching { JSONArray(f.readText()).objects().map { Entry(it.optLong("t"), it.optBoolean("p"), it.optString("x")) } }.getOrDefault(emptyList())
        file = f
        // A crash is written down before the app closes, so it can be looked into afterwards.
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { problem("The app crashed: ${why(e)}\n" + e.stackTrace.filter { it.className.startsWith("shop.diasplits") }.take(4).joinToString("\n") { "at ${it.fileName}:${it.lineNumber}" }) }
            usual?.uncaughtException(t, e)
        }
    }

    fun add(text: String) = put(false, text)
    fun problem(text: String) = put(true, text)

    @Synchronized private fun put(problem: Boolean, text: String) {
        val list = (listOf(Entry(System.currentTimeMillis(), problem, text.take(600))) + _entries.value).take(MAX)
        _entries.value = list
        val f = file ?: return
        runCatching { f.writeText(JSONArray().apply { list.forEach { put(JSONObject().put("t", it.time).put("p", it.problem).put("x", it.text)) } }.toString()) }
    }

    @Synchronized fun clear() { _entries.value = emptyList(); file?.delete() }

    fun at(ms: Long): String = SimpleDateFormat("MMM d, h:mm:ss a", Locale.US).format(Date(ms))
    fun asText(version: String) = "Cesaille's Closet $version, Android ${android.os.Build.VERSION.RELEASE}\n" + _entries.value.joinToString("\n") { "${at(it.time)}${if (it.problem) " [problem]" else ""} ${it.text}" }

    /** The technical reason, with what caused it. */
    fun why(e: Throwable): String = generateSequence(e) { it.cause }.take(4).joinToString(", caused by ") { "${it.javaClass.simpleName}: ${it.message.orEmpty().take(160)}" }
}
