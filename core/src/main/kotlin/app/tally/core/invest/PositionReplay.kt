package app.tally.core.invest

import java.math.BigInteger

/** 一笔卖出的已实现盈亏（分）。 */
data class SellRealized(val tradeId: Long, val realizedMinor: Long)

/** 一笔现金分红记进已实现盈亏的金额（分）。 */
data class DividendRealized(val tradeId: Long, val amountMinor: Long)

/**
 * 一个标的按时间重放后的持仓。
 * - [qtyE8]：当前持仓数量 × 1e8。
 * - [netInvestedMinor]：本轮净投入 N = 本轮买入花费 − 本轮卖出拿回（清仓后归 0）。
 * - [basisMinor]：本轮加权平均成本 B（卖出按 B × 卖出量 / 持仓 转出；清仓后归 0）。
 * - [realizedTotalMinor]：所有轮次已实现盈亏之和（含现金分红）；[sells] 是每笔卖出的已实现盈亏，[dividends] 是每笔现金分红（都按重放顺序）。
 * - [closed]：有过交易且现在持仓为 0。
 * - [lastTradePriceE8]：重放顺序里最后一笔买入、卖出或期初持仓的价格；都没有时为 null（两种分红都不算）。
 */
data class Position(
    val qtyE8: Long,
    val netInvestedMinor: Long,
    val basisMinor: Long,
    val realizedTotalMinor: Long,
    val sells: List<SellRealized>,
    val closed: Boolean,
    val lastTradePriceE8: Long?,
    val dividends: List<DividendRealized> = emptyList(),
)

/** 重放结果：要么得到持仓，要么某笔卖出超过了当时的持仓。 */
sealed interface ReplayResult {
    data class Ok(val position: Position) : ReplayResult
}

/** 卖出超过当时持仓：[tradeId] 是按 (时间, id) 顺序第一笔卖超的交易，[availableE8] 是它之前的持仓。 */
data class SellExceedsHolding(val tradeId: Long, val availableE8: Long, val wantedE8: Long) : ReplayResult

/**
 * 重放一个标的的全部交易（F12-3、F12-4，M7 取舍 D5–D7）。
 * - 按 (时间, id) 排序，跟传入顺序无关。
 * - 买入：Q 加数量，N、B 加买入花费。期初持仓同买入，花费 = 成本总额 + 手续费（读 [Trade.gross]，不读价格）。分红：只加 Q（价格、手续费不算）。
 * - 卖出：数量不能超过当时的 Q，否则返回 [SellExceedsHolding]（第一笔卖超的）。
 *   转出成本 = round(B × q / Q)，四舍五入远离 0，乘积用 BigInteger；卖光时转出全部 B。
 *   已实现 = 卖出拿回 − 转出成本；N 减去卖出拿回。
 * - 现金分红：数量和成本 B 不变，到账金额记入已实现；持仓时（Q > 0）N 减去它，没有持仓时 N 不动（不带进下一轮）。
 * - 卖到 Q = 0 本轮结束：N、B 归 0，已实现累计所有轮次。
 * 交易必须是 [TradeMath] 接受的、且属于同一个标的；不满足是调用方的错，抛 IllegalArgumentException。
 */
object PositionReplay {
    private val order = compareBy<Trade>({ it.occurredAt }, { it.id })

    fun of(trades: List<Trade>): ReplayResult {
        require(trades.distinctBy { it.securityId }.size <= 1) { "trades of more than one security" }
        var qty = 0L
        var net = 0L
        var basis = 0L
        var realizedTotal = 0L
        val sells = mutableListOf<SellRealized>()
        val dividends = mutableListOf<DividendRealized>()
        var lastPrice: Long? = null
        for (t in trades.sortedWith(order)) {
            require(t.qtyE8 > 0 || t.type == TradeType.CASH_DIVIDEND) { "trade ${t.id}: quantity must be positive" }
            val amounts = when (val r = TradeMath.amounts(t.type, t.qtyE8, t.priceE8, t.feeMinor, t.gross)) {
                is TradeAmountsResult.Ok -> r.amounts
                is TradeAmountsResult.Err -> throw IllegalArgumentException("trade ${t.id}: ${r.error}")
            }
            when (t.type) {
                TradeType.CASH_DIVIDEND -> {
                    if (qty > 0) net = Math.subtractExact(net, amounts.gross)
                    realizedTotal = Math.addExact(realizedTotal, amounts.gross)
                    dividends += DividendRealized(t.id, amounts.gross)
                }
                TradeType.DIVIDEND -> qty = Math.addExact(qty, t.qtyE8)
                TradeType.OPENING -> {
                    qty = Math.addExact(qty, t.qtyE8)
                    net = Math.addExact(net, amounts.cost)
                    basis = Math.addExact(basis, amounts.cost)
                    TradeMath.displayPriceE8(t.qtyE8, t.gross)?.let { lastPrice = it }
                }
                TradeType.BUY -> {
                    qty = Math.addExact(qty, t.qtyE8)
                    net = Math.addExact(net, amounts.cost)
                    basis = Math.addExact(basis, amounts.cost)
                    lastPrice = t.priceE8
                }
                TradeType.SELL -> {
                    if (t.qtyE8 > qty) return SellExceedsHolding(t.id, qty, t.qtyE8)
                    val costOut = if (t.qtyE8 == qty) basis else costOut(basis, t.qtyE8, qty)
                    val realized = amounts.proceeds - costOut
                    sells += SellRealized(t.id, realized)
                    realizedTotal = Math.addExact(realizedTotal, realized)
                    qty -= t.qtyE8
                    if (qty == 0L) {
                        net = 0
                        basis = 0
                    } else {
                        net -= amounts.proceeds
                        basis -= costOut
                    }
                    lastPrice = t.priceE8
                }
            }
        }
        val closed = trades.isNotEmpty() && qty == 0L
        return ReplayResult.Ok(Position(qty, net, basis, realizedTotal, sells.toList(), closed, lastPrice, dividends.toList()))
    }

    /** round(B × q / Q)，0.5 进位（B ≥ 0，0 < q < Q，结果 ≤ B 所以放得进 Long）。 */
    private fun costOut(basis: Long, q: Long, total: Long): Long {
        val num = BigInteger.valueOf(basis).multiply(BigInteger.valueOf(q)).shiftLeft(1).add(BigInteger.valueOf(total))
        return num.divide(BigInteger.valueOf(total).shiftLeft(1)).toLong()
    }
}
