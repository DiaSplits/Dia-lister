package shop.diasplits.closet

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.File

private fun Canvas.put(l: Layout, x: Float, y: Float) { save(); translate(x, y); l.draw(this); restore() }

/** A paw print one unit across. The app, the labels and the cost record all draw this one. */
fun pawPath() = android.graphics.Path().apply {
    moveTo(.5f, .46f); cubicTo(.70f, .46f, .86f, .66f, .86f, .80f); cubicTo(.86f, .97f, .66f, .90f, .5f, .90f)
    cubicTo(.34f, .90f, .14f, .97f, .14f, .80f); cubicTo(.14f, .66f, .30f, .46f, .5f, .46f); close()
    for ((x, y) in listOf(.12f to .42f, .355f to .21f, .645f to .21f, .88f to .42f)) addOval(x - .105f, y - .15f, x + .105f, y + .15f, android.graphics.Path.Direction.CW)
}
private fun Canvas.paw(x: Float, y: Float, size: Float, color: Int) { save(); translate(x, y); scale(size, size); drawPath(pawPath(), Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }); restore() }

/** Garment bag labels for a Phomemo M110-class printer (203 dpi = 8 dots per mm). */
object Labels {
    enum class Size(val label: String, val w: Int, val h: Int) { SMALL("40 × 30 mm", 320, 240), LARGE("50 × 80 mm", 400, 640) }

    private val CODE = Regex("CC-[0-9A-F]{8}")
    fun find(c: Closet, scanned: String): Costume? = CODE.find(scanned.uppercase())?.value?.let { code -> c.costumes.firstOrNull { it.code == code } }

    /** The code first, then the name, so any phone's camera shows what's in the bag even without this app. */
    fun payload(c: Costume): String {
        val s = "${c.code} ${listOf(c.name, c.character).filter { it.isNotBlank() }.distinct().joinToString(" / ")}".trim()
        var out = s
        while (out.toByteArray().size > 60) out = out.dropLast(1)
        return out.trimEnd('\uD800', ' ')
    }

