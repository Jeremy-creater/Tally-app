package app.tally.data.invest

import app.tally.core.invest.CashBook
import app.tally.core.invest.CashEntry
import app.tally.core.invest.CashLedger
import app.tally.core.invest.Exchange
import app.tally.core.invest.HoldingMetrics
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestRates
import app.tally.core.invest.OverviewPortfolio
import app.tally.core.invest.PriceEntry
import app.tally.core.invest.SecurityHistory
import app.tally.core.invest.Trade

/**
 * 一个标的的全部数据，已换成 core 的类型：交易按 (时间, id) 排，现价记录按 (填写时间, id) 排；
 * [metrics] 是重放得到的持仓、现价和持仓指标（WI-4）。
 */
data class SecuritySnapshot(
    val security: InvestSecurityEntity,
    val trades: List<Trade>,
    val prices: List<PriceEntry>,
    val metrics: HoldingMetrics,
) {
    val history: SecurityHistory get() = SecurityHistory(security.id, security.sortOrder, trades, prices)
}

/** 一个组合和它的标的（按组合内排序）。 */
data class PortfolioSnapshot(
    val portfolio: InvestPortfolioEntity,
    val securities: List<SecuritySnapshot>,
) {
    /** 总览要的这个组合的数据（WI-5）。 */
    fun overviewPortfolio(): OverviewPortfolio = OverviewPortfolio.of(
        portfolioId = portfolio.id,
        sortOrder = portfolio.sortOrder,
        currency = portfolio.currency,
        targetBp = portfolio.targetBp,
        securities = securities.map { it.history },
    )
}

/**
 * 一本投资账本某一刻的全部数据（同一个事务里读出来的）：本位币和参考汇率 [rates]，组合按排序。
 * 总览 = `OverviewBuilder.build(overviewPortfolios(), rates, 账本时钟的 now, 账本时区)`。
 * [amountsHidden] 是总览的“隐藏金额”（D21），和数据一起读出来。
 */
data class InvestSnapshot(
    val rates: InvestRates,
    val portfolios: List<PortfolioSnapshot>,
    val amountsHidden: Boolean = false,
    /** 全部资金记录和兑换记录（算现金余额和净转入用）。 */
    val cash: List<CashEntry> = emptyList(),
    val exchanges: List<Exchange> = emptyList(),
) {
    /** 现金簿：资金记录、兑换的来源去向、各组合的买入和卖出合起来（F16-1）。没有资金记录也没有“账本内”的兑换时 [CashBook.active] 为假。 */
    fun cashBook(): CashBook = CashLedger.build(
        cash,
        exchanges,
        portfolios.map { p -> CashLedger.tradeFlow(p.portfolio.currency, p.securities.flatMap { it.trades }) },
    )

    val base: InvestCurrency get() = rates.base

    fun overviewPortfolios(): List<OverviewPortfolio> = portfolios.map { it.overviewPortfolio() }

    /** id 为 [id] 的标的；没有时抛 [IllegalArgumentException]。 */
    fun security(id: Long): SecuritySnapshot =
        requireNotNull(portfolios.firstNotNullOfOrNull { p -> p.securities.firstOrNull { it.security.id == id } }) { "no security $id" }
}
