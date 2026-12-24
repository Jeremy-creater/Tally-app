package app.tally.core.money

/** 某币种没有可用汇率。 */
data class MissingRate(val currency: Currency)

/** 当前汇率设置。usdt、usdc 为 null 表示跟随美元。 */
data class RateTable(val usd: Long?, val usdt: Long? = null, val usdc: Long? = null) {
    fun rate(currency: Currency): MoneyResult<MissingRate> {
        val value = when (currency) {
            Currency.CNY -> CNY_MICROS
            Currency.USD -> usd
            Currency.USDT -> usdt ?: usd
            Currency.USDC -> usdc ?: usd
        }
        return if (value == null) MoneyResult.Err(MissingRate(currency)) else MoneyResult.Ok(value)
    }

    companion object {
        const val CNY_MICROS: Long = 1_000_000L
    }
}
