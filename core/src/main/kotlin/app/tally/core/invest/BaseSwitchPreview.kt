package app.tally.core.invest

import java.time.ZoneId

/**
 * 换本位币确认框里一个币种的一行（PRD F14-1）。
 * [before]/[after] 是汇率“现在 → 换完”（本位币是 1,000,000，null = 没填或被清空）；
 * [nativeMarketValueMinor] 是有这个币种的组合的原币市值（没有组合是 null）；
 * [beforeBaseMinor]/[afterBaseMinor] 是各自本位币下的折合市值，缺汇率或没有组合时是 null（界面显示“—”）。
 */
data class SwitchRow(
    val currency: InvestCurrency,
    val before: Long?,
    val after: Long?,
    val nativeMarketValueMinor: Long?,
    val beforeBaseMinor: Long?,
    val afterBaseMinor: Long?,
)

/**
 * 换本位币的确认框模型。前后总额各用自己的本位币，由 [OverviewBuilder] 算出；
 * [cleared] 是原来有汇率、换完被清空的币种；[missingBefore]/[missingAfter] 是各自一侧缺汇率、
 * 因此没计入总额的币种（含本来就没填的）。[rows] 含：有组合的币种、两个本位币、原来有汇率的币种，按 [InvestCurrency] 顺序。
 */
data class BaseSwitchPreview(
    val oldBase: InvestCurrency,
    val newBase: InvestCurrency,
    val rows: List<SwitchRow>,
    val beforeTotalMinor: Long,
    val afterTotalMinor: Long,
    val cleared: List<InvestCurrency>,
    val missingBefore: List<InvestCurrency>,
    val missingAfter: List<InvestCurrency>,
) {
    companion object {
        /** 被拒的方案（[SwitchPlan.Rejected]）返回 null。合计放不进 Long 时抛 ArithmeticException（同 [OverviewBuilder]）。 */
        fun of(
            portfolios: List<OverviewPortfolio>,
            oldRates: InvestRates,
            newBase: InvestCurrency,
            plan: SwitchPlan,
            now: Long,
            zone: ZoneId,
        ): BaseSwitchPreview? {
            val newRates = when (plan) {
                is SwitchPlan.Rejected -> return null
                SwitchPlan.NoOp -> oldRates
                is SwitchPlan.Switched -> InvestRates(newBase, plan.ratesE6)
            }
            val before = OverviewBuilder.build(portfolios, oldRates, now, zone)
            val after = OverviewBuilder.build(portfolios, newRates, now, zone)
            val shown = portfolios.map { it.currency }.toSet() + oldRates.base + newRates.base + oldRates.ratesE6.keys
            val rows = InvestCurrency.entries.filter { it in shown }.map { c ->
                val b = before.currencies.firstOrNull { it.currency == c }
                val a = after.currencies.firstOrNull { it.currency == c }
                SwitchRow(c, oldRates.rateE6(c), newRates.rateE6(c), b?.marketValueMinor, b?.marketValueBaseMinor, a?.marketValueBaseMinor)
            }
            return BaseSwitchPreview(
                oldBase = oldRates.base,
                newBase = newRates.base,
                rows = rows,
                beforeTotalMinor = before.totalMinor,
                afterTotalMinor = after.totalMinor,
                cleared = rows.filter { it.before != null && it.after == null }.map { it.currency },
                missingBefore = before.missing,
                missingAfter = after.missing,
            )
        }
    }
}
