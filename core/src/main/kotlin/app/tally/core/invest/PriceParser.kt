package app.tally.core.invest

import app.tally.core.money.MoneyResult

/** 价格：最多 8 位小数，按乘以 1e8 后的整数存；大于 0，最多 100,000,000。 */
object PriceParser {
    const val SCALE: Int = 8

    /** 上限 100,000,000 × 1e8。 */
    const val MAX_E8: Long = 10_000_000_000_000_000L

    /** "4.080" → 408,000,000。 */
    fun parse(text: String): MoneyResult<InvestInputError> = InvestDecimal.parsePositive(text, SCALE, MAX_E8)

    /** 408,000,000 → "4.08"：不分组，去掉末尾的 0。 */
    fun formatPlain(priceE8: Long): String = InvestDecimal.plainTrimmed(priceE8, SCALE)
}
