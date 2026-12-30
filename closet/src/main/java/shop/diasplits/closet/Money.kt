package shop.diasplits.closet

import java.util.Locale

/** Money is kept in hundredths of a unit (cents), in every currency, so sums are exact. */
object Money {
    /** "US $1,234.50", "12,34 €", "¥1,980" -> hundredths. Null if there's no number. */
    fun parse(raw: String): Long? {
        var s = raw.filter { it.isDigit() || it == '.' || it == ',' || it == '-' }.trim('.', ',')
        val neg = s.startsWith("-")
        s = s.replace("-", "")
        if (s.none { it.isDigit() }) return null
        val dot = s.lastIndexOf('.'); val comma = s.lastIndexOf(',')
        // A comma is a decimal point only when it's the last separator and 1-2 digits follow it ("12,34").
        val dec = when {
            dot > comma -> dot
            comma > dot && s.length - comma - 1 in 1..2 -> comma
            else -> -1
        }
        val whole = (if (dec >= 0) s.substring(0, dec) else s).filter { it.isDigit() }.ifEmpty { "0" }
        val frac = if (dec >= 0) s.substring(dec + 1).filter { it.isDigit() } else ""
        val v = runCatching { java.math.BigDecimal("$whole.${frac.ifEmpty { "0" }}").movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact() }.getOrNull() ?: return null
        return if (neg) -v else v
    }

    fun usd(c: Long): String = (if (c < 0) "-" else "") + "$" + String.format(Locale.US, "%,d.%02d", Math.abs(c) / 100, Math.abs(c) % 100)

    fun show(c: Long, currency: String): String =
        if (currency == "USD") usd(c) else String.format(Locale.US, "%,.2f", c / 100.0).removeSuffix(".00") + " " + currency

    /** For text boxes: 1250 -> "12.50", 0 -> "". */
    fun plain(c: Long): String = if (c == 0L) "" else java.math.BigDecimal.valueOf(c, 2).toPlainString()

    /** Splits [total] in proportion to [weights] so the parts add up to exactly [total]. */
    fun split(total: Long, weights: List<Long>): List<Long> {
        if (weights.isEmpty()) return emptyList()
        val w = weights.map { it.coerceAtLeast(0) }.let { if (it.sum() == 0L) it.map { 1L } else it }
        val sum = w.sum()
        val out = LongArray(w.size)
        var used = 0L; var seen = 0L
        for (i in w.indices) {
            seen += w[i]
            val upTo = Math.floorDiv(Math.multiplyExact(total, seen), sum)
            out[i] = upTo - used
            used = upTo
        }
        return out.toList()
    }
}
