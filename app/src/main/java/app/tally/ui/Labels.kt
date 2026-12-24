package app.tally.ui

import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/** 界面上的中文名称和日期文字。 */
object Labels {
    fun currency(c: Currency): String = when (c) {
        Currency.CNY -> "人民币"
        Currency.USD -> "美元"
        Currency.USDT -> "USDT"
        Currency.USDC -> "USDC"
    }

    fun frequency(f: Frequency): String = when (f) {
        Frequency.WEEKLY -> "每周"
        Frequency.MONTHLY -> "每月"
        Frequency.YEARLY -> "每年"
    }

    fun month(m: YearMonth): String = "${m.year}年${m.monthValue}月"

    fun day(d: LocalDate): String = "${d.monthValue}月${d.dayOfMonth}日 ${weekday(d.dayOfWeek)}"

    /** 带年份的日期，用在跨年的列表里。 */
    fun fullDay(d: LocalDate): String = "${d.year}年${day(d)}"

    private fun weekday(d: DayOfWeek): String = when (d) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }
}
