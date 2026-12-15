package shop.diasplits.lister

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.webkit.CookieManager
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/** Shipping labels from the sale emails: saved as PDFs on the phone and sent to Android's print screen. */
object Labels {
    fun dir(ctx: Context) = File(ctx.filesDir, "labels").apply { mkdirs() }
    fun fileFor(ctx: Context, t: ShipTask) = File(dir(ctx), "label-${t.platform}-${t.soldAt}.pdf")

    /** Saves a PDF that came attached to an email. */
    fun save(ctx: Context, t: ShipTask, bytes: ByteArray): File = fileFor(ctx, t).also { it.writeBytes(bytes) }

    /**
     * Downloads the label (following the email's tracking redirects, with your marketplace logins' cookies).
     * Returns the PDF, or null if the link opens a web page instead (then it's shown in the app to print).
     */
    fun download(ctx: Context, t: ShipTask): File? {
        fileFor(ctx, t).takeIf { it.exists() && it.length() > 500 }?.let { return it }
        if (t.labelUrl.isBlank()) return null
        val client = Http.client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        var url = t.labelUrl
        repeat(8) {
            val req = Request.Builder().url(url).header("User-Agent", Http.userAgent)
                .apply { CookieManager.getInstance().getCookie(url)?.let { c -> header("Cookie", c) } }.build()
            client.newCall(req).execute().use { r ->
                if (r.isRedirect) { url = r.header("Location")?.let { loc -> r.request.url.resolve(loc)?.toString() } ?: return null; return@repeat }
                if (!r.isSuccessful) return null
                val bytes = r.body?.bytes() ?: return null
                val pdf = bytes.size > 4 && String(bytes, 0, 4) == "%PDF"
                if (!pdf) {
                    // Remember where it landed so the in-app page opens there directly.
                    if (url != t.labelUrl) Shipping.update(Store.get(ctx), t.soldAt, t.itemId) { it.copy(labelUrl = url) }
                    return null
                }
                return fileFor(ctx, t).also { f -> f.writeBytes(bytes) }
            }
        }
        return null
    }

    /** Opens Android's print screen for a PDF (pick your label printer or Save as PDF). */
    fun printPdf(activity: Context, file: File, name: String) {
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print(name, object : PrintDocumentAdapter() {
            override fun onLayout(old: PrintAttributes?, new: PrintAttributes?, cancel: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
                if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
                cb.onLayoutFinished(PrintDocumentInfo.Builder(file.name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true)
            }
            override fun onWrite(pages: Array<out PageRange>?, dest: ParcelFileDescriptor, cancel: CancellationSignal?, cb: WriteResultCallback) {
                runCatching {
                    file.inputStream().use { i -> FileOutputStream(dest.fileDescriptor).use { o -> i.copyTo(o) } }
                    cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                }.onFailure { cb.onWriteFailed(it.message) }
            }
        }, PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.NA_INDEX_4X6).build())
    }

    /** Clears labels for packages shipped more than 2 weeks ago. */
    fun cleanup(ctx: Context) {
        val cutoff = System.currentTimeMillis() - 14L * 86_400_000
        dir(ctx).listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }
}
