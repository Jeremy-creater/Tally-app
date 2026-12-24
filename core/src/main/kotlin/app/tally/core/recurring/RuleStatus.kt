package app.tally.core.recurring

import app.tally.core.money.Currency
import app.tally.core.money.FxConverter
import app.tally.core.money.MoneyResult
import app.tally.core.money.RateTable
import java.time.LocalDate

/**
 * 周期账现在的情况。[next]：下一次要记的日期（暂停或以后不会再记时为 null）；
 * [missingRate]：它的币种还没有汇率；[tooSmall]：按现在的汇率折合不到 0.01 元；
 * [waiting]：到期了但因为这两个原因之一挂着的期数。
 */
data class RuleStatus(val next: LocalDate?, val missingRate: Boolean, val waiting: Int, val tooSmall: Boolean = false)

object RuleStatuses {
    /** 有挂着的期数时，[RuleStatus.next] 是今天以后的下一期（挂着的另外用 waiting 说）。 */
    fun of(
        state: RecurrenceState,
        currency: Currency,
        rates: RateTable,
        today: LocalDate,
        originalCents: Long? = null,
    ): RuleStatus {
        val rate = rates.rate(currency)
        val missingRate = rate is MoneyResult.Err
        // 不给金额就不判断折合后是否太小
        val tooSmall = rate is MoneyResult.Ok && originalCents != null && FxConverter.toCnyCents(originalCents, rate.value) <= 0
        if (state.paused) return RuleStatus(null, missingRate, 0, tooSmall)
        val schedule = Schedule(state.frequency, state.start)
        val waiting = if (missingRate || tooSmall) pending(state, today).count() else 0
        val after = if (waiting > 0) RecurringDates.later(state.handledThrough, today) else state.handledThrough
        return RuleStatus(schedule.next(after), missingRate, waiting, tooSmall)
    }

    /**
     * 改成 [frequency]、[start] 会丢掉几期挂着的账。两样都没变时是 0；
     * 今天到期、新安排下今天仍然到期的那期不算丢。
     */
    fun droppedByReschedule(
        state: RecurrenceState,
        currency: Currency,
        rates: RateTable,
        today: LocalDate,
        frequency: Frequency,
        start: LocalDate,
        originalCents: Long? = null,
    ): Int {
        if (of(state, currency, rates, today, originalCents).waiting == 0) return 0
        val changed = RuleEdits.reschedule(state, frequency, start, today)
        if (changed == state) return 0
        val kept = pending(changed, today).toSet()
        return pending(state, today).count { it !in kept }
    }

    /**
     * 保存后有几期挂着的账会按新内容补记：改了金额、币种或分类时，是挂着的期数减去改期丢掉的；
     * 这三样都没改时是 0。
     */
    fun rewrittenBySave(
        state: RecurrenceState,
        before: RecurringTemplate,
        after: RecurringTemplate,
        rates: RateTable,
        today: LocalDate,
        frequency: Frequency,
        start: LocalDate,
    ): Int {
        val same = before.originalCents == after.originalCents && before.currency == after.currency &&
            before.categoryId == after.categoryId
        if (same) return 0
        val waiting = of(state, before.currency, rates, today, before.originalCents).waiting
        return waiting - droppedByReschedule(state, before.currency, rates, today, frequency, start, before.originalCents)
    }

    private fun pending(state: RecurrenceState, today: LocalDate): Sequence<LocalDate> =
        Schedule(state.frequency, state.start).dueDates(state.handledThrough, today)
}
