package app.tally.core.invest

import java.math.BigInteger

/** 折合结果：要么得到本位币金额（分），要么这个币种还没填参考汇率。 */
sealed interface Converted {
    data class Ok(val minor: Long) : Converted
    data class Missing(val currency: InvestCurrency) : Converted
}

/**
 * 参考汇率（F12-10，M7 取舍 D13）：“1 外币 = 多少本位币”，乘以 1,000,000 存整数。
 * - 本位币折合本位币永远是原数；[ratesE6] 里即使存了本位币的汇率也不用。
 * - 每种非本位币各自一个汇率，USDT、USDC 不跟随美元；没填就是 [Converted.Missing]，不会当 0 或借用别的币种。
 * - 折合 = round(金额 × 汇率 / 1e6)，0.5 远离 0，全程 BigInteger。
 * 非本位币的汇率必须 > 0（调用方负责），否则抛 IllegalArgumentException；结果放不进 Long 抛 ArithmeticException。
 */
data class InvestRates(val base: InvestCurrency, val ratesE6: Map<InvestCurrency, Long>) {
    init {
        require(ratesE6.all { (c, r) -> c == base || r > 0 }) { "reference rates must be positive" }
    }

    /** 界面显示的汇率：本位币是 1（1,000,000），没填是 null。 */
    fun rateE6(currency: InvestCurrency): Long? = if (currency == base) E6 else ratesE6[currency]

    fun convert(minor: Long, currency: InvestCurrency): Converted {
        if (currency == base) return Converted.Ok(minor)
        val rate = ratesE6[currency] ?: return Converted.Missing(currency)
        val value = InvestRounding.divHalfAway(BigInteger.valueOf(minor).multiply(BigInteger.valueOf(rate)), BIG_E6)
            ?: throw ArithmeticException("conversion of $minor $currency overflows")
        return Converted.Ok(value)
    }

    /** 放大 1e8 的金额（现金余额）折合本位币的分：round(e8 × 汇率 / 1e12)，本位币 round(e8 / 1e6)；规则同 [convert]。 */
    fun convertE8(e8: Long, currency: InvestCurrency): Converted {
        val rate = if (currency == base) E6 else ratesE6[currency] ?: return Converted.Missing(currency)
        val value = InvestRounding.divHalfAway(BigInteger.valueOf(e8).multiply(BigInteger.valueOf(rate)), BIG_E12)
            ?: throw ArithmeticException("conversion of $e8 e8 $currency overflows")
        return Converted.Ok(value)
    }

    private companion object {
        val BIG_E12: BigInteger = BigInteger.TEN.pow(12)
        const val E6 = 1_000_000L
        val BIG_E6: BigInteger = BigInteger.valueOf(E6)
    }
}
