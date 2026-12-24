package app.tally.data.invest

import app.tally.core.invest.SellExceedsHolding
import app.tally.core.invest.TradeDraftField
import app.tally.core.invest.TradeDraftProblem

/** 批量保存（识别结果）的结果。整批要么全存、要么什么都不写。 */
sealed interface BatchSaveResult {
    /** 全部存好了；[tradeIds] 和传入的行一一对应。 */
    data class Saved(val tradeIds: List<Long>) : BatchSaveResult

    /** 整批没存：传入清单里第 [index] 行（从 0 数）不行。 */
    data class Rejected(val index: Int, val reason: BatchRefusal) : BatchSaveResult
}

sealed interface BatchRefusal {
    /** 数量、价格、手续费、时间不合格（同记一笔）。 */
    data class Invalid(val errors: Map<TradeDraftField, TradeDraftProblem>) : BatchRefusal

    /** 存完后某笔卖出会超过当时的持仓。 */
    data class Oversell(val error: SellExceedsHolding, val occurredAt: Long) : BatchRefusal

    /** 新标的的名称或代码不合格。 */
    data class BadSecurity(val result: SecurityResult) : BatchRefusal

    /** 没选标的或组合，或选的已经被删掉了。 */
    data object NoSecurity : BatchRefusal

    /** 组合币种和图上的币种不一样（F20-16）。 */
    data object WrongCurrency : BatchRefusal
}
