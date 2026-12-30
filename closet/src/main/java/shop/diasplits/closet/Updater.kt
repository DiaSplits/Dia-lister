package shop.diasplits.closet

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Updates the closet from its GitHub releases, like DiaLister does. Only checks and downloads; Android asks before installing. */
object Updater {
    // DiaLister's releases live in the same place, so the closet's are found by their own tags.
    private const val REPO = "https://api.github.com/repos/DiaSplits/Dia-lister"
    private const val SITE = "https://github.com/DiaSplits/Dia-lister"
    private const val TAG = "closet-v"

    data class Update(val code: Int, val name: String, val url: String)

    @Suppress("DEPRECATION")
    fun current(ctx: Context): Pair<Int, String> = ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { it.versionCode to it.versionName.orEmpty() }

    private fun get(path: String): String {
        val r = Request.Builder().url(REPO + path).header("Accept", "application/vnd.github+json").build()
        return Http.client.newCall(r).execute().use { if (!it.isSuccessful) throw AppError("Couldn't check for updates (GitHub ${it.code}). Try again later."); it.body?.string().orEmpty() }
    }

    fun newest(refs: JSONArray): Int = refs.objects().mapNotNull { it.optString("ref").substringAfterLast("/").removePrefix(TAG).toIntOrNull() }.maxOrNull() ?: 0

    /** Lets the phone test act as an older version. */
    internal var pretend: Int? = null

    /** Blocking. Null if this is already the newest. */
    fun check(ctx: Context, have: Int = pretend ?: current(ctx).first): Update? = try { viaApi(have) } catch (e: Exception) {
        // GitHub only answers so many of those per internet address, and a VPN's is shared. The public release list isn't limited.
        ActivityLog.add("Checking for updates another way: ${ActivityLog.why(e)}")
        viaList(have)
    }

    private fun viaApi(have: Int): Update? {
        val code = newest(JSONArray(get("/git/matching-refs/tags/$TAG")))
        if (code <= have) return null
        val o = JSONObject(get("/releases/tags/$TAG$code"))
        val apk = o.optJSONArray("assets").objects().firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
        return Update(code, o.optString("name").substringAfterLast(" ").ifBlank { "build $code" }, apk.getString("browser_download_url"))
    }

    internal fun viaList(have: Int): Update? {
        val r = Request.Builder().url("$SITE/releases.atom").build()
        val feed = Http.client.newCall(r).execute().use { if (!it.isSuccessful) throw AppError("Couldn't check for updates (GitHub ${it.code}). Try again later."); it.body?.string().orEmpty() }
        return newestInList(feed)?.takeIf { it.code > have }
    }

    fun newestInList(feed: String): Update? = feed.split("<entry>").drop(1).mapNotNull { e ->
        val code = Regex("/releases/tag/$TAG(\\d+)\"").find(e)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
        Update(code, Regex("<title>(.*?)</title>").find(e)?.groupValues?.get(1).orEmpty().substringAfterLast(" ").ifBlank { "build $code" }, "$SITE/releases/download/$TAG$code/CesaillesCloset.apk")
    }.maxByOrNull { it.code }

    private fun dir(ctx: Context) = File(ctx.cacheDir, "updates")

    /** Blocking. */
    fun download(ctx: Context, u: Update, progress: (Int) -> Unit): File {
        val f = File(dir(ctx).apply { deleteRecursively(); mkdirs() }, "CesaillesCloset-${u.code}.apk")
        Http.client.newCall(Request.Builder().url(u.url).build()).execute().use { r ->
            val body = r.body
            if (!r.isSuccessful || body == null) throw AppError("The download failed (${r.code}). Try again.")
            val total = body.contentLength().coerceAtLeast(1); var read = 0L; var shown = -1
            body.byteStream().use { i -> f.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); read += n; (read * 100 / total).toInt().coerceIn(0, 100).let { if (it != shown) { shown = it; progress(it) } } }
            } }
        }
        if (ctx.packageManager.getPackageArchiveInfo(f.path, 0)?.packageName != ctx.packageName) { f.delete(); throw AppError("That download wasn't the closet app, so it was thrown away.") }
        return f
    }

    fun allowed(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()
    fun askToAllow(ctx: Context) = ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** Opens Android's own update screen. */
    fun install(ctx: Context, f: File) = ctx.startActivity(
        Intent(Intent.ACTION_VIEW).setDataAndType(FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))

    /** The downloaded file isn't needed once the new version has started. */
    fun cleanup(ctx: Context) { dir(ctx).deleteRecursively() }
}
