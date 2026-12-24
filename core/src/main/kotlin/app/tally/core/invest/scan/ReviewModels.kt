package app.tally.core.invest.scan

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.PortfolioRef
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeType
import java.time.LocalDate
import java.time.LocalTime

/** 账本里的一个标的。 */
data class ScanSecurity(val id: Long, val portfolioId: Long, val name: String, val code: String?)

/** 核对时要看的账本内容。[aliases] 的键是记住过的识别名称或代码（F20-16），值是标的 id。 */
data class ScanLibrary(
    val portfolios: List<PortfolioRef>,
    val securities: List<ScanSecurity>,
    val aliases: Map<String, Long> = emptyMap(),
    val trades: List<Trade> = emptyList(),
    /** 组合 id → 它的默认值；两项都没填的组合可以不在里面（F20-23）。 */
    val defaults: Map<Long, ScanDefaults> = emptyMap(),
)

/** 这一行记到哪个标的上。 */
sealed interface SecurityPick {
    data class Existing(val securityId: Long) : SecurityPick

    /** 第一次遇到的标的；[portfolioId] 要用户选（F20-7）。 */
    data class New(val portfolioId: Long?, val name: String, val code: String?) : SecurityPick

    /** 有好几个都对得上，或者名称代码都没认出来：要用户选。 */
    data object Unpicked : SecurityPick
}

/** 按名称、代码、记住的对应关系找标的的结果。 */
sealed interface SecurityMatch {
    data class Found(val securityId: Long) : SecurityMatch
    data class Ambiguous(val securityIds: List<Long>) : SecurityMatch
    data object NotFound : SecurityMatch
}

/**
 * 核对页上一行可以改的内容。界面只改这里，其余全部由 [ReviewRules.review] 重新算。
 * [price] 为 null = 价格跟着“图上金额 ÷ 数量”算（F20-20）；用户填过价格就是他填的文字。
 * [fee] 为 null = 图上没有手续费且用户没改过（跟着默认值走，F20-23）；空串 = 用户清空。
 * [time] 为 null = 图上没时间。[rememberAlias] = 用户手动对上了已有标的，保存时记住。
 */
data class ReviewDraft(
    val recognizedName: String?,
    val recognizedCode: String?,
    val currency: InvestCurrency,
    val security: SecurityPick,
    val type: TradeType?,
    val quantity: String,
    val price: String?,
    val fee: String?,
    val date: LocalDate?,
    val time: LocalTime?,
    val shownAmountMinor: Long?,
    val quantityDisagrees: Boolean = false,
    val rememberAlias: Boolean = false,
)

enum class AmountCheck { MATCH, MISMATCH, NOT_CHECKED }

/** 提醒。[unchecks] = 默认不勾选。 */
enum class ReviewFlag(val unchecks: Boolean, val message: String) {
    AMOUNT_MISMATCH(true, "金额对不上，请核对"),
    POSSIBLE_DUPLICATE(true, "可能记过"),
    BEFORE_OPENING(true, "早于期初持仓，期初里已经包含"),
    QUANTITY_DISAGREES(false, "两处数量对不上，请核对"),
}

enum class ReviewField { TYPE, SECURITY, PORTFOLIO, DATE, TIME, QUANTITY, PRICE, FEE, TOTAL }

/** 不能保存的一个原因。 */
data class ReviewProblem(val field: ReviewField, val message: String)

/** 交给批量保存的一笔。[aliasKey] 非 null 时保存成功后记住它对应这个标的。 */
data class BatchTrade(
    val security: SecurityPick,
    val currency: InvestCurrency,
    val type: TradeType,
    val quantity: String,
    val price: String,
    val fee: String,
    val occurredAt: Long,
    val aliasKey: String? = null,
)

/** 一行算出来的结果。 */
data class ReviewRow(
    /** 实际用的价格文字；没有时是空串。 */
    val price: String,
    val priceComputed: Boolean,
    /** 实际用的手续费文字（含默认值）；没有时是空串。 */
    val fee: String,
    /** 合计（分）：买入加手续费，卖出减；算不出时 null。 */
    val totalMinor: Long?,
    val amountCheck: AmountCheck,
    val occurredAt: Long?,
    /** 图上只有日期（界面标“图上没时间”）。 */
    val timeAssumed: Boolean,
    /** 手续费是按默认值填的（图上没有或没认出）。 */
    val feeDefaulted: Boolean = false,
    /** 图上只有日期时记的钟点（F20-11、F20-23）。 */
    val dateOnlyTime: LocalTime,
    val flags: Set<ReviewFlag>,
    val problems: List<ReviewProblem>,
    /** 能保存时非 null。 */
    val batch: BatchTrade?,
    /** 图上的名称代码和记到的标的都不一样时，图上写的名称（没有则代码）（F20-24）。 */
    val onImageName: String? = null,
) {
    val saveable: Boolean get() = batch != null
    val checkedByDefault: Boolean get() = flags.none { it.unchecks }
}
