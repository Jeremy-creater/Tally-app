package app.tally.core.stats

import java.math.BigInteger

/**
 * 柱状图的高度：同一组里最大的值是 1000（千分比），其余按比例向下取整。
 * 不是 0 的值至少是 1，免得小金额看不见。要放在一起比较的值（收入和支出）一次传进来。
 */
object BarScale {
    private val FULL = BigInteger.valueOf(1000)

    fun heights(values: List<Long>): List<Int> {
        val max = BigInteger.valueOf(values.maxOrNull() ?: 0)
        return values.map { v ->
            if (v <= 0) 0 else (BigInteger.valueOf(v) * FULL / max).toInt().coerceAtLeast(1)
        }
    }
}
