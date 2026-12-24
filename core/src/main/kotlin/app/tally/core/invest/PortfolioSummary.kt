package app.tally.core.invest

/** 一个标的的全部原始数据：交易和填过的现价。[sortOrder] 是组合里的手动排序（小的在前）。 */
data class SecurityHistory(
    val securityId: Long,
    val sortOrder: Int,
    val trades: List<Trade>,
    val prices: List<PriceEntry>,
)

/** 持仓栏的一行。 */
data class HoldingRow(val securityId: Long, val metrics: HoldingMetrics)

/**
 * 已清仓栏的一行：所有轮次的已实现盈亏合计，和 [lastSellAt] 最后一笔卖出的时间。
 * 从没持有过、只有现金分红的标的也在这一栏：[fromDividend] 为 true，[lastSellAt] 是最后一笔现金分红的时间。
 */
data class ClosedRow(val securityId: Long, val realizedTotalMinor: Long, val lastSellAt: Long, val fromDividend: Boolean = false)

/**
 * 一个组合的汇总（F12-4、F12-8，M7 取舍 D8/D18），金额都是组合币种的分：
 * - [marketValueMinor]：有现价的持仓市值之和（没有现价的不算，[hasUnpriced] 为 true）。
 * - [netInvestedMinor]：所有标的 N 之和；[plMinor] = 市值合计 − N 合计。
 * - [returnBp]：round(盈亏 × 10000 / N 合计)，0.5 远离 0；N 合计 ≤ 0 时 null。
 * - [realizedAllMinor]：所有标的、所有轮次的已实现盈亏之和。
 * - [holdings]：Q > 0 的标的，按市值从大到小；市值相同按 (sortOrder, id)；没有现价的排最后（也按 (sortOrder, id)）。
 * - [closed]：Q = 0 且有过交易的标的，按 [ClosedRow.lastSellAt] 最近的在前；同一时间按 id。
 * - [noTrade]：没有交易的标的 id，按 (sortOrder, id)。
 * 三栏正好把所有标的分开，不重不漏。
 */
data class PortfolioSummary(
    val marketValueMinor: Long,
    val netInvestedMinor: Long,
    val plMinor: Long,
    val returnBp: Long?,
    val realizedAllMinor: Long,
    val holdings: List<HoldingRow>,
    val closed: List<ClosedRow>,
    val noTrade: List<Long>,
    val hasUnpriced: Boolean,
) {
    companion object {
        /**
         * 存下来的交易已经校验过；交易重放不通，或混进了别的标的的交易，是调用方的错，抛 IllegalArgumentException。
         * 合计超出 Long 时抛 ArithmeticException（远超单笔上限，实际到不了）。
         */
        fun of(securities: List<SecurityHistory>): PortfolioSummary {
            val sortOrder = securities.associate { it.securityId to it.sortOrder }
            val open = mutableListOf<HoldingRow>()
            val closed = mutableListOf<ClosedRow>()
            val noTrade = mutableListOf<SecurityHistory>()
            var mvSum = 0L
            var nSum = 0L
            var realized = 0L
            for (s in securities) {
                require(s.trades.all { it.securityId == s.securityId }) { "security ${s.securityId}: foreign trade" }
                val position = when (val r = PositionReplay.of(s.trades)) {
                    is ReplayResult.Ok -> r.position
                    is SellExceedsHolding -> throw IllegalArgumentException("security ${s.securityId}: $r")
                }
                nSum = Math.addExact(nSum, position.netInvestedMinor)
                realized = Math.addExact(realized, position.realizedTotalMinor)
                when {
                    s.trades.isEmpty() -> noTrade += s
                    position.qtyE8 == 0L -> {
                        val lastSell = s.trades.filter { it.type == TradeType.SELL }.maxOfOrNull { it.occurredAt }
                        closed += ClosedRow(
                            s.securityId,
                            position.realizedTotalMinor,
                            // 没卖过又没有持仓，只能是只记过现金分红
                            lastSell ?: s.trades.filter { it.type == TradeType.CASH_DIVIDEND }.maxOf { it.occurredAt },
                            fromDividend = lastSell == null,
                        )
                    }
                    else -> {
                        val m = HoldingMetrics.of(position, PriceSource.latest(s.prices, position))
                        m.marketValueMinor?.let { mvSum = Math.addExact(mvSum, it) }
                        open += HoldingRow(s.securityId, m)
                    }
                }
            }
            val holdingOrder = compareBy<HoldingRow>(
                { it.metrics.marketValueMinor == null },
                { -(it.metrics.marketValueMinor ?: 0L) },
                { sortOrder.getValue(it.securityId) },
                { it.securityId },
            )
            val pl = Math.subtractExact(mvSum, nSum)
            return PortfolioSummary(
                marketValueMinor = mvSum,
                netInvestedMinor = nSum,
                plMinor = pl,
                returnBp = InvestRounding.returnBp(pl, nSum),
                realizedAllMinor = realized,
                holdings = open.sortedWith(holdingOrder),
                closed = closed.sortedWith(compareByDescending<ClosedRow> { it.lastSellAt }.thenBy { it.securityId }),
                noTrade = noTrade.sortedWith(compareBy({ it.sortOrder }, { it.securityId })).map { it.securityId },
                hasUnpriced = open.any { it.metrics.marketValueMinor == null },
            )
        }
    }
}
