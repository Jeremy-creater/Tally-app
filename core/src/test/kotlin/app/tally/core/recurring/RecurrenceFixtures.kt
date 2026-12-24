package app.tally.core.recurring

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

internal fun d(text: String): LocalDate = LocalDate.parse(text)

internal fun dates(vararg text: String): List<LocalDate> = text.map(::d)

/** 对照用：从首次日期直接加第 n 期，够覆盖测试里的时间跨度。 */
internal fun anchored(frequency: Frequency, start: LocalDate): List<LocalDate> = (0L..200L).map {
    when (frequency) {
        Frequency.WEEKLY -> start.plusWeeks(it)
        Frequency.MONTHLY -> start.plusMonths(it)
        Frequency.YEARLY -> start.plusYears(it)
    }
}

/** 对照用：某天属于哪一周（周一到周日）/ 月 / 年。 */
internal fun period(frequency: Frequency, day: LocalDate): Any = when (frequency) {
    Frequency.WEEKLY -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    Frequency.MONTHLY -> YearMonth.from(day)
    Frequency.YEARLY -> day.year
}

internal fun notLower(before: LocalDate?, after: LocalDate?): Boolean = before == null || (after != null && after >= before)
