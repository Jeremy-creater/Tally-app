package app.tally.core.invest

/**
 * 一个标的的持仓指标（F12-4，M7 取舍 D3/D8），全是整数，四舍五入都是 0.5 远离 0：
 * - [dilutedCostE8]：摊薄成本 = round(N × 1e12 / Q)。Q = 0 时 null；N < 0 时是负数，照实显示不截成 0。
 * - [marketValueMinor]：市值 = round(Q × 现价 / 1e12)。Q = 0 时是 0；Q > 0 但没有现价（[CurrentPrice.None]）时 null。
 * - [plMinor]：浮动盈亏 = 市值 − N；市值未知时 null。
 * - [returnBp]：收益率（0.01% 为单位）= round(盈亏 × 10000 / N)；N ≤ 0 或市值未知时 null。
 * 结果放不进 Long（远超单笔上限的极端数据）时对应的值也是 null，不崩溃。
 * [price] 原样带出，界面据此标“用成交价”。
 */
data class HoldingMetrics(
    val position: Position,
    val price: CurrentPrice,
    val dilutedCostE8: Long?,
    val marketValueMinor: Long?,
    val plMinor: Long?,
    val returnBp: Long?,
) {
    companion object {
        fun of(position: Position, price: CurrentPrice): HoldingMetrics {
            val q = position.qtyE8
            val n = position.netInvestedMinor
            val mv = when {
                q == 0L -> 0L
                price is CurrentPrice.Entered -> InvestRounding.marketValue(q, price.priceE8)
                price is CurrentPrice.TradeFallback -> InvestRounding.marketValue(q, price.priceE8)
                else -> null
            }
            val pl = mv?.let { minusOrNull(it, n) }
            val ret = pl?.let { InvestRounding.returnBp(it, n) }
            return HoldingMetrics(position, price, InvestRounding.dilutedCostE8(n, q), mv, pl, ret)
        }

        private fun minusOrNull(a: Long, b: Long): Long? = try {
            Math.subtractExact(a, b)
        } catch (_: ArithmeticException) {
            null
        }
    }
}
