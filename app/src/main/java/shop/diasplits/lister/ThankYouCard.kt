package shop.diasplits.lister

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.location.Geocoder
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A thank-you card to drop in the package: the buyer's name, your shop, and the upcoming show
 * nearest to where the package is going (from the town on the label).
 * Two sizes: 4×6 for the MUNBYN, 40×30 mm for the Phomemo.
 */
object ThankYouCard {
    const val SHOP_URL = "https://diasplits.shop"

    data class Pick(val show: ShowEvent?, val miles: Int?)

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    /** Shows that haven't ended yet and have a date, soonest first. */
    fun upcoming(ctx: Context): List<ShowEvent> {
        val t = today()
        return EventStore.get(ctx).events.value
            .filter { it.startDay.isNotBlank() && it.endDay.ifBlank { it.startDay } >= t }
            .sortedBy { it.startDay }
    }

    /** Place name -> lat/lng, remembered so each town is only looked up once. Blocking. */
    private fun geo(ctx: Context, place: String): Pair<Double, Double>? {
        val key = "geo:" + place.trim().lowercase()
        if (key == "geo:") return null
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        prefs.getString(key, null)?.let { s ->
            if (s == "none") return null
            val (a, b) = s.split(",").map { it.toDouble() }
            return a to b
        }
        val hit = runCatching {
            if (!Geocoder.isPresent()) null
            else @Suppress("DEPRECATION") Geocoder(ctx, Locale.US).getFromLocationName(place, 1)?.firstOrNull()
        }.getOrNull()
        val v = hit?.let { it.latitude to it.longitude }
        // Don't remember a failure caused by being offline; do remember "no such place".
        if (v != null) prefs.edit().putString(key, "${v.first},${v.second}").apply()
        else if (hit == null && Geocoder.isPresent()) prefs.edit().putString(key, "none").apply()
        return v
    }

    private fun miles(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val r = 3958.8
        val dLat = Math.toRadians(b.first - a.first); val dLng = Math.toRadians(b.second - a.second)
        val h = Math.sin(dLat / 2).let { it * it } +
            Math.cos(Math.toRadians(a.first)) * Math.cos(Math.toRadians(b.first)) * Math.sin(dLng / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(h))
    }

    /** The upcoming show closest to the buyer's town; the soonest show if the town can't be found. Blocking. */
    fun pick(ctx: Context, t: ShipTask): Pick {
        val shows = upcoming(ctx)
        if (shows.isEmpty()) return Pick(null, null)
        val home = realPlace(t).takeIf { it.isNotBlank() }?.let { geo(ctx, it) }
            ?: return Pick(shows.first(), null)
        val near = shows.mapNotNull { s -> geo(ctx, s.location)?.let { s to miles(home, it) } }.minByOrNull { it.second }
            ?: return Pick(shows.first(), null)
        return Pick(near.first, near.second.toInt())
    }

    // Stand-ins the app saves when a sale email has no real name or town.
    private val FAKE_BUYER = Regex("^(\\w+ buyer|unknown)${'$'}", RegexOption.IGNORE_CASE)
    fun realBuyer(t: ShipTask): String = t.buyer.trim().takeUnless { it.isBlank() || FAKE_BUYER.matches(it) }.orEmpty()
    fun realPlace(t: ShipTask): String = t.place.trim().takeUnless {
        it.isBlank() || it.startsWith("tracking", true) || it.equals("label added by hand", true)
    }.orEmpty()

    // Buyer usernames from sale notifications: "hayley2614 Sold! …" (Vinted), "…sold an item to @gengarzzz" (Depop).
    private val NOTE_USER = listOf(
        "Vinted" to Regex("^\\s*([A-Za-z0-9._-]{2,30}) (?:Sold!|Shipping label ready)"),
        "Depop" to Regex("sold an item to @([A-Za-z0-9._-]{2,30})"),
    )
    private const val K_USERS = "sale_usernames"

