package app.tally.core.recurring

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 下一次闹钟定在什么时候：当地时间上午 9 点，总在“现在”之后。 */
object AlarmPlanner {
    private val RING = LocalTime.of(9, 0)

    /**
     * 没暂停的周期账里最早要记的那天的 9 点。那个时刻已经过了（今天到期、或缺汇率等原因还挂着），
     * 就定在下一个 9 点再试。没有要记的返回 null。
     */
    fun next(rules: List<RecurrenceState>, now: Instant, zone: ZoneId): Instant? {
        val due = rules.filterNot { it.paused }
            .mapNotNull { Schedule(it.frequency, it.start).next(it.handledThrough) }
            .minOrNull() ?: return null
        fun ringOn(day: LocalDate) = day.atTime(RING).atZone(zone).toInstant()
        if (ringOn(due) > now) return ringOn(due)
        val today = now.atZone(zone).toLocalDate()
        return ringOn(today).takeIf { it > now } ?: ringOn(today.plusDays(1))
    }
}
