package app.tally.core.invest

/** 对已有交易的一次改动：新增、修改（可改类型、时间、数量、价格、手续费、标的）、删除。 */
sealed interface TradeChange {
    /** 新增一笔。还没存进库时 id 用 [TradePreview.NEW_ID]（同一时间排在已有交易后面）。 */
    data class Insert(val trade: Trade) : TradeChange

    /** 用 [trade] 替换 id 相同的那笔。 */
    data class Update(val trade: Trade) : TradeChange

    /** 删除 id 为 [tradeId] 的那笔。 */
    data class Delete(val tradeId: Long) : TradeChange
}

/** 改动能不能存。 */
sealed interface TradeEditResult {
    data object Ok : TradeEditResult

    /** 新增或修改后的时间晚于现在（删除不查时间）。 */
    data object FutureTime : TradeEditResult

    /** 把交易改到了另一种币种的组合里的标的（L2），在重放之前就拒绝。 */
    data class CurrencyMismatch(val tradeId: Long, val from: InvestCurrency, val to: InvestCurrency) : TradeEditResult

    /** 改完后某笔卖出超过了当时的持仓；[occurredAt] 是那笔卖出（改完后）的时间，给提示用。 */
    data class Oversell(val error: SellExceedsHolding, val occurredAt: Long) : TradeEditResult
}

/**
 * 存一笔改动之前的校验（F12-3、F12-11，M7 取舍 L1、L2、L8/C10）。
 * 1. 修改时把交易改到了另一种币种的标的 → [TradeEditResult.CurrencyMismatch]（先于重放）。
 * 2. 新增或修改后的时间晚于 [now] → [TradeEditResult.FutureTime]（删除不查时间，旧数据也能删）。
 * 3. 改完后重放每个受影响的标的（新增：它的标的；修改：原标的和新标的；删除：它的标的），
 *    修改后的交易按新的类型算。有卖超的，返回按 (时间, id) 最早的那笔 → [TradeEditResult.Oversell]。
 * [now] 由调用方传入（账本时钟），这里不读系统时间。[securities] 是标的 id → 所在组合币种。
 * 改动指向不存在的交易、新增的 id 已存在、标的不在 [securities] 里，是调用方的错，抛 IllegalArgumentException。
 */
object TradeEdits {
    private val order = compareBy<Trade>({ it.occurredAt }, { it.id })

    fun check(
        current: List<Trade>,
        change: TradeChange,
        now: Long,
        securities: Map<Long, InvestCurrency>,
    ): TradeEditResult {
        fun currencyOf(securityId: Long): InvestCurrency =
            requireNotNull(securities[securityId]) { "security $securityId has no currency" }
        fun existing(id: Long): Trade = requireNotNull(current.firstOrNull { it.id == id }) { "no trade $id" }

        val edited: List<Trade>
        val affected: Set<Long>
        when (change) {
            is TradeChange.Insert -> {
                val t = change.trade
                require(current.none { it.id == t.id }) { "trade ${t.id} already exists" }
                currencyOf(t.securityId)
                if (t.occurredAt > now) return TradeEditResult.FutureTime
                edited = current + t
                affected = setOf(t.securityId)
            }
            is TradeChange.Update -> {
                val t = change.trade
                val old = existing(t.id)
                val from = currencyOf(old.securityId)
                val to = currencyOf(t.securityId)
                if (from != to) return TradeEditResult.CurrencyMismatch(t.id, from, to)
                if (t.occurredAt > now) return TradeEditResult.FutureTime
                edited = current.map { if (it.id == t.id) t else it }
                affected = setOf(old.securityId, t.securityId)
            }
            is TradeChange.Delete -> {
                val old = existing(change.tradeId)
                edited = current.filter { it.id != old.id }
                affected = setOf(old.securityId)
            }
        }
        val failures = affected.mapNotNull { s ->
            PositionReplay.of(edited.filter { it.securityId == s }) as? SellExceedsHolding
        }
        val first = failures
            .map { f -> f to edited.first { it.id == f.tradeId } }
            .minWithOrNull(compareBy(order) { it.second })
            ?: return TradeEditResult.Ok
        return TradeEditResult.Oversell(first.first, first.second.occurredAt)
    }
}
