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
        return items.firstOrNull { code(it) == c } ?: items.firstOrNull { code(it).removePrefix("DL-") == c }
    }

    /** Label size: 50 × 30 mm at 203 dpi, the Phomemo M110's common label. The printer app scales it for other sizes. */
    private const val W = 400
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

        // Title, up to 2 lines
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = 22f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titleW = (W - 2 * pad - priceW).toInt().coerceAtLeast(120)
        val layout = StaticLayout.Builder.obtain(item.title.ifBlank { "Item" }, 0, item.title.ifBlank { "Item" }.length, tp, titleW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
        c.save(); c.translate(pad, pad); layout.draw(c); c.restore()

        // Barcode
        val code = code(item)
        val top = 80f
        val barH = 110
        val m = MultiFormatWriter().encode(
            code, BarcodeFormat.CODE_128, W - 2 * pad.toInt(), barH, mapOf(EncodeHintType.MARGIN to 0),
        )
        val bar = Paint().apply { color = Color.BLACK }
        val offX = (W - m.width) / 2f
        for (x in 0 until m.width) if (m.get(x, 0)) c.drawRect(offX + x, top, offX + x + 1, top + barH, bar)

        // Code text
        val codePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = 22f; textAlign = Paint.Align.CENTER; typeface = Typeface.MONOSPACE
        }
        c.drawText(code, W / 2f, top + barH + 30f, codePaint)
        return bmp
    }

    /** A price tag for the front of the wrap: your logo, the item name and a big price. Same 50 × 30 mm size. */
    fun priceTag(ctx: Context, item: Item): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val pad = 12f

        // Logo on the left, converted to black and white so it prints cleanly on thermal labels
        val logoSize = 150
        runCatching {
            val src = android.graphics.BitmapFactory.decodeResource(ctx.resources, R.drawable.ic_launcher_fg)
            val scaled = Bitmap.createScaledBitmap(src, logoSize, logoSize, true)
            val bw = Bitmap.createBitmap(logoSize, logoSize, Bitmap.Config.ARGB_8888)
            for (y in 0 until logoSize) for (x in 0 until logoSize) {
                val p = scaled.getPixel(x, y)
                val lum = (0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p))
                bw.setPixel(x, y, if (lum < 200) Color.BLACK else Color.WHITE)
            }
            c.drawBitmap(bw, pad - 6f, (H - logoSize) / 2f - 10f, null)
        }

        val left = pad + logoSize + 2f
        val textW = (W - left - pad).toInt()

        // Item name, up to 3 lines
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = 21f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val name = item.title.ifBlank { "Item" }
        val layout = StaticLayout.Builder.obtain(name, 0, name.length, tp, textW)
            .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).build()
        c.save(); c.translate(left, pad + 4f); layout.draw(c); c.restore()

        // Big price at the bottom right
        val price = item.price.takeIf { it.isNotBlank() }?.let { "$" + it.removeSuffix(".00") } ?: ""
        val pp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textAlign = Paint.Align.RIGHT
            textSize = 76f
            while (measureText(price) > textW && textSize > 30f) textSize -= 4f
        }
        c.drawText(price, W - pad, H - pad - 8f, pp)

        // Thin rounded border
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f }
        c.drawRoundRect(4f, 4f, W - 4f, H - 4f, 18f, 18f, border)
        return bmp
    }

    enum class Kind { BARCODE, PRICE, BOTH }

    /** Saves labels as images and opens the share sheet. Pick Print Master (the Phomemo app) to print. */
    fun share(ctx: Context, items: List<Item>, kind: Kind = Kind.BARCODE) {
        if (items.isEmpty()) return
        val dir = File(ctx.cacheDir, "labels").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val uris = ArrayList<Uri>()
        fun save(name: String, b: Bitmap) {
            val f = File(dir, name)
            FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            uris += FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        }
        items.forEach { item ->
            if (kind != Kind.BARCODE) save("price-${code(item)}.png", priceTag(ctx, item))
            if (kind != Kind.PRICE) save("barcode-${code(item)}.png", label(item))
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
