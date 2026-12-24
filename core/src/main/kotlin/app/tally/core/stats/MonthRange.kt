package app.tally.core.stats

import java.time.YearMonth
import java.time.ZoneId

/** 一个月在某时区里的时间范围 [start, endExclusive)，毫秒。相邻两个月首尾相接，不重不漏。 */
data class MonthRange(val start: Long, val endExclusive: Long) {
    operator fun contains(t: Long): Boolean = t >= start && t < endExclusive

    companion object {
        fun of(month: YearMonth, zone: ZoneId): MonthRange = MonthRange(
            month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli(),
            month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli(),
        )
    }
}
