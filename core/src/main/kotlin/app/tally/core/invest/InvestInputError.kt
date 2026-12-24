package app.tally.core.invest

/** 投资的数量、价格、费用输入为什么不合格。 */
sealed interface InvestInputError {
    /** 没填（数量、价格必填；费用没填算 0，不会出这个错）。 */
    data object Empty : InvestInputError

    /** 数量或价格是 0 或负数。 */
    data object NotPositive : InvestInputError

    /** 费用是负数（0 是合法的）。 */
    data object Negative : InvestInputError
    data object TooManyDecimals : InvestInputError
    data object NotANumber : InvestInputError
    data object OverCap : InvestInputError
}
