package app.tally.core.stats

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

/** 报表看的一段时间，含首尾两天。 */
sealed interface Period {
    val start: LocalDate
    val endInclusive: LocalDate

    /** 周、月、年：可以前后切换。 */
    sealed interface Stepped : Period {
        fun previous(): Stepped
        fun next(): Stepped
    }

    /** 周一到周日。[start] 必须是周一；按某一天取周用 [of]。 */
    data class Week(override val start: LocalDate) : Stepped {
        init {
            require(start.dayOfWeek == DayOfWeek.MONDAY) { "week must start on Monday: $start" }
        }

        override val endInclusive: LocalDate get() = start.plusDays(6)
        override fun previous() = Week(start.minusWeeks(1))
        override fun next() = Week(start.plusWeeks(1))

        companion object {
            /** [date] 所在的那一周。 */
            fun of(date: LocalDate) = Week(date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)))
        }
    }

    data class Month(val month: YearMonth) : Stepped {
        override val start: LocalDate get() = month.atDay(1)
        override val endInclusive: LocalDate get() = month.atEndOfMonth()
        override fun previous() = Month(month.minusMonths(1))
        override fun next() = Month(month.plusMonths(1))
    }

    data class Year(val year: Int) : Stepped {
        override val start: LocalDate get() = LocalDate.of(year, 1, 1)
        override val endInclusive: LocalDate get() = LocalDate.of(year, 12, 31)
        override fun previous() = Year(year - 1)
        override fun next() = Year(year + 1)
    }

    /** 自定义起止日期。结束不能早于开始，最长 [MAX_MONTHS] 个月；用 [of] 得到 null 表示不合格。 */
    data class Custom(override val start: LocalDate, override val endInclusive: LocalDate) : Period {
        init {
            require(isValid(start, endInclusive)) { "invalid custom range: $start..$endInclusive" }
        }

        companion object {
            const val MAX_MONTHS = 120L
            const val DEFAULT_DAYS = 30L

            fun isValid(start: LocalDate, endInclusive: LocalDate): Boolean =
                endInclusive >= start && endInclusive < start.plusMonths(MAX_MONTHS)

            fun of(start: LocalDate, endInclusive: LocalDate): Custom? =
                if (isValid(start, endInclusive)) Custom(start, endInclusive) else null

            /** 默认：以今天结尾的最近 30 天。 */
            fun default(today: LocalDate) = Custom(today.minusDays(DEFAULT_DAYS - 1), today)
        }
    }
}
