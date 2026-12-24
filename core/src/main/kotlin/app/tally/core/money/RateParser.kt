package app.tally.core.money

/** 汇率输入为什么不合格。 */
sealed interface RateError {
    data object Empty : RateError
    data object NotPositive : RateError
    data object TooManyDecimals : RateError
    data object NotANumber : RateError
    data object OverCap : RateError
}

object RateParser {
    /** 汇率上限 1000.000000，按乘以 1,000,000 后的整数存。 */
    const val MAX_MICROS: Long = 1_000_000_000L

    /** "7.1234" → 7_123_400。接受 0–6 位小数。 */
    fun parseRate(text: String): MoneyResult<RateError> =
        when (val r = DecimalText.parse(text, scale = 6, cap = MAX_MICROS)) {
            is Scaled.Value -> MoneyResult.Ok(r.scaled)
            Scaled.Empty -> MoneyResult.Err(RateError.Empty)
            Scaled.NotPositive -> MoneyResult.Err(RateError.NotPositive)
            Scaled.TooManyDecimals -> MoneyResult.Err(RateError.TooManyDecimals)
            Scaled.NotANumber -> MoneyResult.Err(RateError.NotANumber)
            Scaled.OverCap -> MoneyResult.Err(RateError.OverCap)
        }

    /** 7_123_400 → "7.123400"，总是 6 位小数。 */
    fun formatRate(micros: Long): String = DecimalText.format(micros, scale = 6)
}
