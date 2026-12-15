package shop.diasplits.lister

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import java.io.File
import java.io.FileOutputStream

/** Barcode labels for items, and finding an item from a scanned code. */
object Barcodes {
    /** The item's code. Same as the SKU the app gives it on your website. */
    fun code(item: Item): String = "DL-" + item.id.take(8).uppercase()

    fun find(items: List<Item>, scanned: String): Item? {
        val c = scanned.trim().uppercase()
        val digits = c.filter { it.isDigit() }
        return items.firstOrNull { code(it) == c } ?: items.firstOrNull { code(it).removePrefix("DL-") == c }
            // The box's own barcode works too (newest listing first if there are several).
            ?: if (digits.length >= 8) items.filter { it.barcode.isNotBlank() && it.barcode.trimStart('0') == digits.trimStart('0') }
                .sortedWith(compareBy<Item> { it.sold }.thenByDescending { it.createdAt }).firstOrNull() else null
    }

    /** Label size: 40 × 30 mm at 203 dpi (Phomemo M110). One size for every label, so there's no swapping rolls. */
    private const val W = 320
    private const val H = 240

    fun label(item: Item): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val pad = 14f

        // Price, top right
        val pricePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = 40f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val price = item.price.takeIf { it.isNotBlank() }?.let { "$" + it.removeSuffix(".00") } ?: ""
        c.drawText(price, W - pad, pad + 36f, pricePaint)
        val priceW = pricePaint.measureText(price) + if (price.isNotEmpty()) 12f else 0f

