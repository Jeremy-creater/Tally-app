package app.tally.core.money

object AmountFormatter {
    /** 1230 → "12.30"，-1 → "-0.01"。不加千分位：导出文件和输入框预填用这个。 */
    fun formatCents(cents: Long): String = DecimalText.format(cents, scale = 2)

    /** 界面上显示用：231640 → "2,316.40"。不跟系统语言走。结果不能拿去存或填进输入框。 */
    fun formatGrouped(cents: Long): String {
        val plain = formatCents(cents)
        return group(plain.substringBefore('.')) + "." + plain.substringAfter('.')
    }

    /** 整元（四舍五入，负数对称）带千分位，用在放不下角分的地方：231650 → "2,317"。 */
    fun formatWholeYuan(cents: Long): String {
        val rest = cents % 100
        val carry = when {
            rest >= 50 -> 1
            rest <= -50 -> -1
            else -> 0
        }
        return group((cents / 100 + carry).toString())
    }

    /** 给整数文字（可带负号）从右往左每三位加逗号。 */
    internal fun group(whole: String): String {
        val sign = if (whole.startsWith('-')) "-" else ""
        return sign + whole.removePrefix("-").reversed().chunked(3).joinToString(",").reversed()
    }
}
