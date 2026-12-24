package app.tally.core.invest

import java.math.BigInteger

/** 图上的一个价格点：[at] 毫秒时间，[priceE8] 价格 × 1e8。 */
data class PricePoint(val at: Long, val priceE8: Long)

/** 归一化坐标，都是 0..10000 的整数（x 是时间，y 是价格，0 在左/下）。界面画图时才换成浮点。 */
data class ChartXY(val x: Int, val y: Int)

/** [points] 与输入同序；[costY] 是成本线的高度，没给成本时为 null。 */
data class ChartScale(val points: List<ChartXY>, val costY: Int?)

/**
 * 标的页价格走势图的坐标（L7）：纵轴范围取所有价格和成本的最小值到最大值，最小值在 0、最大值在 10000；
 * 横轴按时间。范围为 0（只有一个值或全都相等）时放在正中 5000。四舍五入，0.5 进位；全程整数。
 */
object PriceChartScale {
    const val MAX: Int = 10_000
    private const val MID: Int = MAX / 2

    /** 没有价格点时返回 null（不画图）。 */
    fun of(points: List<PricePoint>, costE8: Long?): ChartScale? {
        if (points.isEmpty()) return null
        val values = points.map { it.priceE8 } + listOfNotNull(costE8)
        val yLo = values.min()
        val yHi = values.max()
        val tLo = points.minOf { it.at }
        val tHi = points.maxOf { it.at }
        return ChartScale(
            points = points.map { ChartXY(scale(it.at, tLo, tHi), scale(it.priceE8, yLo, yHi)) },
            costY = costE8?.let { scale(it, yLo, yHi) },
        )
    }

    private fun scale(v: Long, lo: Long, hi: Long): Int {
        if (hi == lo) return MID
        val num = BigInteger.valueOf(v).subtract(BigInteger.valueOf(lo)).multiply(BigInteger.valueOf(MAX.toLong()))
        val den = BigInteger.valueOf(hi).subtract(BigInteger.valueOf(lo))
        // lo ≤ v ≤ hi, so 0 ≤ num/den ≤ MAX: round half up in non-negative integers.
        return num.shiftLeft(1).add(den).divide(den.shiftLeft(1)).toInt()
    }
}
