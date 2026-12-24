package app.tally.core.recurring

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** 周期账允许的日期范围。备份校验拒绝范围外的日期，这里的计算也不会写出范围外的游标。 */
object RecurringDates {
    val MIN: LocalDate = LocalDate.of(1900, 1, 1)
    val MAX: LocalDate = LocalDate.of(2200, 12, 31)

    internal fun clamp(day: LocalDate): LocalDate = when {
        day < MIN -> MIN
        day > MAX -> MAX
        else -> day
    }

    internal fun later(a: LocalDate?, b: LocalDate): LocalDate = if (a != null && a > b) a else b
}

/**
 * 一个周期安排。第 n 期总是从首次日期直接推算（不从上一期推），所以 31 日遇到小月记在月末，之后还回到 31 日。
 */
class Schedule(val frequency: Frequency, val start: LocalDate) {
    /** 晚于 [after]（null 表示不限）、不晚于 [through] 的到期日，从早到晚；只给 [RecurringDates] 范围内的。 */
    fun dueDates(after: LocalDate?, through: LocalDate): Sequence<LocalDate> {
        val beforeMin = RecurringDates.MIN.minusDays(1)
        val lower = RecurringDates.later(after, beforeMin)
        val upper = if (through > RecurringDates.MAX) RecurringDates.MAX else through
        // 跳过早就过去的期数。少退一期，保证不漏；多出来的由下面的过滤去掉。
        val firstIndex = (unit.between(start, lower) - 1).coerceAtLeast(0)
        return generateSequence(firstIndex) { it + 1 }
            .map(::occurrence)
            .takeWhile { it != null && it <= upper }
            .filterNotNull()
            .filter { it > lower }
    }

    /** 晚于 [after] 的第一个到期日；范围内没有了就是 null。 */
    fun next(after: LocalDate?): LocalDate? = dueDates(after, RecurringDates.MAX).firstOrNull()

    private val unit: ChronoUnit
        get() = when (frequency) {
            Frequency.WEEKLY -> ChronoUnit.WEEKS
            Frequency.MONTHLY -> ChronoUnit.MONTHS
            Frequency.YEARLY -> ChronoUnit.YEARS
        }

    private fun occurrence(index: Long): LocalDate? = try {
        start.plus(index, unit)
    } catch (_: DateTimeException) {
        null
    }
}

/** [day] 所在那一周（周一到周日）、那个月或那一年的最后一天。[day] 须在 [RecurringDates] 范围内。 */
internal fun Frequency.periodEnd(day: LocalDate): LocalDate = when (this) {
    Frequency.WEEKLY -> day.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
    Frequency.MONTHLY -> day.with(TemporalAdjusters.lastDayOfMonth())
    Frequency.YEARLY -> day.with(TemporalAdjusters.lastDayOfYear())
}
