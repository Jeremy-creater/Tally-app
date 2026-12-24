package app.tally.core.export

import java.time.LocalDate
import java.time.ZoneId

/** 起始日期晚于结束日期。 */
class InvalidRange(val from: LocalDate, val to: LocalDate) : IllegalArgumentException("开始日期 $from 晚于结束日期 $to")

/**
 * 按日历日期选账：[from] 和 [to] 两天都算在内，按 [zone] 的整天计算。
 * 换成毫秒就是 [startMillis, endExclusiveMillis)；相邻两段（a..b 和 b+1..c）首尾相接，不重不漏。
 */
class DateRangeFilter(val from: LocalDate, val to: LocalDate, val zone: ZoneId) {
    init {
        if (from.isAfter(to)) throw InvalidRange(from, to)
    }

    val startMillis: Long = from.atStartOfDay(zone).toInstant().toEpochMilli()
    val endExclusiveMillis: Long = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    operator fun contains(t: Long): Boolean = t >= startMillis && t < endExclusiveMillis

    /** 留下发生时间在范围内的，保持原来的顺序。 */
    fun <T> filter(items: List<T>, at: (T) -> Long): List<T> = items.filter { at(it) in this }
}