        // Full item name: shrink the text and use up to 3 lines so it fits; only cut the end off if it still doesn't.
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titleW = (W - 2 * pad - priceW).toInt().coerceAtLeast(120)
        val shown = item.title.ifBlank { item.tagName.ifBlank { "Item" } }
        val maxH = 64f // space above the barcode
        var layout: StaticLayout? = null
        var size = 22f
        while (size >= 14f) {
            tp.textSize = size
            val l = StaticLayout.Builder.obtain(shown, 0, shown.length, tp, titleW).setIncludePad(false).build()
            if (l.height <= maxH) { layout = l; break }
            size -= 1f
        }
        if (layout == null) {
            tp.textSize = 14f
            val lines = (maxH / (tp.fontSpacing)).toInt().coerceAtLeast(1)
            layout = StaticLayout.Builder.obtain(shown, 0, shown.length, tp, titleW)
                .setIncludePad(false).setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).build()
        }
        c.save(); c.translate(pad, pad - 2f); layout!!.draw(c); c.restore()

        // Barcode
        val code = code(item)
        val top = 80f
        val barH = 110
        // The bars encode the code without "DL-" so each bar can be drawn thicker on the narrow label
        // (scanning still finds the item either way). Bars are whole pixels wide for clean thermal printing.
        val m = MultiFormatWriter().encode(
            code.removePrefix("DL-"), BarcodeFormat.CODE_128, 0, 1, mapOf(EncodeHintType.MARGIN to 0),
        )
        val avail = W - 2 * pad.toInt() - 8
        val scale = (avail / m.width).coerceAtLeast(1)
        val bar = Paint().apply { color = Color.BLACK }
        val offX = (W - m.width * scale) / 2f
        for (x in 0 until m.width) if (m.get(x, 0)) c.drawRect(offX + x * scale, top, offX + (x + 1) * scale, top + barH, bar)

        // Code text
        val codePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = 22f; textAlign = Paint.Align.CENTER; typeface = Typeface.MONOSPACE
        }
        c.drawText(code, W / 2f, top + barH + 30f, codePaint)
        return bmp
    }

    /** A 40 × 30 mm price tag for the front of the wrap: flower + DIA SPLITS, the item name, and the price as big as it fits. */
    fun priceTag(ctx: Context, item: Item): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

        // Header: solid flower icon + shop name
        runCatching {
            val src = android.graphics.BitmapFactory.decodeResource(ctx.resources, R.drawable.logo_flower)
            c.drawBitmap(Bitmap.createScaledBitmap(src, 52, 52, true), 12f, 10f, null)
        }
        val brand = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 32f; typeface = bold }
        while (brand.measureText("DIA SPLITS") > W - 72f - 12f && brand.textSize > 20f) brand.textSize -= 1f
        c.drawText("DIA SPLITS", 72f, 47f, brand)

        // Short name, one line, shrunk to fit before cutting off
        val np = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 22f; typeface = bold }
        val full = item.tagName.ifBlank { item.title.ifBlank { "Item" } }
        while (np.measureText(full) > W - 28f && np.textSize > 15f) np.textSize -= 1f
        val name = TextUtils.ellipsize(full, np, W - 28f, TextUtils.TruncateAt.END).toString()
        c.drawText(name, 14f, 87f, np)

        // Price: as large as fits the bottom area
        val price = item.price.takeIf { it.isNotBlank() }?.let { "$" + it.removeSuffix(".00") } ?: ""
        val areaTop = 96f; val areaH = 132f; val maxW = W - 28f
        val pp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; typeface = bold; textAlign = Paint.Align.CENTER }
        val r = android.graphics.Rect()
        var size = 220f
        while (size > 30f) {
            pp.textSize = size
            pp.getTextBounds(price, 0, price.length, r)
            if (r.width() <= maxW && r.height() <= areaH) break
            size -= 4f
        }
        pp.getTextBounds(price, 0, price.length, r)
        val baseline = areaTop + (areaH - r.height()) / 2f - r.top
        c.drawText(price, W / 2f, baseline, pp)

        // Rounded border
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f }
        c.drawRoundRect(3f, 3f, W - 3f, H - 3f, 16f, 16f, border)
        return bmp
    }

    /** Fills in missing short tag names with the AI, in batches (falls back to a trimmed title). Blocking: run off the main thread. */
    fun ensureTagNames(store: Store, items: List<Item>): List<Item> {
        val missing = items.filter { it.tagName.isBlank() }
        val ai = mutableMapOf<String, String>()
        if (missing.isNotEmpty() && Gemini.configured(store)) {
            missing.chunked(30).forEach { chunk ->
                runCatching { ai.putAll(Gemini.shortNames(store, chunk)) }
            }
        }
        return items.map { item ->
            if (item.tagName.isNotBlank()) return@map item
            val name = ai[item.id]?.ifBlank { null }
                ?: item.title.split(" - ", " | ", " – ").take(2).joinToString(" · ").take(28)
            store.update(item.id) { it.copy(tagName = name) } ?: item.copy(tagName = name)
        }
    }

    /**
     * A mini tag for small items like keychains: QR code + price + short name on one 40 × 30 mm label.
     * Market mode scans the QR code the same as a barcode.
     */
    fun miniTag(ctx: Context, item: Item): Bitmap {
        val w = 320; val h = 240
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

        // QR code on the left
        val qr = 150
        val m = MultiFormatWriter().encode(code(item), BarcodeFormat.QR_CODE, qr, qr, mapOf(EncodeHintType.MARGIN to 0))
        val ink = Paint().apply { color = Color.BLACK }
        val qx = 12f; val qy = 14f
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y)) c.drawRect(qx + x, qy + y, qx + x + 1, qy + y + 1, ink)

        // Code under the QR
        val cp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 17f; typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER }
        c.drawText(code(item), qx + qr / 2f, qy + qr + 22f, cp)

        // Price on the right, as big as fits
        val right = qx + qr + 10f
        val areaW = w - right - 10f
        val price = item.price.takeIf { it.isNotBlank() }?.let { "$" + it.removeSuffix(".00") } ?: ""
        val pp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; typeface = bold; textAlign = Paint.Align.CENTER }
        val r = android.graphics.Rect()
        var size = 90f
        while (size > 24f) { pp.textSize = size; pp.getTextBounds(price, 0, price.length, r); if (r.width() <= areaW && r.height() <= 80) break; size -= 3f }
        pp.getTextBounds(price, 0, price.length, r)
        c.drawText(price, right + areaW / 2f, 24f + (80 - r.height()) / 2f - r.top, pp)

        // Short name, up to 4 lines under the price
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 17f; typeface = bold }
        val name = item.tagName.ifBlank { item.title.ifBlank { "Item" } }
        val layout = StaticLayout.Builder.obtain(name, 0, name.length, tp, areaW.toInt())
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false)
            .setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()
        c.save(); c.translate(right, 120f); layout.draw(c); c.restore()

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f }
        c.drawRoundRect(3f, 3f, w - 3f, h - 3f, 14f, 14f, border)
        return bmp
    }

    enum class Kind { BARCODE, PRICE, BOTH, MINI }

    /** Saves labels as images and opens the share sheet. Pick Print Master (the Phomemo app) to print. */
    fun share(ctx: Context, items: List<Item>, kind: Kind = Kind.BARCODE) {
        if (items.isEmpty()) return
        val dir = File(ctx.cacheDir, "labels").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val uris = ArrayList<Uri>()
        fun save(name: String, b: Bitmap) {
            val f = File(dir, name)
            FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            uris += FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            // Keep a copy in the phone's photos: Pictures/DiaLister Labels
            Images.saveToGallery(ctx, f.absolutePath, "Pictures/DiaLister Labels", name, "image/png")
        }
        items.forEach { item ->
            // Friendly file names, e.g. "Miku · Luminasta 16th - price tag - DL-3F9A21BC.png"
            val nm = item.tagName.ifBlank { item.title }.replace(Regex("[^A-Za-z0-9 ._-]"), " ").replace(Regex("\\s+"), " ").trim().take(40).ifBlank { "Item" }
            when (kind) {
                Kind.MINI -> save("$nm - mini tag - ${code(item)}.png", miniTag(ctx, item))
                else -> {
                    if (kind != Kind.BARCODE) save("$nm - price tag - ${code(item)}.png", priceTag(ctx, item))
                    if (kind != Kind.PRICE) save("$nm - barcode - ${code(item)}.png", label(item))
                }
            }
        }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        intent.type = "image/png"
        intent.clipData = ClipData.newUri(ctx.contentResolver, "labels", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(intent, "Print labels with…").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
