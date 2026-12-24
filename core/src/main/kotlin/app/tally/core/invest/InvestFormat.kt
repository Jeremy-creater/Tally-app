package app.tally.core.invest

import app.tally.core.money.AmountFormatter
import app.tally.core.money.DecimalText
import java.math.BigInteger
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** 涨跌颜色：UP 涨、DOWN 跌、FLAT 持平（具体颜色由界面决定）。 */
enum class Tone { UP, DOWN, FLAT }

/**
 * 投资页面上显示的文字。只拼字符串，不跟系统语言走（不用 String.format / DateTimeFormatter 的本地化），
 * 不用浮点数。负号一律用 “−”（U+2212），零不带正负号。结果只用来显示，不能拿去存或填进输入框。
 */
object InvestFormat {
    private const val MINUS = "−"
    private const val NONE = "—"

    /** D9：名字含 “ETF”（不分大小写），或代码是 5、15、16 开头的 6 位数字。“NETFLIX” 也算（已知误判）。 */
    fun isEtf(name: String, code: String): Boolean {
        if (name.contains("ETF", ignoreCase = true)) return true
        if (code.length != 6 || !code.all { it in '0'..'9' }) return false
        return code.startsWith("5") || code.startsWith("15") || code.startsWith("16")
    }

    /**
     * 价格（不带币种符号）：ETF 3 位小数，其他 2 位，0.5 远离 0。
     * L6：ETF 绝对值小于 0.001 时按 8 位精确显示并去尾零，例如 0.000123。
     * F12-12：非 ETF 且绝对值不到 1 的按实际显示（去尾零，至少 2 位），例如 0.01234567、0.50。
     */
    fun price(priceE8: Long, etf: Boolean): String {
        val abs = BigInteger.valueOf(priceE8).abs()
        val digits = if (etf) 3 else 2
        val one = BigInteger.TEN.pow(PriceParser.SCALE)
        val text = when {
            priceE8 != 0L && etf && abs < BigInteger.valueOf(ETF_EXACT_BELOW) ->
                InvestDecimal.plainTrimmed(abs.toLong(), PriceParser.SCALE)
            priceE8 != 0L && !etf && abs < one -> InvestDecimal.plainAtLeast(abs.toLong(), PriceParser.SCALE, digits)
            else -> grouped(halfUp(abs, BigInteger.TEN.pow(PriceParser.SCALE - digits)), digits)
        }
        return withSign(priceE8, text)
    }

    /** 数量：去尾零、加千分位，例如 8,500,000 → “0.085”，3,000,000,000,000 → “30,000”。 */
    fun quantity(qtyE8: Long): String {
        val trimmed = InvestDecimal.plainTrimmed(qtyE8, QuantityParser.SCALE).removePrefix("-")
        val whole = AmountFormatter.group(trimmed.substringBefore('.'))
        val text = if (trimmed.contains('.')) whole + "." + trimmed.substringAfter('.') else whole
        return withSign(qtyE8, text)
    }

    /**
     * 持仓表里用的短数量：最多 6 位有效数字（整数部分不截），四舍五入、去尾零、加千分位。
     * 4.32154321 → “4.32154”，0.01234567 → “0.0123457”，1234567.89 → “1,234,568”。完整数字看 [quantity]。
     */
    fun quantityCompact(qtyE8: Long): String {
        val abs = java.math.BigDecimal.valueOf(qtyE8).abs().movePointLeft(QuantityParser.SCALE)
        if (abs.signum() == 0) return "0"
        val intDigits = abs.precision() - abs.scale()
        val rounded = if (intDigits >= COMPACT_DIGITS) abs.setScale(0, java.math.RoundingMode.HALF_UP)
        else abs.round(java.math.MathContext(COMPACT_DIGITS, java.math.RoundingMode.HALF_UP))
        val plain = rounded.stripTrailingZeros().toPlainString()
        val whole = AmountFormatter.group(plain.substringBefore('.'))
        return withSign(qtyE8, if (plain.contains('.')) whole + "." + plain.substringAfter('.') else whole)
    }

    private const val COMPACT_DIGITS = 6

    /** 带符号和币种：416,400 CNY → “+¥4,164.00”，−50 USDT → “−₮0.50”，0 → “¥0.00”。 */
    fun signed(minor: Long, currency: InvestCurrency): String =
        sign(minor) + currency.symbol + AmountFormatter.formatGrouped(minor).removePrefix("-")

    /** 带币种、只有负数带号：22,383,920 CNY → “¥223,839.20”。 */
    fun plain(minor: Long, currency: InvestCurrency): String =
        (if (minor < 0) MINUS else "") + currency.symbol + AmountFormatter.formatGrouped(minor).removePrefix("-")

    /** 放大 1e8 的金额（兑换的换入金额和合计），带币种、千分位，小数至少 2 位、最多 8 位：1_000_000_000 → “¥10.00”。 */
    fun plainE8(e8: Long, currency: InvestCurrency): String = (if (e8 < 0) MINUS else "") + currency.symbol + groupedE8(e8)

