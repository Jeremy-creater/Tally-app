package app.tally.core.invest

import app.tally.core.money.DecimalText
import app.tally.core.money.MoneyResult
import app.tally.core.money.Scaled

/** 数量、价格共用：正数、定点小数，结果放大 10^scale 存成整数。 */
internal object InvestDecimal {
    fun parsePositive(text: String, scale: Int, cap: Long): MoneyResult<InvestInputError> =
        when (val r = DecimalText.parse(text, scale, cap)) {
            is Scaled.Value -> MoneyResult.Ok(r.scaled)
            Scaled.Empty -> MoneyResult.Err(InvestInputError.Empty)
            Scaled.NotPositive -> MoneyResult.Err(InvestInputError.NotPositive)
            Scaled.TooManyDecimals -> MoneyResult.Err(InvestInputError.TooManyDecimals)
            Scaled.NotANumber -> MoneyResult.Err(InvestInputError.NotANumber)
            Scaled.OverCap -> MoneyResult.Err(InvestInputError.OverCap)
        }

    /** 不分组，小数至少 [minDigits] 位、最多 [scale] 位，多余的末尾 0 去掉："1.50000000" → "1.50"，"1.12340000" → "1.1234"。 */
    fun plainAtLeast(value: Long, scale: Int, minDigits: Int): String {
        val text = DecimalText.format(value, scale)
        val dot = text.indexOf('.')
        if (dot < 0) return text
        val keep = text.trimEnd('0').length.coerceAtLeast(dot + 1 + minDigits)
        return text.substring(0, keep)
    }

    /** 不分组、去掉末尾的 0 和小数点："1.50000000" → "1.5"，"1.00000000" → "1"。用来预填编辑框。 */
    fun plainTrimmed(value: Long, scale: Int): String =
        DecimalText.format(value, scale).trimEnd('0').trimEnd('.')
}
