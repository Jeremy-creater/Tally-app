package app.tally.core.stats

/** 万分比的显示文字：9727 → "97.27%"，10000 → "100.00%"。只用整数运算。 */
object PercentText {
    fun ofBasisPoints(bp: Int): String {
        require(bp in 0..BasisPoints.WHOLE) { "basis points out of range: $bp" }
        val whole = bp / 100
        val frac = bp % 100
        return "$whole.${frac.toString().padStart(2, '0')}%"
    }


    /** 整数百分比的显示文字：有金额但分到 0 的写 "<1%"。 */
    fun ofWhole(percent: Int, cents: Long): String = if (percent == 0 && cents > 0) "<1%" else "$percent%"
}