    /** 同上，不带币种：12_345_678_900 → “123.456789”。 */
    fun plainE8NoSymbol(e8: Long): String = (if (e8 < 0) MINUS else "") + groupedE8(e8)

    private fun groupedE8(e8: Long): String {
        val text = InvestDecimal.plainAtLeast(Math.abs(e8), ExchangeRate.TO_SCALE, 2)
        return AmountFormatter.group(text.substringBefore('.')) + "." + text.substringAfter('.')
    }

    /** 带正负号、不带币种（效果图里的盈亏、已实现）：2,113,179 → “+21,131.79”。 */
    fun signedPlain(minor: Long): String = sign(minor) + AmountFormatter.formatGrouped(minor).removePrefix("-")

    /** 不带币种、只有负数带号：12,258,000 → “122,580.00”。 */
    fun plainNoSymbol(minor: Long): String = withSign(minor, AmountFormatter.formatGrouped(minor).removePrefix("-"))

    /** 收益率，单位 0.01%：209 → “+2.09%”，−280 → “−2.80%”；null（不显示）→ “—”。 */
    fun percent(bp: Long?): String =
        if (bp == null) NONE else sign(bp) + AmountFormatter.formatGrouped(bp).removePrefix("-") + "%"

    /** 图例占比，单位 0.1%：548 → “54.8%”；null → “—”。 */
    fun shareText(mille: Int?): String =
        if (mille == null) NONE else withSign(mille.toLong(), DecimalText.format(mille.toLong(), 1).removePrefix("-")) + "%"

    /** 组合行上的整数占比，0.5 远离 0：548 → “55%”，485 → “49%”；null → “—”。 */
    fun shareWhole(mille: Int?): String {
        if (mille == null) return NONE
        val whole = halfUp(BigInteger.valueOf(mille.toLong()).abs(), BigInteger.TEN)
        return withSign(mille.toLong(), whole.toString()) + "%"
    }

    /**
     * 圆环中间的总额：满 1 万显示成 “¥22.4万”（一位小数，0.5 远离 0）；不满 1 万显示完整金额 “¥9,999.99”。
     */
    fun compactWan(minor: Long, currency: InvestCurrency): String {
        val abs = BigInteger.valueOf(minor).abs()
        if (abs < BigInteger.valueOf(WAN_MINOR)) return plain(minor, currency)
        val tenths = halfUp(abs, BigInteger.valueOf(WAN_MINOR / 10))
        val text = AmountFormatter.group((tenths / 10).toString()) + "." + (tenths % 10) + "万"
        return (if (minor < 0) MINUS else "") + currency.symbol + text
    }

    /** UP ⇔ 大于 0，DOWN ⇔ 小于 0，FLAT ⇔ 等于 0。 */
    fun tone(value: Long): Tone = when {
        value > 0 -> Tone.UP
        value < 0 -> Tone.DOWN
        else -> Tone.FLAT
    }

    /** 流水时间：和 [now] 同一年 → “12月8日 09:00”；不同年 → “2025年12月31日”。按 [zone] 算，不看系统时区。 */
    fun dateTime(millis: Long, zone: ZoneId, now: Long): String {
        val t = Instant.ofEpochMilli(millis).atZone(zone)
        if (t.year != Instant.ofEpochMilli(now).atZone(zone).year) return "${t.year}年${t.monthValue}月${t.dayOfMonth}日"
        return "${t.monthValue}月${t.dayOfMonth}日 ${two(t.hour)}:${two(t.minute)}"
    }

    /** 只到日：同一年 → “10月15日”；不同年 → “2025年12月31日”。 */
    fun day(millis: Long, zone: ZoneId, now: Long): String {
        val t = Instant.ofEpochMilli(millis).atZone(zone)
        val md = "${t.monthValue}月${t.dayOfMonth}日"
        return if (t.year != Instant.ofEpochMilli(now).atZone(zone).year) "${t.year}年$md" else md
    }

    /** 流水的月份标题：“2026年12月”。 */
    fun monthHeader(month: YearMonth): String = "${month.year}年${month.monthValue}月"

    /** 月份标题旁的笔数：“3 笔”。 */
    fun tradeCount(count: Int): String = "$count 笔"

    private const val WAN_MINOR = 1_000_000L
    private const val ETF_EXACT_BELOW = 100_000L

    private fun sign(value: Long): String = when {
        value > 0 -> "+"
        value < 0 -> MINUS
        else -> ""
    }

    private fun withSign(value: Long, absText: String): String = if (value < 0) MINUS + absText else absText

    /** round(abs / unit)，0.5 进位；[abs] ≥ 0。调用处的结果都放得进 Long。 */
    private fun halfUp(abs: BigInteger, unit: BigInteger): Long =
        abs.shiftLeft(1).add(unit).divide(unit.shiftLeft(1)).toLong()

    private fun two(n: Int): String = n.toString().padStart(2, '0')

    /** 非负的 [scaled]（放大 10^digits）→ 带千分位的 “1,234.50”。 */
    private fun grouped(scaled: Long, digits: Int): String {
        val plain = DecimalText.format(scaled, digits)
        return AmountFormatter.group(plain.substringBefore('.')) + "." + plain.substringAfter('.')
    }
}
