package app.tally.core.money

/** 记账键盘上的一次按键。 */
sealed interface KeypadAction {
    data class Digit(val digit: Int) : KeypadAction {
        init {
            require(digit in 0..9) { "digit must be 0..9, was $digit" }
        }
    }
    data object Dot : KeypadAction
    data object Backspace : KeypadAction
    data object Clear : KeypadAction
}

/** 键盘输入的纯函数：不合法的按键直接忽略，文本保持不变。 */
object AmountKeypad {
    fun reduce(text: String, action: KeypadAction): String = when (action) {
        KeypadAction.Backspace -> text.dropLast(1)
        KeypadAction.Clear -> ""
        KeypadAction.Dot -> when {
            '.' in text -> text
            text.isEmpty() -> "0."
            else -> "$text."
        }
        is KeypadAction.Digit -> typeDigit(text, action.digit)
    }

    private fun typeDigit(text: String, digit: Int): String {
        val dot = text.indexOf('.')
        if (dot >= 0 && text.length - dot - 1 >= 2) return text
        val candidate = if (text == "0") "$digit" else "$text$digit"
        if (candidate == text) return text
        return when (val r = AmountParser.parseYuanToCents(candidate)) {
            is MoneyResult.Err -> if (r.error == AmountError.NotPositive) candidate else text
            is MoneyResult.Ok -> candidate
        }
    }
}
