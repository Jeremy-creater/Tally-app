package app.tally.core.stats

import app.tally.core.entry.EntryType
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** 某一天的收入、支出和当天的账。 */
data class DayGroup(val date: LocalDate, val incomeCents: Long, val expenseCents: Long, val entries: List<StatEntry>)

/** 账目按天分组：新的日子在前；一天之内时间新的在前，同一时刻 id 大的在前。 */
object DailyGroups {
    /** 只取当月的账。 */
    fun of(entries: List<StatEntry>, month: YearMonth, zone: ZoneId): List<DayGroup> {
        val range = MonthRange.of(month, zone)
        return all(entries.filter { it.occurredAt in range }, zone)
    }

    /** 给进来的账全部分组，不限月份。 */
    fun all(entries: List<StatEntry>, zone: ZoneId): List<DayGroup> =
        entries.sortedWith(NEWEST_FIRST)
            .groupBy { Instant.ofEpochMilli(it.occurredAt).atZone(zone).toLocalDate() }
            .map { (day, list) -> DayGroup(day, list.sumOf(EntryType.INCOME), list.sumOf(EntryType.EXPENSE), list) }
}
