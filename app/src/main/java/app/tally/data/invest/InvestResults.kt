package app.tally.data.invest

import app.tally.core.invest.ExchangeError
import app.tally.core.invest.ExchangeField
import app.tally.core.invest.ExchangeValidator
import app.tally.core.invest.PriceParser
import app.tally.core.invest.SecurityMoveResult
import app.tally.core.invest.TradeDraftField
import app.tally.core.invest.TradeDraftProblem
import app.tally.core.invest.TradeDraftValidator
import app.tally.core.invest.TradeEditResult
import app.tally.core.invest.TradeEdits
import app.tally.core.money.RateParser

/** 记一笔、改一笔兑换的结果。除了 [Saved]，其余都表示什么都没写。 */
sealed interface ExchangeSaveResult {
    /** 新记或改好了；[id] 是这条兑换记录的 id。 */
    data class Saved(val id: Long) : ExchangeSaveResult

    /** 填的内容不合格，每个出错的项一条（同 [ExchangeValidator]）。 */
    data class Invalid(val errors: Map<ExchangeField, ExchangeError>) : ExchangeSaveResult
}

/** 记一笔、改一笔资金记录的结果。除了 [Saved]，其余都表示什么都没写。 */
sealed interface CashSaveResult {
    data class Saved(val id: Long) : CashSaveResult

    /** 填的内容不合格，每个出错的项一条（同 [app.tally.core.invest.CashValidator]）。 */
    data class Invalid(val errors: Map<app.tally.core.invest.CashField, app.tally.core.invest.CashError>) : CashSaveResult
}

/** 组合的新建、修改、删除的结果。除了 [Ok]，其余都表示什么都没写。 */
sealed interface PortfolioResult {
    /** 写好了；[id] 是这个组合的 id。 */
    data class Ok(val id: Long) : PortfolioResult

    /** 名字去掉空白后是空的。 */
    data object Blank : PortfolioResult

    /** 名字超过 12 个字。 */
    data object TooLong : PortfolioResult

    /** 本账本已有同名组合（不分大小写）。 */
    data object Duplicate : PortfolioResult

    /** 目标占比不在 0～100 之间。 */
    data object OutOfRange : PortfolioResult

    /** 组合里已有交易，不能改币种。 */
    data object HasTrades : PortfolioResult

    /** 图片识别默认手续费填得不对（F20-23）。 */
    data class BadFee(val error: app.tally.core.invest.InvestInputError) : PortfolioResult

    /** 组合里还有 [securityCount] 个标的，不能删。 */
    data class NotEmpty(val securityCount: Int) : PortfolioResult
}

/** 组合表单里的两项图片识别默认值：手续费是输入框原文（空白 = 不设），[time] 为 null = 不设（F20-23）。 */
data class ScanDefaultsInput(val feeText: String, val time: java.time.LocalTime?)

/** 市场的新建、改名的结果。除了 [Ok]，其余都表示什么都没写。 */
sealed interface MarketResult {
    data class Ok(val id: Long) : MarketResult
    data object Blank : MarketResult
    data object TooLong : MarketResult
    data object Duplicate : MarketResult
}

/** 标的的新建、修改的结果。除了 [Ok]，其余都表示什么都没写。名称先查，代码后查。 */
sealed interface SecurityResult {
    data class Ok(val id: Long) : SecurityResult
    data object NameBlank : SecurityResult
    data object NameTooLong : SecurityResult
    data object NameDuplicate : SecurityResult
    data object CodeTooLong : SecurityResult
    data object CodeDuplicate : SecurityResult
}

/** 改标的页“保存”（名称、代码、市场、所属组合一起）的结果。除了 [Ok]，其余都表示什么都没写。 */
sealed interface SecurityEditResult {
    data object Ok : SecurityEditResult

    /** 名称或代码不合格。 */
    data class Refused(val reason: SecurityResult) : SecurityEditResult

    /** 不能移到选的组合（币种不同，或那边已有同名、同代码的标的）。 */
    data class Blocked(val reason: SecurityMoveResult) : SecurityEditResult
}

/** 一个标的有几笔交易、几条现价记录（删标的前确认用，也是删掉的条数）。 */
data class SecurityCounts(val trades: Int, val prices: Int)

/**
 * 记一笔、改一笔、删一笔的结果。只有 [Saved] 和 [Deleted] 写了库，其余什么都没写。
 */
sealed interface TradeResult {
    /** 新记或改好了；[id] 是这笔交易的 id。 */
    data class Saved(val id: Long) : TradeResult

    /** 删掉了 id 为 [id] 的交易。 */
    data class Deleted(val id: Long) : TradeResult

    /** 填的内容不合格（数量、价格、手续费、标的），每个出错的项一条（同 [TradeDraftValidator]）。 */
    data class Invalid(val errors: Map<TradeDraftField, TradeDraftProblem>) : TradeResult

    /**
     * 按当时库里的交易检查不通过（[TradeEdits.check] 的结果，不会是 Ok）：时间晚于现在、改到了别的币种的标的、
     * 或者改完后某笔卖出超过了当时的持仓（[TradeEditResult.Oversell] 指名是哪一笔）。
     */
    data class Refused(val reason: TradeEditResult) : TradeResult
}

/** 填现价的结果。除了 [Ok]，其余都表示什么都没写。 */
sealed interface PriceResult {
    data class Ok(val id: Long) : PriceResult

    /** 价格是 0 或负数。 */
    data object NotPositive : PriceResult

    /** 价格超过 100,000,000（[PriceParser.MAX_E8]）。 */
    data object OverCap : PriceResult

    /** 没有这个标的。 */
    data object NoSuchSecurity : PriceResult
}

/** 批量存现价的结果。整批要么全存、要么一条都不存。 */
sealed interface PriceBatchWrite {
    /** 全部存好了，一共 [count] 条。 */
    data class Ok(val count: Int) : PriceBatchWrite

    /** 整批没存：标的 [securityId] 不存在，或它的价格不在 1～[PriceParser.MAX_E8] 之间（按清单顺序报第一个）。 */
    data class Rejected(val securityId: Long) : PriceBatchWrite
}

/** 设参考汇率的结果。除了 [Ok]，其余都表示什么都没写。 */
sealed interface RateResult {
    data object Ok : RateResult

    /** 本位币自己不能设汇率（固定是 1）。 */
    data object BaseCurrency : RateResult

    /** 汇率是 0 或负数。 */
    data object NotPositive : RateResult

    /** 汇率超过 1000（乘以 1,000,000 后超过 [RateParser.MAX_MICROS]）。 */
    data object OverCap : RateResult
}
