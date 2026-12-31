package shop.diasplits.closet

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import android.webkit.CookieManager
import androidx.exifinterface.media.ExifInterface
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.max

object Http {
    @Volatile var client: OkHttpClient = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    val JSON = "application/json; charset=utf-8".toMediaType()
    const val AGENT = "Mozilla/5.0 (Linux; Android 15; SM-S948U) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
}

/** Photos and receipts. Everything returns a file name inside the media folder. */
object Media {
    /** A small copy for the AI to look at. Null if it can't be opened. */
    fun small(f: File): ByteArray? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.path, o)
        var n = 1; while (max(o.outWidth, o.outHeight) / (n * 2) >= 400) n *= 2
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = n })!!
        java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }.getOrNull()

    /** Upright, at most 1600 px. Null if it isn't a picture. */
    fun addImage(s: Store, bytes: ByteArray): String? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return null
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= 1600) sample *= 2
        var b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val turn = runCatching { ExifInterface(ByteArrayInputStream(bytes)).rotationDegrees }.getOrDefault(0)
        val k = (1600f / max(b.width, b.height)).coerceAtMost(1f)
        if (turn != 0 || k < 1f) b = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postScale(k, k); postRotate(turn.toFloat()) }, true)
        val name = UUID.randomUUID().toString() + ".jpg"
        s.file(name).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return name
    }

    fun read(ctx: Context, uri: Uri): ByteArray = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw AppError("Couldn't open that file.")

    fun addImage(s: Store, uri: Uri): String? = runCatching { addImage(s, read(s.ctx, uri)) }.getOrNull()

    fun isPdf(b: ByteArray) = b.size > 4 && String(b, 0, 4, Charsets.ISO_8859_1) == "%PDF"

    /** A receipt is kept exactly as it came. */
    fun addReceipt(s: Store, bytes: ByteArray): String {
        val ext = if (isPdf(bytes)) "pdf" else if (BitmapFactory.Options().also { it.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }.outWidth > 0) "jpg" else throw AppError("That isn't a picture or a PDF.")
        val name = UUID.randomUUID().toString() + "." + ext
        s.file(name).writeBytes(bytes)
        return name
    }

    fun addText(s: Store, text: String): String = (UUID.randomUUID().toString() + ".txt").also { s.file(it).writeText(text) }

    /** Fetches a product picture, using the shop sign-in if the shop wants one. */
    fun download(s: Store, url: String, referer: String = ""): String? = runCatching {
        val r = Request.Builder().url(url).header("User-Agent", Http.AGENT).apply {
            if (referer.startsWith("http")) header("Referer", referer)
            CookieManager.getInstance().getCookie(url)?.let { header("Cookie", it) }
        }.build()
        Http.client.newCall(r).execute().use { x -> if (x.isSuccessful) x.body?.bytes()?.let { addImage(s, it) } else null }
    }.getOrNull()

    fun saveToPhotos(ctx: Context, f: File, folder: String, mime: String) {
        if (android.os.Build.VERSION.SDK_INT < 29) return
        runCatching {
            val v = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, f.name); put(MediaStore.Images.Media.MIME_TYPE, mime); put(MediaStore.Images.Media.RELATIVE_PATH, folder)
            }
            val u = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return
            ctx.contentResolver.openOutputStream(u)?.use { o -> f.inputStream().use { it.copyTo(o) } }
        }
    }
}

/** One zip with everything: costumes, purchases, photos and receipts. Keys and passwords are never in it. */
object Backup {
    fun write(s: Store, uri: Uri): String {
        val c = s.now
        val names = c.files.filter { s.file(it).exists() }
        (s.ctx.contentResolver.openOutputStream(uri, "wt") ?: throw AppError("Couldn't write there.")).use { o ->
            ZipOutputStream(o.buffered()).use { z ->
                z.putNextEntry(ZipEntry("closet.json")); z.write(c.toJson().toString(1).toByteArray()); z.closeEntry()
                for (n in names) { z.putNextEntry(ZipEntry("media/$n")); s.file(n).inputStream().use { it.copyTo(z) }; z.closeEntry() }
            }
        }
        s.setStr(Keys.BACKUP, System.currentTimeMillis().toString())
        return "Backed up ${c.costumes.size} costumes, ${c.purchases.size} purchases and ${names.size} photos and receipts."
    }

    /** Reads the whole backup first; the closet on the phone only changes if all of it is readable. */
    fun restore(s: Store, uri: Uri): String {
        var data: Closet? = null
        val staged = File(s.ctx.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            (s.ctx.contentResolver.openInputStream(uri) ?: throw AppError("Couldn't open that file.")).use { i ->
                ZipInputStream(i.buffered()).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        if (e.name == "closet.json") data = Closet.fromJson(org.json.JSONObject(String(z.readBytes())))
                        else if (e.name.startsWith("media/") && !e.isDirectory) File(staged, File(e.name).name).outputStream().use { z.copyTo(it) }
                    }
                }
            }
            val d = data ?: throw AppError("That isn't a Cesaille's Closet backup.")
            staged.listFiles()?.forEach { it.copyTo(s.file(it.name), overwrite = true) }
            s.update { d }
            return "Restored ${d.costumes.size} costumes and ${d.purchases.size} purchases."
        } finally { staged.deleteRecursively() }
    }
}
