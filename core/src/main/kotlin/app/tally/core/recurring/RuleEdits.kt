package app.tally.core.recurring

import java.time.LocalDate

/**
 * 用户操作对周期账状态的影响。游标只会抬高，不会降低。
 * 调用方在修改、暂停前要先按旧状态补记一次，否则已到期还没记的会丢。
 */
object RuleEdits {
    /**
     * 保存周期和首次日期。两样都没变（只改了金额、备注等）时状态不动；
     * 变了就从今天起按新安排记，并且跳过最近记过账的那一周/月/年（按新周期算）。
     */
    fun reschedule(state: RecurrenceState, frequency: Frequency, start: LocalDate, today: LocalDate): RecurrenceState {
        if (frequency == state.frequency && start == state.start) return state
        var cursor = raised(state.handledThrough, today)
        state.lastGenerated?.let {
            val periodEnd = frequency.periodEnd(RecurringDates.clamp(it))
            cursor = RecurringDates.later(cursor, RecurringDates.clamp(periodEnd))
        }
        return state.copy(frequency = frequency, start = start, handledThrough = cursor)
    }

    fun pause(state: RecurrenceState): RecurrenceState = state.copy(paused = true)

    /** 暂停期间的不补；今天到期的照记。本来就没暂停的原样返回。 */
    fun resume(state: RecurrenceState, today: LocalDate): RecurrenceState =
        if (!state.paused) state else state.copy(paused = false, handledThrough = raised(state.handledThrough, today))

    /** 清空账目后，今天以前到期的不能再补出来。 */
    fun afterWipe(state: RecurrenceState, today: LocalDate): RecurrenceState =
        state.copy(handledThrough = raised(state.handledThrough, today))

    /** 游标至少抬到昨天。 */
    private fun raised(handledThrough: LocalDate?, today: LocalDate): LocalDate {
        val yesterday = RecurringDates.clamp(RecurringDates.clamp(today).minusDays(1))
        return RecurringDates.later(handledThrough, yesterday)
    }
}