    private fun qr(text: String, max: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0))
        val k = max / m.width // whole dots per square keeps a thermal print sharp
        val b = Bitmap.createBitmap(m.width * k, m.height * k, Bitmap.Config.ARGB_8888)
        for (y in 0 until b.height) for (x in 0 until b.width) b.setPixel(x, y, if (m[x / k, y / k]) Color.BLACK else Color.WHITE)
        return b
    }

    /** Biggest text that fits the box; cut with … only if even the smallest doesn't. */
    private fun fit(s: String, w: Int, h: Int, from: Float, to: Float, bold: Boolean): StaticLayout {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT }
        var size = from
        while (size >= to) {
            p.textSize = size
            val l = StaticLayout.Builder.obtain(s, 0, s.length, p, w).setIncludePad(false).build()
            val brokenWord = s.split(Regex("\\s+")).any { p.measureText(it) > w }
            if (l.height <= h && !brokenWord) return l
            size -= 1f
        }
        p.textSize = to
        return StaticLayout.Builder.obtain(s, 0, s.length, p, w).setIncludePad(false).setMaxLines((h / p.fontSpacing).toInt().coerceAtLeast(1)).setEllipsize(TextUtils.TruncateAt.END).build()
    }

    fun draw(c: Costume, pieces: List<Purchase>, size: Size): Bitmap {
        val b = Bitmap.createBitmap(size.w, size.h, Bitmap.Config.ARGB_8888)
        val g = Canvas(b); g.drawColor(Color.WHITE)
        val name = c.name.ifBlank { c.character.ifBlank { "Costume" } }
        val sub = listOf(c.character.takeIf { it != name }.orEmpty(), c.series).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        val facts = listOf(c.size.takeIf { it.isNotBlank() }?.let { "Size $it" }.orEmpty(), c.location).filter { it.isNotBlank() }
        val pad = 16
        if (size == Size.SMALL) {
            val q = qr(payload(c), 150)
            g.drawBitmap(q, (size.w - pad - q.width).toFloat(), (size.h - pad - q.height).toFloat(), null)
            val top = fit(name, size.w - 2 * pad, 50, 40f, 20f, true)
            g.put(top, pad.toFloat(), 10f)
            val left = size.w - 3 * pad - q.width
            val y = size.h - pad - q.height
            var at = y.toFloat()
            for ((i, t) in (listOf(sub.replace(" · ", "\n")) + facts).filter { it.isNotBlank() }.withIndex()) {
                val room = size.h - pad - 22 - at.toInt()
                if (room < 20) break
                val l = fit(t, left, minOf(room, if (i == 0) 62 else 44), 24f, 16f, i == 0)
                g.put(l, pad.toFloat(), at); at += l.height + 6
            }
            g.drawText(c.code, pad.toFloat(), (size.h - pad).toFloat(), Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 17f; color = Color.BLACK; typeface = Typeface.MONOSPACE })
        } else {
            var at = 20f
            val top = fit(name, size.w - 2 * pad, 130, 64f, 28f, true); g.put(top, pad.toFloat(), at); at += top.height + 6
            if (sub.isNotBlank()) fit(sub, size.w - 2 * pad, 60, 30f, 20f, false).let { g.put(it, pad.toFloat(), at); at += it.height + 8 }
            if (facts.isNotEmpty()) fit(facts.joinToString("  ·  "), size.w - 2 * pad, 60, 28f, 20f, true).let { g.put(it, pad.toFloat(), at); at += it.height + 8 }
            val q = qr(payload(c), 210)
            val qy = size.h - pad - q.height
            g.drawRect(Rect(pad, at.toInt(), size.w - pad, at.toInt() + 3), Paint().apply { color = Color.BLACK }); at += 14
            val inBag = Resale.included(pieces).map { it.name.ifBlank { it.kind.label } }
            val rowP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 23f; color = Color.BLACK }
            val rows = ((qy - 14 - at) / 29).toInt().coerceAtLeast(0)
            val shown = if (inBag.size <= rows) inBag else inBag.take(rows - 1)
            shown.forEach { g.drawText(TextUtils.ellipsize("• $it", rowP, (size.w - 2f * pad), TextUtils.TruncateAt.END).toString(), pad.toFloat(), at + 23, rowP); at += 29 }
            if (inBag.size > shown.size && rows > 0) g.drawText("+ ${inBag.size - shown.size} more", pad.toFloat(), at + 23, rowP)
            g.drawBitmap(q, pad.toFloat(), qy.toFloat(), null)
            val x = pad * 2f + q.width
            fit("Scan to see photos, pieces and cost", size.w - x.toInt() - pad, 130, 24f, 18f, false).let { g.put(it, x, qy.toFloat()) }
            g.paw(size.w - pad - 62f, qy + 104f, 56f, Color.BLACK)
            g.drawText(c.code.removePrefix("CC-"), x, (size.h - pad).toFloat(), Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f; color = Color.BLACK; typeface = Typeface.MONOSPACE })
        }
        // Thermal printers only do black or white: decide here instead of letting the printer app blur it.
        for (y in 0 until b.height) for (x in 0 until b.width) b.setPixel(x, y, if (Color.red(b.getPixel(x, y)) < 150) Color.BLACK else Color.WHITE)
        return b
    }

    private val PRINT_APP = Regex("print\\s*master|phomemo", RegexOption.IGNORE_CASE)

    /** Hands the label to Print Master (the Phomemo app), like DiaLister does. Returns a note for the screen, if any. */
    fun print(ctx: Context, label: Bitmap, name: String): String? {
        val dir = File(ctx.cacheDir, "labels").apply { deleteRecursively(); mkdirs() }
        val f = File(dir, name.replace(Regex("[^\\p{L}\\p{N}-]+"), "-").trim('-').take(40).ifBlank { "label" } + ".png")
        f.outputStream().use { label.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Media.saveToPhotos(ctx, f, "Pictures/Closet Labels", "image/png")
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        fun prep(i: Intent) = i.apply { clipData = ClipData.newUri(ctx.contentResolver, "label", uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK) }
        val pm = ctx.packageManager
        val app = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .firstOrNull { PRINT_APP.containsMatchIn(it.loadLabel(pm).toString()) || PRINT_APP.containsMatchIn(it.activityInfo.packageName) }?.activityInfo?.packageName
        if (app != null) {
            for (i in listOf(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri), Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/png"))) {
                i.setPackage(app)
                if (pm.queryIntentActivities(i, 0).isNotEmpty() && runCatching { ctx.startActivity(prep(i)) }.isSuccess) return null
            }
            pm.getLaunchIntentForPackage(app)?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return "The label is in Photos, in Closet Labels. In Print Master, add a picture and pick it." }
        }
        ctx.startActivity(Intent.createChooser(prep(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)), "Print with…").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return null
    }
}

