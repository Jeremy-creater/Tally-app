package app.tally.core.invest

import app.tally.core.money.DecimalText
import java.math.BigInteger

/** 一个币种对的固定写法：1 [base] = x [quote]，跟兑换方向无关。 */
data class CurrencyPair(val base: InvestCurrency, val quote: InvestCurrency) {
    companion object {
        /** 计价币的优先级，靠前的当计价币。 */
        private val QUOTE_ORDER = listOf(
            InvestCurrency.CNY,
            InvestCurrency.HKD,
            InvestCurrency.USDC,
            InvestCurrency.USDT,
            InvestCurrency.USD,
        )

        fun of(a: InvestCurrency, b: InvestCurrency): CurrencyPair =
            if (QUOTE_ORDER.indexOf(a) < QUOTE_ORDER.indexOf(b)) CurrencyPair(base = b, quote = a) else CurrencyPair(base = a, quote = b)
    }
}

/** 兑换汇率：不入库，读的时候由两边金额算，放大 1e6 存在整数里，0.5 远离 0。 */
object ExchangeRate {
    const val SCALE: Int = 6

    /** 换入金额的小数位数、放大倍数和上限（10 亿个币，放大后放得进 Long）。 */
    const val TO_SCALE: Int = 8
    const val TO_MAX_E8: Long = 100_000_000_000_000_000L

    /** 换出金额（分）的上限，也是 10 亿；乘 1e6 换成同一倍数后不超过 [TO_MAX_E8]。 */
    const val FROM_MAX_MINOR: Long = 100_000_000_000L

    /** 换出金额是“分”，换成和换入金额同一个放大倍数（1e8）要乘 1e6。 */
    private val MINOR_TO_E8: BigInteger = BigInteger.TEN.pow(TO_SCALE - 2)

    private val E6: BigInteger = BigInteger.TEN.pow(SCALE)
    private const val THREE_DECIMALS_FROM_E6: Long = 2_000_000L

    /** round(计价币 × 1e6 / 基准币)；放不进 Long 时 null。两个金额必须大于 0。[fromMinor] 是分，[toE8] 是放大 1e8 的整数。 */
    internal fun compute(from: InvestCurrency, fromMinor: Long, to: InvestCurrency, toE8: Long): Long? {
        val fromE8 = BigInteger.valueOf(fromMinor).multiply(MINOR_TO_E8)
        val toBig = BigInteger.valueOf(toE8)
        val fromIsQuote = CurrencyPair.of(from, to).quote == from
        return ratio(if (fromIsQuote) fromE8 else toBig, if (fromIsQuote) toBig else fromE8)
    }

    /** round(quote × 1e6 / base)；两个金额用同一个放大倍数。放不进 Long 时 null。 */
    internal fun ratio(quote: BigInteger, base: BigInteger): Long? = InvestRounding.divHalfAway(quote.multiply(E6), base)

    internal fun ratio(quoteE8: Long, baseE8: Long): Long? = ratio(BigInteger.valueOf(quoteE8), BigInteger.valueOf(baseE8))

    /** [e] 必须是通过了 [ExchangeValidator] 的记录；否则汇率可能放不进整数，直接抛异常。 */
    fun of(e: Exchange): Long = requireNotNull(compute(e.from, e.fromMinor, e.to, e.toE8)) { "rate out of range: exchange ${e.id}" }

    /** 界面上的汇率：≥ 2 显示 3 位小数，否则 4 位（从 6 位的值四舍五入）。 */
    fun display(rateE6: Long): String {
        val digits = if (rateE6 >= THREE_DECIMALS_FROM_E6) 3 else 4
        val rounded = InvestRounding.divHalfAway(BigInteger.valueOf(rateE6), BigInteger.TEN.pow(SCALE - digits))!!
        return DecimalText.format(rounded, digits)
    }

    /** 换入金额（放大 1e8）不分组的文字，至少 2 位小数、最多 8 位：1_000_000_000 → "10.00"。用来预填编辑框和导出。 */
    fun plainTo(toE8: Long): String = InvestDecimal.plainAtLeast(toE8, TO_SCALE, 2)

    /** 写满 6 位（CSV 用）。 */
    fun full(rateE6: Long): String = DecimalText.format(rateE6, SCALE)
}
