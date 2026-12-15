package shop.diasplits.lister

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.system.exitProcess

/**
 * Backups go to a #dialister-backups channel in your Discord server:
 * one small data file every time, plus only the photos that haven't been backed up yet.
 * API keys are never included.
 */
object Backup {
    private const val CHANNEL = "dialister-backups"
    private const val PART_LIMIT = 8L * 1024 * 1024 // Discord allows ~10 MB per file
    private val DATA_FILES = listOf("items.json", "style.json", "events.json", "sales.json", "supply.json")
    private val SECRET = Regex("key|secret|token|password|ebay_id|ebay_app", RegexOption.IGNORE_CASE)

    private fun sentFile(ctx: Context) = File(ctx.filesDir, "backup_sent.txt")
    private fun photosDir(ctx: Context) = File(ctx.filesDir, "photos")

    fun lastBackup(s: Store) = s.long(K.BACKUP_LAST, 0L)

    /** Weekly automatic backup, from the hourly check. */
    fun automatic(ctx: Context) {
        val s = Store.get(ctx)
        if (!Discord.configured(s) || !s.bool(K.BACKUP_AUTO, true)) return
        if (System.currentTimeMillis() - lastBackup(s) < 7L * 24 * 3600_000) return
        runCatching { run(ctx, full = false) }
    }

    /** Makes and posts a backup. Returns a short summary. */
    fun run(ctx: Context, full: Boolean): String {
        val s = Store.get(ctx)
        if (!Discord.configured(s)) throw IllegalStateException("Connect Discord in Settings first.")
        val channel = s.str(K.BACKUP_CHANNEL).ifBlank {
            Discord.ensureChannel(s, CHANNEL, topic = "DiaLister backups. Download these files to restore the app on a new phone.")
                .also { s.setStr(K.BACKUP_CHANNEL, it) }
        }
        val date = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
        val out = File(ctx.cacheDir, "backup").apply { deleteRecursively(); mkdirs() }

        // 1. Data (always).
        val dataZip = File(out, "dialister-data-$date.zip")
        ZipOutputStream(dataZip.outputStream().buffered()).use { z ->
            for (n in DATA_FILES) {
                val f = File(ctx.filesDir, n)
                if (!f.exists()) continue
                z.putNextEntry(ZipEntry("data/$n")); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
            z.putNextEntry(ZipEntry("settings.json")); z.write(settingsJson(ctx).toString(1).toByteArray()); z.closeEntry()
        }

        // 2. Photos not backed up yet (or all of them for a full backup).
        val sent = if (full) mutableSetOf() else sentFile(ctx).takeIf { it.exists() }?.readLines()?.toMutableSet() ?: mutableSetOf()
        val todo = photosDir(ctx).listFiles()?.filter { it.isFile && it.name !in sent }?.sortedBy { it.lastModified() }.orEmpty()
        val parts = mutableListOf<Pair<File, List<File>>>()
        var cur = mutableListOf<File>(); var size = 0L
        for (p in todo) {
            if (cur.isNotEmpty() && size + p.length() > PART_LIMIT) { parts += File(out, "") to cur; cur = mutableListOf(); size = 0 }
            cur += p; size += p.length()
        }
        if (cur.isNotEmpty()) parts += File(out, "") to cur
        val zips = parts.mapIndexed { i, (_, files) ->
            val z = File(out, "dialister-photos-$date-part${i + 1}of${parts.size}.zip")
            ZipOutputStream(z.outputStream().buffered()).use { zo ->
                zo.setLevel(0) // photos are already compressed
                for (f in files) { zo.putNextEntry(ZipEntry("photos/${f.name}")); f.inputStream().use { it.copyTo(zo) }; zo.closeEntry() }
            }
            z to files
        }

        val items = Store.get(ctx).items.value
        val es = EventStore.get(ctx)
        val head = "🗄️ **Backup ${date.replace('_', ' ')}** · ${items.size} listings · ${es.events.value.size} shows · ${es.sales.value.size} sales" +
            (if (zips.isEmpty()) " · no new photos" else " · ${todo.size} ${if (full) "" else "new "}photos in ${zips.size} file(s)") +
            "\nTo restore: download every file from your latest backup *and* the photo files from earlier backups, then Settings → Backups → Restore."
        Discord.postFile(s, channel, head, dataZip, dataZip.name, "application/zip")
        zips.forEachIndexed { i, (z, files) ->
            Discord.postFile(s, channel, "📷 Photos ${i + 1} of ${zips.size}", z, z.name, "application/zip")
            sent += files.map { it.name }
            sentFile(ctx).writeText(sent.joinToString("\n"))
        }
        if (full || zips.isEmpty()) sentFile(ctx).writeText(sent.joinToString("\n"))
        s.setLong(K.BACKUP_LAST, System.currentTimeMillis())
        out.deleteRecursively()
        return ("Backed up ${items.size} listings" + if (zips.isEmpty()) "." else " and ${todo.size} photos.").also { ActivityLog.add("backup", it) }
    }

    private fun settingsJson(ctx: Context): JSONObject {
        val o = JSONObject()
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        for ((k, v) in prefs.all) {
            if (SECRET.containsMatchIn(k)) continue
            val t = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; else -> continue }
            o.put(k, JSONObject().put("t", t).put("v", v))
        }
        return o
    }

