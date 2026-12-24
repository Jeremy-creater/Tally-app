package app.tally.core.invest

import app.tally.core.money.DecimalText
import app.tally.core.money.MoneyResult
import app.tally.core.money.Scaled

/** 费用：组合币种的“分”，2 位小数；没填或 0 都算 0；负数是错误，绝不当成 0；最多 1e13 分。 */
object FeeParser {
    const val SCALE: Int = 2

    /** 上限 100,000,000,000.00 = 1e13 分。 */
    const val MAX_MINOR: Long = 10_000_000_000_000L

    /** "0.20" → 20，"" → 0，"-5" → Negative。 */
    fun parse(text: String): MoneyResult<InvestInputError> =
        when (val r = DecimalText.parse(text, SCALE, MAX_MINOR)) {
            is Scaled.Value -> MoneyResult.Ok(r.scaled)
            Scaled.Empty -> MoneyResult.Ok(0)
            // DecimalText says NotPositive for both "0" and "-5"; only a zero is a valid fee.
            Scaled.NotPositive ->
                if (isNegative(text)) MoneyResult.Err(InvestInputError.Negative) else MoneyResult.Ok(0)
            Scaled.TooManyDecimals -> MoneyResult.Err(InvestInputError.TooManyDecimals)
            Scaled.NotANumber -> MoneyResult.Err(InvestInputError.NotANumber)
            Scaled.OverCap -> MoneyResult.Err(InvestInputError.OverCap)
        }

    /** 20 → "0.20"：总是 2 位小数，不分组。 */
    fun formatPlain(feeMinor: Long): String = DecimalText.format(feeMinor, SCALE)

    private fun isNegative(text: String): Boolean = text.trim().startsWith('-')
}
