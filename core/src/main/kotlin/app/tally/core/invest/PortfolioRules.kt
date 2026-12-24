package app.tally.core.invest

/** 改组合币种能不能改。 */
sealed interface PortfolioCurrencyChangeResult {
    data object Ok : PortfolioCurrencyChangeResult

    /** 组合里已经有交易，币种不能改了。 */
    data object HasTrades : PortfolioCurrencyChangeResult
}

/** 组合能不能删。 */
sealed interface PortfolioDeleteResult {
    data object Ok : PortfolioDeleteResult

    /** 组合里还有 [securityCount] 个标的，只有空组合能删。 */
    data class NotEmpty(val securityCount: Int) : PortfolioDeleteResult
}

/** 目标占比检查结果。 */
sealed interface PortfolioTargetResult {
    /** [targetBp] 是万分比（35% → 3500），没填是 null。 */
    data class Ok(val targetBp: Int?) : PortfolioTargetResult

    /** 不在 0～100 之间。 */
    data object OutOfRange : PortfolioTargetResult
}

/** 组合的规则（PRD F12-11）：名字 1～12 字且本账本内不重复，有交易后不能改币种，只有空组合能删，目标占比 0～100。 */
object PortfolioRules {
    const val NAME_MAX: Int = 12

    /** 万分比的 100%。 */
    const val FULL_BP: Int = 10_000

    /** [others] 是本账本所有组合 id → 名字；[selfId] 是正在改名的那个（改成自己原名、换大小写都可以）。 */
    fun name(raw: String, others: Map<Long, String>, selfId: Long? = null): InvestNameResult =
        InvestNames.check(raw, NAME_MAX, others, selfId)

    /** [anyTrades]：组合里任何一个标的有交易（由调用方汇总）。币种没变总是可以。 */
    fun currencyChange(from: InvestCurrency, to: InvestCurrency, anyTrades: Boolean): PortfolioCurrencyChangeResult =
        if (from != to && anyTrades) PortfolioCurrencyChangeResult.HasTrades else PortfolioCurrencyChangeResult.Ok

    fun delete(securityCount: Int): PortfolioDeleteResult =
        if (securityCount > 0) PortfolioDeleteResult.NotEmpty(securityCount) else PortfolioDeleteResult.Ok

    /** 目标占比：整数百分比 0～100，或不填（null）；存成万分比。 */
    fun target(percent: Int?): PortfolioTargetResult = when {
        percent == null -> PortfolioTargetResult.Ok(null)
        percent in 0..100 -> PortfolioTargetResult.Ok(percent * 100)
        else -> PortfolioTargetResult.OutOfRange
    }

    /** 各组合目标（万分比，没填的不算）加起来超过 100%：只提醒，不拦。 */
    fun targetsOver100(targetsBp: List<Int?>): Boolean = targetsBp.sumOf { (it ?: 0).toLong() } > FULL_BP
}
