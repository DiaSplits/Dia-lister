package shop.diasplits.lister.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Hand-drawn kawaii doodle look: wobbly sketched outline, stitched inner line, little stickers. */
object DoodleInk {
    val line = Color(0xFFA8235A)
    val stitch = Color(0xFFEE7FA5)
    val heart = Color(0xFFF7A8C0)
    val star = Color(0xFFFFE38A)
    val bow = Color(0xFFF48FB1)
}

/** A rounded rectangle traced like a pen line: it wobbles a little, like it was drawn by hand. */
private fun wobblyRect(w: Float, h: Float, inset: Float, corner: Float, wobble: Float, seed: Int, step: Float): Path {
    val base = Path().apply {
        addRoundRect(RoundRect(inset, inset, w - inset, h - inset, CornerRadius(corner, corner)))
    }
    val pm = PathMeasure().apply { setPath(base, false) }
    val len = pm.length
    val n = (len / step).toInt().coerceAtLeast(24)
    val pts = (0 until n).map { i ->
        val d = len * i / n
        val p = pm.getPosition(d)
        val t = pm.getTangent(d)
        val k = i.toFloat() / n * 2f * PI.toFloat()
        val off = wobble * (0.6f * sin(k * 7f + seed) + 0.4f * sin(k * 13f + seed * 2.3f))
        Offset(p.x - t.y * off, p.y + t.x * off)
    }
    return Path().apply {
        val m0 = (pts.last() + pts[0]) / 2f
        moveTo(m0.x, m0.y)
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            val mid = (a + b) / 2f
            quadraticTo(a.x, a.y, mid.x, mid.y)
        }
        close()
    }
}

fun DrawScope.doodleHeart(c: Offset, size: Float, fill: Color = DoodleInk.heart, line: Color = DoodleInk.line, tilt: Float = -12f) {
    val s = size / 2f
    val p = Path().apply {
        moveTo(c.x, c.y + s * 0.9f)
        cubicTo(c.x - s * 1.3f, c.y + s * 0.1f, c.x - s * 0.9f, c.y - s * 1.05f, c.x, c.y - s * 0.35f)
        cubicTo(c.x + s * 0.9f, c.y - s * 1.05f, c.x + s * 1.3f, c.y + s * 0.1f, c.x, c.y + s * 0.9f)
        close()
    }
    rotate(tilt, c) {
        drawPath(p, fill)
        drawPath(p, line, style = Stroke(width = size * 0.11f, join = StrokeJoin.Round))
        // tiny shine
        drawCircle(Color.White.copy(alpha = 0.9f), radius = size * 0.08f, center = Offset(c.x - s * 0.45f, c.y - s * 0.35f))
    }
}

fun DrawScope.doodleSparkle(c: Offset, size: Float, fill: Color = DoodleInk.star, line: Color = DoodleInk.line) {
    val r = size / 2f
    val p = Path().apply {
        moveTo(c.x, c.y - r)
        quadraticTo(c.x + r * 0.12f, c.y - r * 0.12f, c.x + r, c.y)
        quadraticTo(c.x + r * 0.12f, c.y + r * 0.12f, c.x, c.y + r)
        quadraticTo(c.x - r * 0.12f, c.y + r * 0.12f, c.x - r, c.y)
        quadraticTo(c.x - r * 0.12f, c.y - r * 0.12f, c.x, c.y - r)
        close()
    }
    drawPath(p, fill)
    drawPath(p, line, style = Stroke(width = size * 0.08f, join = StrokeJoin.Round))
}

