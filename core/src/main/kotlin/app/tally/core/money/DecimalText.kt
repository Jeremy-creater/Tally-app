package app.tally.core.money

import java.math.BigInteger

/** 定点小数解析结果（内部用）：成功时是放大 10^scale 后的整数。 */
internal sealed interface Scaled {
    data class Value(val scaled: Long) : Scaled
    data object Empty : Scaled
    data object NotPositive : Scaled
    data object TooManyDecimals : Scaled
    data object NotANumber : Scaled
    data object OverCap : Scaled
}

/** 纯整数运算的定点小数读写，金额（2 位）、汇率（6 位）和投资的数量（8 位）、价格（8 位）、费用（2 位）共用。 */
internal object DecimalText {
    private val SHAPE = Regex("""^(\d*)(?:\.(\d*))?$""")

    /** 全角数字和全角句点换成半角。 */
    private fun normalize(text: String): String = buildString(text.length) {
        for (ch in text) {
            append(
                when (ch) {
                    in '０'..'９' -> '0' + (ch - '０')
                    '．' -> '.'
                    else -> ch
                },
            )
        }
    }

    fun parse(text: String, scale: Int, cap: Long): Scaled {
        val s = normalize(text).trim()
        if (s.isEmpty()) return Scaled.Empty
        val negative = s.startsWith('-')
        val body = if (negative) s.substring(1) else s
        val m = SHAPE.matchEntire(body) ?: return Scaled.NotANumber
        val intPart = m.groupValues[1]
        val fracPart = m.groupValues[2]
        if (intPart.isEmpty() && fracPart.isEmpty()) return Scaled.NotANumber
        if (fracPart.length > scale) return Scaled.TooManyDecimals
        if (negative) return Scaled.NotPositive

        val intDigits = intPart.trimStart('0')
        // More than 19 integer digits is above Long.MAX, so over any cap; this only keeps the BigInteger small.
        if (intDigits.length > 19) return Scaled.OverCap
        // Exact arithmetic: at scale 8 a 12-digit integer part already overflows Long, so no Long products here.
        val whole = if (intDigits.isEmpty()) BigInteger.ZERO else BigInteger(intDigits)
        val frac = BigInteger(fracPart.padEnd(scale, '0').ifEmpty { "0" })
        val value = whole.multiply(BigInteger.TEN.pow(scale)).add(frac)
        return when {
            value.signum() == 0 -> Scaled.NotPositive
            value > BigInteger.valueOf(cap) -> Scaled.OverCap
            else -> Scaled.Value(value.toLong())
        }
    }

    fun format(value: Long, scale: Int): String {
        var unit = 1L
        repeat(scale) { unit *= 10 }
        val whole = value / unit
        val frac = value % unit
        val sign = if (value < 0) "-" else ""
        val wholeAbs = if (whole < 0) -whole else whole
        val fracAbs = if (frac < 0) -frac else frac
        return "$sign$wholeAbs." + fracAbs.toString().padStart(scale, '0')
    }
}
