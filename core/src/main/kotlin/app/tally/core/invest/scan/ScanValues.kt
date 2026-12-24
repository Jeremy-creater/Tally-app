package app.tally.core.invest.scan

import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestRounding
import app.tally.core.invest.PriceParser
import app.tally.core.invest.QuantityParser
import app.tally.core.invest.TradeMath
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime

/** 识别出的一个数：正负号、数值、后面跟的单位（没有就是空串）。 */
internal class ScanNumber(val sign: Char?, val value: BigDecimal, val unit: String) {
    val negative get() = sign == '-' || sign == '−'
}

internal class ScanDateTime(val date: LocalDate, val time: LocalTime?)

/** 把识别出的文字变成数、日期。认不准就给 null，绝不凑一个。 */
internal object ScanValues {
    private val SPACED_SEPARATOR = Regex("\\s*([,.])\\s*")
    private val NUMBER = Regex("^([+\\-−])?\\s*([0-9Oo][0-9Oo,.]*)\\s*(.*)$")
    private val GROUPED = Regex("^\\d{1,3}(,\\d{3})+(\\.\\d+)?$")
    private val PLAIN = Regex("^\\d+(\\.\\d+)?$")

    // 日期和时间可能粘在一起（"2026-03-1017:41"），所以紧跟着数字时“日”必须是两位。
    private val DATE_TIME =
        Regex("(?<!\\d)(\\d{4})[-/.](\\d{1,2})[-/.](\\d{2}|\\d(?!\\d))(?:\\s*(\\d{1,2}):(\\d{2})(?::\\d{2})?)?")

    private val E14: BigInteger = BigInteger.TEN.pow(14)

    fun number(text: String?): ScanNumber? {
        if (text == null) return null
        val cleaned = SPACED_SEPARATOR.replace(text, "$1").trimEnd('>', '›', '〉', '》', ' ')
        val match = NUMBER.matchEntire(cleaned) ?: return null
        val (sign, raw, unit) = match.destructured
        // "100OP"：分不清 O 是数字 0 还是币名开头，当没认出。
        val end = match.groups[2]!!.range.last + 1
        if ((raw.last() == 'O' || raw.last() == 'o') && raw.any(Char::isDigit) && cleaned.getOrNull(end)?.isLetter() == true) {
            return null
        }
        val digits = raw.replace('O', '0').replace('o', '0').trimEnd('.')
        if (!PLAIN.matches(digits) && !GROUPED.matches(digits)) return null
        return ScanNumber(sign.firstOrNull(), BigDecimal(digits.replace(",", "")), unit.trim())
    }

    private val COUNT_UNIT = Regex("^(|元|股|份|[A-Za-z][A-Za-z0-9]{0,14})$")

    /** 后面跟着“万”“亿”或另一组数字的，数值本身不可信，当没认出。 */
    private fun ScanNumber.plain() = takeIf { COUNT_UNIT.matches(unit) }

    /** 数量：最多 8 位小数，不取整。 */
    fun qtyE8(number: ScanNumber?): Long? =
        number?.plain()?.let { exact(it.value, QuantityParser.SCALE, QuantityParser.MAX_E8) }

    /** 成交价：超过 8 位小数四舍五入。 */
    fun priceE8(number: ScanNumber?): Long? = number?.plain()?.let {
        exact(it.value.setScale(PriceParser.SCALE, RoundingMode.HALF_UP), PriceParser.SCALE, PriceParser.MAX_E8)
    }

    /** 成交金额（分）。 */
    fun amountMinor(number: ScanNumber?): Long? = number?.plain()?.let { exact(it.value, FeeParser.SCALE, TradeMath.GROSS_MAX) }

    /** 手续费（分）：单位必须正好是 [unit]，超过 2 位小数不取整、直接留空。 */
    fun feeMinor(number: ScanNumber?, unit: String): Long? {
        if (number == null || number.sign != null || number.unit != unit) return null
        return if (number.value.signum() == 0) 0L else exact(number.value, FeeParser.SCALE, FeeParser.MAX_MINOR)
    }

    private fun exact(value: BigDecimal, scale: Int, cap: Long): Long? {
        val scaled = value.movePointRight(scale).stripTrailingZeros()
        if (scaled.signum() <= 0 || scaled.scale() > 0 || scaled > BigDecimal.valueOf(cap)) return null
        return scaled.longValueExact()
    }

    /** 成交价 = 金额 ÷ 数量，8 位小数四舍五入；不到 0.00000001 或超上限时 null。 */
    fun backPriceE8(amountMinor: Long?, qtyE8: Long?): Long? {
        if (amountMinor == null || qtyE8 == null || qtyE8 <= 0) return null
        // 分 → 元除以 100，E8 → 个除以 1e8，再乘 1e8：合起来是 金额分 × 1e14 ÷ 数量E8。
        val price = InvestRounding.divHalfAway(BigInteger.valueOf(amountMinor).multiply(E14), BigInteger.valueOf(qtyE8))
        return price?.takeIf { it in 1..PriceParser.MAX_E8 }
    }

    /** 文字里的第一个日期（和它后面的时间）。 */
    fun dateTime(text: String?): ScanDateTime? {
        val match = DATE_TIME.find(text ?: return null) ?: return null
        val (year, month, day, hour, minute) = match.destructured
        val date = try {
            LocalDate.of(year.toInt(), month.toInt(), day.toInt())
        } catch (e: DateTimeException) {
            return null
        }
        val time = if (hour.isEmpty() || hour.toInt() > 23 || minute.toInt() > 59) null
        else LocalTime.of(hour.toInt(), minute.toInt())
        return ScanDateTime(date, time)
    }

    private val CLOCK = Regex("^(\\d{1,2}):(\\d{2})(?::\\d{2})?$")

    /** 单独一个时间（“成交时间”那一格）。 */
    fun time(text: String?): LocalTime? {
        val (hour, minute) = CLOCK.matchEntire(text ?: return null)?.destructured ?: return null
        return if (hour.toInt() > 23 || minute.toInt() > 59) null else LocalTime.of(hour.toInt(), minute.toInt())
    }

    /** 整个框就是一个日期。 */
    fun isDateOnly(text: String): Boolean = DATE_TIME.matchEntire(text)?.let { it.groupValues[4].isEmpty() } == true

    fun stableCoin(unit: String): InvestCurrency? =
        InvestCurrency.fromCode(unit)?.takeIf { it != InvestCurrency.CNY && it != InvestCurrency.HKD }
}