/** Hands a listing to DiaLister, and draws the cost record picture that can go with it. */
object Handoff {
    const val LISTER = "shop.diasplits.lister"
    const val ACTION = "shop.diasplits.lister.action.ADD_LISTING"

    /** Null when it worked, otherwise what to tell the user. */
    fun send(ctx: Context, listing: org.json.JSONObject, photos: List<File>): String? {
        val uris = ArrayList(photos.map { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", it) })
        val i = Intent(ACTION).setPackage(LISTER).setType("image/jpeg").putExtra("listing", listing.toString()).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (uris.isNotEmpty()) i.clipData = ClipData.newUri(ctx.contentResolver, "photos", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        val pm = ctx.packageManager
        if (pm.queryIntentActivities(i, 0).isEmpty()) {
            return if (runCatching { pm.getPackageInfo(LISTER, 0) }.isSuccess) "Update DiaLister to 1.54 or newer, then send this again." else "DiaLister isn't installed on this phone."
        }
        return runCatching { ctx.startActivity(i) }.exceptionOrNull()?.let { "DiaLister didn't open: ${it.message}" }
    }

    fun costCard(ctx: Context, title: String, lines: List<Pair<Kind, Long>>, from: String): File {
        val w = 1080; val row = 84f; val h = (430 + lines.size * row + 210).toInt().coerceAtLeast(1080)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val g = Canvas(b); g.drawColor(Color.parseColor("#FFF6CC"))
        g.drawRoundRect(36f, 36f, w - 36f, h - 36f, 40f, 40f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        val yellow = Color.parseColor("#FFE485"); g.paw(w - 200f, 62f, 110f, yellow); g.paw(w - 320f, 66f, 80f, yellow)
        val ink = Color.parseColor("#2B1B10"); val font = androidx.core.content.res.ResourcesCompat.getFont(ctx, R.font.bricolage)
        fun paint(size: Float, bold: Boolean = false, col: Int = ink) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = col; typeface = Typeface.create(font, if (bold) Typeface.BOLD else Typeface.NORMAL) }
        g.drawText("What went into this costume", 80f, 130f, paint(44f, col = Color.parseColor("#7E4215")))
        val t = StaticLayout.Builder.obtain(title, 0, title.length, paint(68f, true), w - 160).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build()
        g.put(t, 80f, 165f)
        var y = 420f
        val right = paint(48f).apply { textAlign = Paint.Align.RIGHT }
        for ((k, v) in lines) { g.drawText(k.label, 80f, y, paint(48f)); g.drawText(Money.usd(v), w - 80f, y, right); y += row }
        g.drawRect(80f, y - 36, w - 80f, y - 30, Paint().apply { color = ink })
        y += 56
        g.drawText("Total paid", 80f, y, paint(64f, true)); g.drawText(Money.usd(lines.sumOf { it.second }), w - 80f, y, paint(64f, true).apply { textAlign = Paint.Align.RIGHT })
        if (from.isNotBlank()) g.drawText(from, 80f, y + 76, paint(36f, col = Color.parseColor("#69543F")))
        val f = File(File(ctx.cacheDir, "cards").apply { mkdirs() }, "cost-record.jpg")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        return f
    }
}
