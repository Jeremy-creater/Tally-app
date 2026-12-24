package app.tally.core.invest

/**
 * 记账页的“记完以后”预览。
 * - [qtyE8]、[netInvestedMinor]：记完后的持仓和净投入 N。
 * - [dilutedCostE8]：摊薄成本 = round(N × 1e12 / Q)（四舍五入远离 0），Q = 0 时为 null。
 * - [realizedMinor]：这笔是卖出时它的已实现盈亏，否则 null。
 * - [beforeDilutedCostE8]：记之前的摊薄成本（Q = 0 或原来的交易就重放不通时为 null）。
 */
data class DraftPreview(
    val qtyE8: Long,
    val netInvestedMinor: Long,
    val dilutedCostE8: Long?,
    val realizedMinor: Long?,
    val beforeDilutedCostE8: Long?,
)

sealed interface PreviewResult {
    data class Ok(val preview: DraftPreview) : PreviewResult
    data class Oversell(val error: SellExceedsHolding) : PreviewResult
}

/**
 * 记账页的预览（F12-11，M7 取舍 L8/C11）：等于把草稿放进这个标的的交易后重放的结果。
 * - 草稿 id 跟已有交易相同（编辑）时替换那笔；否则追加（新交易用 [NEW_ID]）。
 * - 只看草稿所在标的的交易；编辑时改了标的，原标的里的那笔不算。
 * - 分红草稿的价格和手续费不算（跟重放一致）。
 * - 卖超时返回 [PreviewResult.Oversell]（新交易卖超时 tradeId 是 [NEW_ID]）。
 * 草稿必须是 [TradeMath] 接受的交易，否则是调用方的错（抛 IllegalArgumentException）。
 */
object TradePreview {
    /** 还没存的新交易用的 id：同一时间排在所有已有交易后面（跟存进库后自增 id 的顺序一致）。 */
    const val NEW_ID: Long = Long.MAX_VALUE

    fun after(trades: List<Trade>, draft: Trade): PreviewResult {
        val mine = trades.filter { it.securityId == draft.securityId }
        val beforeDiluted = (PositionReplay.of(mine) as? ReplayResult.Ok)
            ?.position?.let { InvestRounding.dilutedCostE8(it.netInvestedMinor, it.qtyE8) }
        val p = when (val r = PositionReplay.of(mine.filter { it.id != draft.id } + draft)) {
            is SellExceedsHolding -> return PreviewResult.Oversell(r)
            is ReplayResult.Ok -> r.position
        }
        val realized = if (draft.type == TradeType.SELL) p.sells.first { it.tradeId == draft.id }.realizedMinor else null
        return PreviewResult.Ok(
            DraftPreview(p.qtyE8, p.netInvestedMinor, InvestRounding.dilutedCostE8(p.netInvestedMinor, p.qtyE8), realized, beforeDiluted),
        )
    }
}