    /** Restores from backup zip files you picked. Returns a summary; the app restarts afterwards. */
    fun restore(ctx: Context, uris: List<Uri>): String {
        val photos = photosDir(ctx).apply { mkdirs() }
        var data = 0; var pics = 0
        val staged = File(ctx.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        var settings: JSONObject? = null
        for (u in uris) {
            ctx.contentResolver.openInputStream(u)?.use { input ->
                ZipInputStream(input.buffered()).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        val name = e.name.substringAfterLast('/')
                        when {
                            e.isDirectory || name.isBlank() -> {}
                            e.name.startsWith("photos/") -> { File(photos, name).outputStream().use { z.copyTo(it) }; pics++ }
                            e.name.startsWith("data/") && name in DATA_FILES -> { File(staged, name).outputStream().use { z.copyTo(it) }; data++ }
                            e.name == "settings.json" -> settings = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                        }
                    }
                }
            }
        }
        if (data == 0 && pics == 0) throw IllegalStateException("Those don't look like DiaLister backup files.")
        // Point photo paths at this phone's photo folder.
        File(staged, "items.json").takeIf { it.exists() }?.let { f ->
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ps = o.optJSONArray("photos") ?: continue
                val fixed = JSONArray()
                for (j in 0 until ps.length()) fixed.put(File(photos, ps.getString(j).substringAfterLast('/')).path)
                o.put("photos", fixed)
            }
            f.writeText(arr.toString())
        }
        staged.listFiles()?.forEach { it.copyTo(File(ctx.filesDir, it.name), overwrite = true) }
        settings?.let { st ->
            val ed = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            for (k in st.keys()) {
                if (SECRET.containsMatchIn(k)) continue
                val o = st.getJSONObject(k)
                when (o.getString("t")) {
                    "b" -> ed.putBoolean(k, o.getBoolean("v")); "i" -> ed.putInt(k, o.getInt("v"))
                    "l" -> ed.putLong(k, o.getLong("v")); "f" -> ed.putFloat(k, o.getDouble("v").toFloat())
                    "s" -> ed.putString(k, o.getString("v"))
                }
            }
            ed.commit()
        }
        // Everything restored counts as already backed up.
        sentFile(ctx).writeText(photos.listFiles()?.joinToString("\n") { it.name }.orEmpty())
        staged.deleteRecursively()
        return "Restored ${if (data > 0) "your listings, shows and sales" else "nothing but photos"} and $pics photos."
    }

    /** Restart so everything reloads from the restored files. */
    fun restartApp(ctx: Context) {
        val i = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(i)
        exitProcess(0)
    }
}
