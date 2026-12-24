package app.tally.core.stats

import app.tally.core.entry.EntryType
import java.time.Instant
import java.time.ZoneId

/** 今日支出：本地日期是 [now] 那一天的支出合计（人民币分），整天都算。 */
object TodayExpense {
    fun of(entries: List<StatEntry>, now: Long, zone: ZoneId): Long {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        // 按当地日历的两个零点划界：夏令时那天不是 24 小时
        val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return entries.filter { it.occurredAt >= start && it.occurredAt < end }.sumOf(EntryType.EXPENSE)
    }
}
