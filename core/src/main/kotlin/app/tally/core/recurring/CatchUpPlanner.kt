package app.tally.core.recurring

import java.time.LocalDate

/**
 * 一条周期账里和“什么时候记”有关的部分。
 * [handledThrough]：这天及以前到期的都处理过了，只增不减；[lastGenerated]：最近一次真正记账的到期日。
 */
data class RecurrenceState(
    val frequency: Frequency,
    val start: LocalDate,
    val handledThrough: LocalDate? = null,
    val lastGenerated: LocalDate? = null,
    val paused: Boolean = false,
)

/** 这次要记的到期日（从早到晚），和记完以后的状态。两者要一起保存。 */
data class CatchUp(val due: List<LocalDate>, val state: RecurrenceState)

object CatchUpPlanner {
    /** 一条周期账一次最多补这么多期，先补最早的，余下的下次再补。 */
    const val MAX_PER_RUN = 120

    /** 没有到期的就原样返回，游标不会因为“今天看过了”而前移。时钟后退只会得到空结果。 */
    fun plan(state: RecurrenceState, today: LocalDate): CatchUp {
        if (state.paused) return CatchUp(emptyList(), state)
        val due = Schedule(state.frequency, state.start).dueDates(state.handledThrough, today).take(MAX_PER_RUN).toList()
        val last = due.lastOrNull() ?: return CatchUp(due, state)
        return CatchUp(due, state.copy(handledThrough = last, lastGenerated = RecurringDates.later(state.lastGenerated, last)))
    }
}
