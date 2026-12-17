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
    fun save(ctx: Context, t: ShipTask, bytes: ByteArray): File { clear(ctx, t); return fileFor(ctx, t).also { it.writeBytes(bytes) } }

    /** Deletes a package's saved label (and its 4×6 copy). */
    fun clear(ctx: Context, t: ShipTask) {
        val stem = fileFor(ctx, t).nameWithoutExtension
        dir(ctx).listFiles()?.filter { it.name.startsWith(stem) }?.forEach { it.delete() }
    }

    /**
     * A label you picked yourself (the PDF from the marketplace's Download button, or a photo/screenshot of it).
     * Photos are put on a 4×6 page so they print the same way.
     */
    fun attach(ctx: Context, t: ShipTask, uri: android.net.Uri): File {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw Exception("Couldn't open that file.")
        if (bytes.size > 4 && String(bytes, 0, 4) == "%PDF") return save(ctx, t, bytes)
        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw Exception("Pick a PDF or a picture of the label.")
        val doc = android.graphics.pdf.PdfDocument()
        try {
            val pw = 288; val ph = 432 // 4×6 in points
            val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(pw, ph, 1).create())
            val landscape = bmp.width > bmp.height
            val c = page.canvas
            c.drawColor(android.graphics.Color.WHITE)
            c.save()
            if (landscape) { c.translate(pw.toFloat(), 0f); c.rotate(90f) }
            val boxW = if (landscape) ph else pw; val boxH = if (landscape) pw else ph
            val scale = minOf(boxW.toFloat() / bmp.width, boxH.toFloat() / bmp.height)
            val w = bmp.width * scale; val h = bmp.height * scale
            val l = (boxW - w) / 2; val top = (boxH - h) / 2
            c.drawBitmap(bmp, null, android.graphics.RectF(l, top, l + w, top + h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            c.restore()
            doc.finishPage(page)
            val out = java.io.ByteArrayOutputStream(); doc.writeTo(out)
            return save(ctx, t, out.toByteArray())
        } finally { doc.close() }
    }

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

    /**
     * Vinted labels come on a full letter page. This finds the label on the page (the biggest block of print),
     * turns it upright and fits it onto a 4×6 page. Labels that are already 4×6 are left as they are.
     */
    fun to4x6(ctx: Context, src: File): File {
        val out = File(src.parentFile, src.nameWithoutExtension + "-4x6b.pdf") // "b": the newer crop
        if (out.exists() && out.lastModified() >= src.lastModified()) return out
        val pfd = ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY)
        android.graphics.pdf.PdfRenderer(pfd).use { renderer ->
            val page = renderer.openPage(0)
            val wIn = page.width / 72f; val hIn = page.height / 72f
            if (maxOf(wIn, hIn) <= 6.6f && minOf(wIn, hIn) <= 4.4f) { page.close(); return src }
            val dpi = 200
            val bw = (wIn * dpi).toInt(); val bh = (hIn * dpi).toInt()
            val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.WHITE)
            page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            page.close()
            val px = IntArray(bw * bh); bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
            fun dark(i: Int): Boolean { val c = px[i]; return ((c shr 16 and 255) + (c shr 8 and 255) + (c and 255)) < 450 }
            val rowInk = IntArray(bh) { y -> var n = 0; val o = y * bw; for (x in 0 until bw) if (dark(o + x)) n++; n }
            // Blocks of print separated by at least ~0.35" of blank paper.
            val gap = (0.35f * dpi).toInt()
            val blocks = mutableListOf<IntRange>()
            var start = -1; var blank = 0
            for (y in 0 until bh) {
                if (rowInk[y] > 2) { if (start < 0) start = y; blank = 0 }
                else if (start >= 0) { blank++; if (blank >= gap) { blocks += start..(y - blank); start = -1; blank = 0 } }
            }
            if (start >= 0) blocks += start..(bh - 1 - blank)
            data class Box(val l: Int, val t: Int, val r: Int, val b: Int) {
                val w: Int get() = r - l
                val h: Int get() = b - t
            }
            val boxes = blocks.filter { it.last - it.first > dpi / 2 }.mapNotNull { rows ->
                var l = bw; var rr = -1
                for (y in rows) { val o = y * bw; for (x in 0 until bw) if (dark(o + x)) { if (x < l) l = x; if (x > rr) rr = x } }
                if (rr < 0) null else Box(l, rows.first, rr, rows.last)
            }
            // A label can have blank space inside it (e.g. between the postage block and SHIP TO), so it may be
            // split into several blocks. Join neighbouring blocks into the biggest group that still fits on a
            // 4×6 label; only fall back to the single best block if nothing fits.
            fun union(g: List<Box>) = Box(g.minOf { it.l }, g.minOf { it.t }, g.maxOf { it.r }, g.maxOf { it.b })
            val groups = boxes.indices.flatMap { i -> (i until boxes.size).map { j -> union(boxes.subList(i, j + 1)) } }
            val fits = groups.filter { g ->
                val longIn = maxOf(g.w, g.h).toFloat() / dpi; val shortIn = minOf(g.w, g.h).toFloat() / dpi
                longIn <= 6.6f && shortIn <= 4.6f && longIn >= 2.5f
            }
            val best = fits.maxByOrNull { it.w.toLong() * it.h } ?: boxes.maxByOrNull { b ->
                val ratio = maxOf(b.w, b.h).toFloat() / maxOf(1, minOf(b.w, b.h))
                b.w.toFloat() * b.h * (if (ratio in 1.2f..1.9f) 1.6f else 1f)
            } ?: return src
            val m = dpi / 20
            val cl = (best.l - m).coerceAtLeast(0); val ct = (best.t - m).coerceAtLeast(0)
            var crop = android.graphics.Bitmap.createBitmap(bmp, cl, ct, (best.r + m).coerceAtMost(bw - 1) - cl, (best.b + m).coerceAtMost(bh - 1) - ct)
            bmp.recycle()
            if (crop.width > crop.height) {
                val mx = android.graphics.Matrix().apply { postRotate(90f) }
                crop = android.graphics.Bitmap.createBitmap(crop, 0, 0, crop.width, crop.height, mx, true)
            }
            val doc = android.graphics.pdf.PdfDocument()
            val pg = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(288, 432, 1).create())
            val scale = minOf(288f / crop.width, 432f / crop.height)
            val dw = crop.width * scale; val dh = crop.height * scale
            val dst = android.graphics.RectF((288 - dw) / 2, (432 - dh) / 2, (288 + dw) / 2, (432 + dh) / 2)
            pg.canvas.drawBitmap(crop, null, dst, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            doc.finishPage(pg)
            out.outputStream().use { doc.writeTo(it) }
            doc.close(); crop.recycle()
        }
        return out
    }

    /** The file to send to the printer: Vinted's full-page labels get cropped to 4×6. */
    fun printable(ctx: Context, t: ShipTask, f: File): File =
        if (t.platform == "Vinted") runCatching { to4x6(ctx, f) }.getOrDefault(f) else f

    /** An app that can take a label PDF (your label printer's app, a PDF viewer…). */
    data class LabelApp(val pkg: String, val name: String, val action: String)

    const val K_APP = "label_app" // package name, "print" for Android's print screen, blank = ask each time

    fun apps(ctx: Context): List<LabelApp> {
        val pm = ctx.packageManager
        val out = linkedMapOf<String, LabelApp>()
        for (action in listOf(android.content.Intent.ACTION_SEND, android.content.Intent.ACTION_VIEW)) {
            val probe = android.content.Intent(action).apply {
                if (action == android.content.Intent.ACTION_SEND) type = "application/pdf"
                else setDataAndType(android.net.Uri.parse("content://x/label.pdf"), "application/pdf")
            }
            for (ri in pm.queryIntentActivities(probe, 0)) {
                val pkg = ri.activityInfo.packageName
                if (pkg == ctx.packageName || pkg in out) continue
                out[pkg] = LabelApp(pkg, ri.loadLabel(pm).toString(), action)
            }
        }
        // Label printer apps first.
        return out.values.sortedBy { if (Regex("munbyn|label|print|rollo|dymo|zebra|phomemo|polono", RegexOption.IGNORE_CASE).containsMatchIn(it.name + it.pkg)) 0 else 1 }
    }

    /** Sends the label to an app (e.g. MUNBYN Print). */
    fun openIn(ctx: Context, file: File, app: LabelApp) {
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        val i = android.content.Intent(app.action).apply {
            if (app.action == android.content.Intent.ACTION_SEND) { type = "application/pdf"; putExtra(android.content.Intent.EXTRA_STREAM, uri) }
            else setDataAndType(uri, "application/pdf")
            setPackage(app.pkg)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(i)
    }

    /** Your saved choice, if that app is still installed. */
    fun savedApp(ctx: Context): LabelApp? {
        val pkg = Store.get(ctx).str(K_APP)
        if (pkg.isBlank() || pkg == "print") return null
        return apps(ctx).firstOrNull { it.pkg == pkg }
    }

    /** Clears labels for packages shipped more than 2 weeks ago. */
    fun cleanup(ctx: Context) {
        val cutoff = System.currentTimeMillis() - 14L * 86_400_000
        dir(ctx).listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }
}