    /** Called for every marketplace notification; keeps buyer usernames from sale ones. */
    fun rememberBuyer(ctx: Context, app: String, time: Long, text: String) {
        val u = NOTE_USER.firstOrNull { it.first == app }?.second?.find(text)?.groupValues?.get(1) ?: return
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val a = runCatching { org.json.JSONArray(prefs.getString(K_USERS, "[]")) }.getOrDefault(org.json.JSONArray())
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (it.optString("u") == u && it.optString("p") == app && Math.abs(it.optLong("t") - time) < 3_600_000) return }
        val keep = org.json.JSONArray()
        val start = maxOf(0, a.length() - 79)
        for (i in start until a.length()) keep.put(a.get(i))
        keep.put(org.json.JSONObject().put("p", app).put("u", u).put("t", time))
        prefs.edit().putString(K_USERS, keep.toString()).apply()
    }

    /** The buyer's username for this sale: the sale notification closest in time (within 6 hours). */
    fun username(ctx: Context, t: ShipTask): String {
        val re = NOTE_USER.firstOrNull { it.first.equals(t.platform, true) }?.second ?: return ""
        val hits = mutableListOf<Pair<Long, String>>()
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        runCatching { org.json.JSONArray(prefs.getString(K_USERS, "[]")) }.getOrNull()?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { o ->
                if (o.optString("p").equals(t.platform, true)) hits += o.optLong("t") to o.optString("u")
            }
        }
        // Older sales: read them back out of the Activity log ("Vinted notification: hayley2614 Sold! …").
        val tag = "${t.platform} notification: "
        ActivityLog.entries.value.forEach { e ->
            if (e.text.startsWith(tag, true)) re.find(e.text.substring(tag.length))?.let { hits += e.time to it.groupValues[1] }
        }
        return hits.filter { Math.abs(it.first - t.soldAt) < 6 * 3_600_000L }
            .minByOrNull { Math.abs(it.first - t.soldAt) }?.second.orEmpty()
    }

    /** First name from the label/sale email, else the buyer's account name, else blank. */
    fun displayName(ctx: Context, t: ShipTask): String {
        val first = realBuyer(t).split(Regex("\\s+")).firstOrNull().orEmpty()
            .replaceFirstChar { it.uppercase() }.takeIf { it.length in 2..20 && !it.contains("@") }.orEmpty()
        return first.ifBlank { username(ctx, t) }
    }

    fun dates(s: ShowEvent): String {
        val inp = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val a = runCatching { inp.parse(s.startDay) }.getOrNull() ?: return ""
        val b = s.endDay.takeIf { it.isNotBlank() && it != s.startDay }?.let { runCatching { inp.parse(it) }.getOrNull() }
        val day = SimpleDateFormat("EEE MMM d", Locale.US)
        val yr = SimpleDateFormat("yyyy", Locale.US).format(b ?: a)
        return if (b == null) "${day.format(a)}, $yr" else "${day.format(a)} – ${day.format(b)}, $yr"
    }

    private fun logo(ctx: Context): Bitmap? = runCatching { BitmapFactory.decodeResource(ctx.resources, R.drawable.ic_launcher_fg) }.getOrNull()

    private fun qr(size: Int): Bitmap {
        val m = MultiFormatWriter().encode(SHOP_URL, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 0))
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (x in 0 until size) for (y in 0 until size) b.setPixel(x, y, if (m[x, y]) Color.BLACK else Color.WHITE)
        return b
    }

    // Thermal printers print black only: draw the logo in grey so it doesn't turn into a black blob.
    private val greyLogo = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }

    private fun text(c: Canvas, s: String, x: Float, y: Float, width: Int, size: Float, bold: Boolean = false, center: Boolean = true): Float {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = size; typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val l = StaticLayout.Builder.obtain(s, 0, s.length, p, width)
            .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL).build()
        c.save(); c.translate(x, y); l.draw(c); c.restore()
        return y + l.height
    }

    /** Draws the card on a 4×6 page (288 × 432 points). */
    private fun draw4x6(ctx: Context, c: Canvas, t: ShipTask, p: Pick) {
        val w = 288f; val m = 18f; val tw = (w - 2 * m).toInt()
        c.drawColor(Color.WHITE)
        var y = 16f
        logo(ctx)?.let { c.drawBitmap(it, null, RectF(w / 2 - 38, y, w / 2 + 38, y + 76), greyLogo); y += 84 }
        val name = displayName(ctx, t)
        y = text(c, if (name.isNotBlank()) "Thank you, $name!" else "Thank you!", m, y, tw, 22f, bold = true) + 4
        y = text(c, "Your order was packed with love by Dia Splits. We hope you enjoy it!", m, y, tw, 11f) + 12
        val line = Paint().apply { color = Color.BLACK; strokeWidth = 1.2f }
        c.drawLine(m + 30, y, w - m - 30, y, line); y += 12
        val s = p.show
        if (s != null) {
            y = text(c, "COME SAY HI IN PERSON", m, y, tw, 10f, bold = true) + 4
            y = text(c, s.name, m, y, tw, 19f, bold = true) + 4
            dates(s).takeIf { it.isNotBlank() }?.let { y = text(c, it, m, y, tw, 12f) + 2 }
            if (s.location.isNotBlank()) y = text(c, s.location, m, y, tw, 12f) + 2
            if (p.miles != null && p.miles in 1..600) y = text(c, "only about ${p.miles} miles from you!", m, y, tw, 11f, bold = true) + 2
            y += 10
        } else {
            y = text(c, "Catch us at conventions near you — follow along for our next show!", m, y, tw, 12f, bold = true) + 12
        }
        // Shop QR in the bottom part
        val q = 92f
        val qy = maxOf(y, 432f - q - 40f)
        c.drawBitmap(qr(q.toInt() * 3), null, RectF(w / 2 - q / 2, qy, w / 2 + q / 2, qy + q), null)
        text(c, "Shop more at diasplits.shop", m, qy + q + 6, tw, 11f, bold = true)
    }

    /** 4×6 PDF for the MUNBYN (or any label app). */
    fun pdf4x6(ctx: Context, t: ShipTask, p: Pick): File {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(288, 432, 1).create())
        draw4x6(ctx, page.canvas, t, p)
        doc.finishPage(page)
        val f = File(File(ctx.cacheDir, "cards").apply { mkdirs() }, "thank-you-${t.soldAt}.pdf")
        FileOutputStream(f).use { doc.writeTo(it) }
        doc.close()
        return f
    }

    /** 40 × 30 mm at 203 dpi (320 × 240) for the Phomemo, same roll as the item tags. */
    fun mini(ctx: Context, t: ShipTask, p: Pick): Bitmap {
        val w = 320; val h = 240
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val q = 92
        c.drawBitmap(qr(q), w - q - 10f, h - q - 10f, null)
        // Logo in the top-right corner, QR code under it.
        val lg = 64f
        logo(ctx)?.let { c.drawBitmap(it, null, RectF(w - lg - 14f, 10f, w - 14f, 10f + lg), greyLogo) }
        val tw = (w - lg - 34).toInt()
        val name = displayName(ctx, t)
        var y = 8f
        y = text(c, if (name.isNotBlank()) "Thank you, $name!" else "Thank you!", 10f, y, tw, 23f, bold = true, center = false) + 4
        val s = p.show
        val left = w - q - 30
        if (s != null) {
            y = text(c, "See us at", 10f, y, left, 17f, center = false)
            y = text(c, s.name, 10f, y, left, 22f, bold = true, center = false) + 2
            val d = dates(s).substringBefore(",")
            val where = s.location.split(",").firstOrNull()?.trim().orEmpty()
            text(c, listOf(d, where).filter { it.isNotBlank() }.joinToString(" · "), 10f, y, left, 16f, center = false)
        } else {
            // No show coming up: a warm note instead.
            y = text(c, "Packed with love by Dia Splits.", 10f, y, left, 17f, bold = true, center = false) + 3
            text(c, "We hope it makes your day! Come say hi at a con soon.", 10f, y, left, 15f, center = false)
        }
        text(c, "diasplits.shop", 10f, h - 28f, left, 17f, bold = true, center = false)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f }
        c.drawRoundRect(3f, 3f, w - 3f, h - 3f, 14f, 14f, border)
        return bmp
    }

    /** Opens the share sheet with the small card; pick Print Master (Phomemo) to print. */
    fun shareMini(ctx: Context, t: ShipTask, p: Pick) {
        val f = File(File(ctx.cacheDir, "cards").apply { mkdirs() }, "thank-you-${t.soldAt}.png")
        FileOutputStream(f).use { mini(ctx, t, p).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val i = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
        i.clipData = ClipData.newUri(ctx.contentResolver, "card", uri)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, "Print thank-you card with…").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
