package app.tally.core.money

/** 金额输入为什么不合格。 */
sealed interface AmountError {
    data object Empty : AmountError
    data object NotPositive : AmountError
    data object TooManyDecimals : AmountError
    data object NotANumber : AmountError
    data object OverCap : AmountError
}

object AmountParser {
    /** 单笔上限：10,000,000.00 元 = 1,000,000,000 分。 */
    const val MAX_CENTS: Long = 1_000_000_000L

    /** "12.3" → 1230 分。接受 0–2 位小数、全角数字、末尾或开头的小数点（"12."、".5"）。 */
    fun parseYuanToCents(text: String): MoneyResult<AmountError> =
        when (val r = DecimalText.parse(text, scale = 2, cap = MAX_CENTS)) {
            is Scaled.Value -> MoneyResult.Ok(r.scaled)
            Scaled.Empty -> MoneyResult.Err(AmountError.Empty)
            Scaled.NotPositive -> MoneyResult.Err(AmountError.NotPositive)
            Scaled.TooManyDecimals -> MoneyResult.Err(AmountError.TooManyDecimals)
            Scaled.NotANumber -> MoneyResult.Err(AmountError.NotANumber)
            Scaled.OverCap -> MoneyResult.Err(AmountError.OverCap)
        }
}
