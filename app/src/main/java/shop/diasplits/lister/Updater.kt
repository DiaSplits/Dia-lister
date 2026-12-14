package shop.diasplits.lister

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Checks GitHub for a newer DiaLister and installs it: downloads the .apk into the app's own
 * storage, opens Android's "Update this app?" screen, and deletes the file afterwards.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/DiaSplits/Dia-lister/releases/latest"

    data class Update(val versionCode: Int, val versionName: String, val url: String)

    fun currentVersion(ctx: Context): Pair<Int, String> {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
        return code to (pi.versionName ?: "")
    }

    /** Blocking. Null if you're up to date. */
    fun check(ctx: Context): Update? {
        val req = Request.Builder().url(LATEST).header("Accept", "application/vnd.github+json").build()
        val (code, text) = Http.call(req)
        if (code == 404) throw ApiException("No published updates yet.")
        if (code !in 200..299) throw ApiException("Couldn't check for updates (GitHub $code).")
        val o = JSONObject(text)
        val vc = o.optString("tag_name").removePrefix("v").toIntOrNull() ?: return null
        val assets = o.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
        if (vc <= currentVersion(ctx).first) return null
        val name = o.optString("name").removePrefix("DiaLister ").ifBlank { "build $vc" }
        return Update(vc, name, apk.getString("browser_download_url"))
    }

    private fun dir(ctx: Context) = File(ctx.cacheDir, "updates")

    /** Blocking. Downloads the update into the app's private storage. */
    fun download(ctx: Context, u: Update, onProgress: (Int) -> Unit): File {
        val d = dir(ctx).apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = File(d, "DiaLister-${u.versionCode}.apk")
        Http.client.newCall(Request.Builder().url(u.url).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException("Download failed (${r.code}).")
            val body = r.body ?: throw ApiException("Download failed.")
            val total = body.contentLength().coerceAtLeast(1)
            var read = 0L
            body.byteStream().use { inp ->
                f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); read += n
                        onProgress(((read * 100) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
        }
        return f
    }

    /** True if Android lets DiaLister install updates (asked once per phone). */
    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(ctx: Context) {
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Opens Android's update screen for the downloaded file. */
    fun install(ctx: Context, f: File) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Deletes leftover update files (called when the app starts, i.e. after an update). */
    fun cleanup(ctx: Context) { runCatching { dir(ctx).deleteRecursively() } }
}