fun DrawScope.doodleBow(c: Offset, size: Float) {
    val w = size / 2f
    val sw = size * 0.06f
    fun loop(dir: Float) = Path().apply {
        moveTo(c.x, c.y)
        cubicTo(c.x + dir * w * 0.5f, c.y - w * 0.75f, c.x + dir * w * 1.05f, c.y - w * 0.55f, c.x + dir * w, c.y)
        cubicTo(c.x + dir * w * 1.05f, c.y + w * 0.55f, c.x + dir * w * 0.5f, c.y + w * 0.6f, c.x, c.y)
        close()
    }
    fun tail(dir: Float) = Path().apply {
        moveTo(c.x, c.y)
        lineTo(c.x + dir * w * 0.45f, c.y + w * 0.95f)
        lineTo(c.x + dir * w * 0.2f, c.y + w * 0.85f)
        lineTo(c.x + dir * w * 0.05f, c.y + w * 1.0f)
        close()
    }
    for (d in listOf(-1f, 1f)) {
        drawPath(tail(d), DoodleInk.bow); drawPath(tail(d), DoodleInk.line, style = Stroke(sw, join = StrokeJoin.Round))
    }
    for (d in listOf(-1f, 1f)) {
        val l = loop(d)
        drawPath(l, DoodleInk.bow); drawPath(l, DoodleInk.line, style = Stroke(sw, join = StrokeJoin.Round))
        // little fold line in each loop
        drawLine(DoodleInk.line, Offset(c.x + d * w * 0.3f, c.y - w * 0.12f), Offset(c.x + d * w * 0.6f, c.y - w * 0.22f), sw * 0.8f, StrokeCap.Round)
    }
    drawCircle(DoodleInk.bow, radius = w * 0.22f, center = c)
    drawCircle(DoodleInk.line, radius = w * 0.22f, center = c, style = Stroke(sw))
}

/** Tiny dots/dashes doodled around something, like pen sparkles. */
private fun DrawScope.doodleTwinkle(c: Offset, size: Float) {
    val sw = size * 0.16f
    for (i in 0 until 3) {
        val a = (-70f + i * 35f) * PI.toFloat() / 180f
        val s = Offset(c.x + cos(a) * size * 0.35f, c.y + sin(a) * size * 0.35f)
        val e = Offset(c.x + cos(a) * size * 0.75f, c.y + sin(a) * size * 0.75f)
        drawLine(DoodleInk.line, s, e, sw, StrokeCap.Round)
    }
}

/**
 * Hand-drawn doodle frame. Draws over whatever it's attached to, and the stickers poke out past the edges,
 * so leave a little room around it.
 */
fun Modifier.doodleFrame(
    corner: Dp = 28.dp,
    seed: Int = 3,
    stickers: Boolean = true,
    stitched: Boolean = true,
    lineWidth: Dp = 2.6.dp,
): Modifier = drawWithContent {
    drawContent()
    val w = size.width
    val h = size.height
    val lw = lineWidth.toPx()
    val c = corner.toPx()
    val wob = 1.4.dp.toPx()
    // Stitching just inside the edge.
    if (stitched) {
        drawPath(
            wobblyRect(w, h, 7.dp.toPx(), (c - 6.dp.toPx()).coerceAtLeast(4f), wob * 0.5f, seed + 5, 9.dp.toPx()),
            DoodleInk.stitch,
            style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))),
        )
    }
    // Main pen line, plus a fainter second pass so it looks sketched.
    drawPath(wobblyRect(w, h, lw / 2, c, wob, seed, 10.dp.toPx()), DoodleInk.line, style = Stroke(lw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(wobblyRect(w, h, lw / 2 + 1.dp.toPx(), c, wob * 1.3f, seed + 11, 14.dp.toPx()), DoodleInk.line.copy(alpha = 0.35f), style = Stroke(lw * 0.45f, cap = StrokeCap.Round))
    if (stickers) {
        val u = 1.dp.toPx()
        doodleBow(Offset(w / 2f, 2 * u), 46 * u)
        doodleHeart(Offset(w - 16 * u, 14 * u), 30 * u, tilt = 14f)
        doodleSparkle(Offset(w - 42 * u, 2 * u), 16 * u)
        doodleSparkle(Offset(14 * u, h - 12 * u), 20 * u)
        doodleTwinkle(Offset(28 * u, h - 22 * u), 14 * u)
        doodleHeart(Offset(30 * u, h - 2 * u), 13 * u, tilt = -18f)
    }
}

/** Smaller frame for the little stat boxes: wobbly outline and one tiny heart. */
fun Modifier.doodleChip(seed: Int, heart: Boolean = true): Modifier = drawWithContent {
    drawContent()
    val lw = 2.dp.toPx()
    drawPath(
        wobblyRect(size.width, size.height, lw / 2, 18.dp.toPx(), 1.1.dp.toPx(), seed, 8.dp.toPx()),
        DoodleInk.line, style = Stroke(lw, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    if (heart) doodleHeart(Offset(size.width - 12.dp.toPx(), 12.dp.toPx()), 15.dp.toPx(), tilt = 12f)
}

@Suppress("unused") private fun dist(a: Offset, b: Offset) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))
