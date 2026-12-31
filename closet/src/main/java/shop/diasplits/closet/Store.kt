package shop.diasplits.closet

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/** The closet on this phone: closet.json plus a media folder of photos and receipts. */
class Store private constructor(val ctx: Context) {
    private val file = File(ctx.filesDir, "closet.json")
    private val prev = File(ctx.filesDir, "closet.prev.json")
    val media = File(ctx.filesDir, "media").apply { mkdirs() }
    private val settings = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secrets = ctx.getSharedPreferences("secrets", Context.MODE_PRIVATE) // kept out of backups

    /** Set when the saved closet couldn't be opened, so the app can say so instead of quietly looking empty. */
    var loadProblem: String? = null
        private set

    private val _closet = MutableStateFlow(load())
    val closet: StateFlow<Closet> = _closet
    val now: Closet get() = _closet.value

    private fun load(): Closet {
        if (!file.exists() && !prev.exists()) return Closet()
        runCatching { return Closet.fromJson(JSONObject(file.readText())) }
        runCatching { file.copyTo(File(ctx.filesDir, "closet.damaged.json"), overwrite = true) }
        runCatching {
            return Closet.fromJson(JSONObject(prev.readText())).also { loadProblem = "Your closet file was damaged, so the copy from just before the last change was opened." }
        }
        loadProblem = "Your saved closet couldn't be opened. Restore a backup in Settings before adding anything new."
        return Closet()
    }

    @Synchronized
    fun update(f: (Closet) -> Closet): Closet {
        val next = f(_closet.value)
        if (next == _closet.value) return next
        val tmp = File(ctx.filesDir, "closet.json.tmp")
        java.io.FileOutputStream(tmp).use { it.write(next.toJson().toString().toByteArray()); it.fd.sync() }
        if (file.exists()) file.copyTo(prev, overwrite = true)
        if (!tmp.renameTo(file)) throw java.io.IOException("Couldn't save. Is the phone out of space?")
        _closet.value = next
        return next
    }

    fun file(name: String) = File(media, File(name).name)

    /** Deletes photos and receipts nothing uses any more. Fresh files are left alone: a screen may be about to save them. */
    fun sweep() {
        if (loadProblem != null) return
        val used = now.files
        val old = System.currentTimeMillis() - 24 * 3600_000L
        media.listFiles()?.filter { it.name !in used && it.lastModified() < old }?.forEach { it.delete() }
    }

    private val mascotDir = File(ctx.filesDir, "mascots").apply { mkdirs() }
    private val _mascots = MutableStateFlow(mascotDir.listFiles().orEmpty().sortedBy { it.name })
    /** The person's own mascot pictures, big one first. Empty: the puppy that comes with the app. They stay on this phone. */
    val mascots: StateFlow<List<File>> = _mascots

    @Synchronized
    fun setMascots(pictures: List<ByteArray>) {
        val at = System.currentTimeMillis() // new names, so no old picture is shown from memory
        val made = pictures.mapIndexed { i, b -> File(mascotDir, "$at-$i").apply { writeBytes(b) } }
        _mascots.value = made
        mascotDir.listFiles()?.filter { it !in made }?.forEach { it.delete() }
    }

    fun str(k: String, d: String = "") = settings.getString(k, d) ?: d
    fun setStr(k: String, v: String) = settings.edit().putString(k, v).apply()
    fun secret(k: String) = secrets.getString(k, "") ?: ""
    fun setSecret(k: String, v: String) = secrets.edit().putString(k, v.trim()).apply()

    companion object {
        @Volatile private var inst: Store? = null
        fun get(ctx: Context): Store = inst ?: synchronized(this) { inst ?: Store(ctx.applicationContext).also { inst = it; ActivityLog.init(ctx.applicationContext) } }
    }
}

object Keys {
    const val GEMINI = "gemini_key"
    const val GMAIL_PW = "gmail_app_password"
    const val GMAIL = "gmail_address"
    const val MAIL_FROM = "mail_from"
    const val MAIL_SEEN = "mail_seen"
    const val MODEL = "gemini_model"
    const val LABEL = "label_size"
    const val BACKUP = "last_backup"
}

open class AppError(message: String) : Exception(message)
/** Nothing more can be read until this is sorted out: no connection, a refused key, no free requests left. */
class Blocked(message: String) : AppError(message)
