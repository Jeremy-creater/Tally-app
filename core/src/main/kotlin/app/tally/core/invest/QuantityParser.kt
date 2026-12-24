package app.tally.core.invest

import app.tally.core.money.MoneyResult

/** 数量：最多 8 位小数，按乘以 1e8 后的整数存；大于 0，最多 1,000,000,000。 */
object QuantityParser {
    const val SCALE: Int = 8

    /** 上限 1,000,000,000 × 1e8。 */
    const val MAX_E8: Long = 100_000_000_000_000_000L

    /** "0.085" → 8,500,000。接受全角数字、"1."、".5"、前后空格。 */
    fun parse(text: String): MoneyResult<InvestInputError> = InvestDecimal.parsePositive(text, SCALE, MAX_E8)

    /** 8,500,000 → "0.085"：不分组，去掉末尾的 0。 */
    fun formatPlain(qtyE8: Long): String = InvestDecimal.plainTrimmed(qtyE8, SCALE)
}
