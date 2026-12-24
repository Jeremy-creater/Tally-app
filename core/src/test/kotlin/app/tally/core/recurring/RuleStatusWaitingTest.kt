package app.tally.core.recurring

import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.money.FxConverter
import app.tally.core.money.RateTable
import app.tally.core.recurring.Frequency.MONTHLY
import app.tally.core.recurring.Frequency.WEEKLY
import app.tally.core.recurring.Frequency.YEARLY
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** 折合不到 0.01 元挂着的期数，以及改内容时哪些挂着的期数会按新内容补记。今天固定 2026-12-08。 */
class RuleStatusWaitingTest {
    private val today = d("2026-12-08")

    /** 1 美元 = 0.001 元：0.01 美元折合不到 1 分，5 美元刚好够。 */
    private val tiny = RateTable(usd = 1_000)
    private val noRate = RateTable(usd = null)
    private val waiting = RecurrenceState(MONTHLY, d("2026-10-15"))
    private val base = RecurringTemplate(EntryType.EXPENSE, 1, Currency.USD, 1, "")

    @Test
    fun `an amount under one fen waits and says why`() {
        assertEquals(RuleStatus(d("2026-12-15"), false, 2, tooSmall = true), RuleStatuses.of(waiting, Currency.USD, tiny, today, 1))
        // 0.499 分舍掉，0.5 分进到 1 分
        assertEquals(RuleStatus(d("2026-12-15"), false, 2, tooSmall = true), RuleStatuses.of(waiting, Currency.USD, tiny, today, 499))
        assertEquals(RuleStatus(d("2026-10-15"), false, 0), RuleStatuses.of(waiting, Currency.USD, tiny, today, 500))
    }

    @Test
    fun `too small is also said before anything is due and while paused`() {
        assertEquals(
            RuleStatus(d("2026-12-15"), false, 0, tooSmall = true),
            RuleStatuses.of(RecurrenceState(MONTHLY, d("2026-12-15")), Currency.USD, tiny, today, 1),
        )
        assertEquals(RuleStatus(null, false, 0, tooSmall = true), RuleStatuses.of(waiting.copy(paused = true), Currency.USD, tiny, today, 1))
    }

    @Test
    fun `rescheduling counts the periods dropped because they are too small`() {
        assertEquals(2, RuleStatuses.droppedByReschedule(waiting, Currency.USD, tiny, today, WEEKLY, waiting.start, 1))
        assertEquals(0, RuleStatuses.droppedByReschedule(waiting, Currency.USD, tiny, today, WEEKLY, waiting.start, 500))
    }

    private fun rewritten(
        after: RecurringTemplate,
        before: RecurringTemplate = base,
        state: RecurrenceState = waiting,
        rates: RateTable = noRate,
        frequency: Frequency = state.frequency,
        start: String = state.start.toString(),
    ) = RuleStatuses.rewrittenBySave(state, before, after, rates, today, frequency, d(start))

    @Test
    fun `changing amount, currency or category rewrites the waiting periods`() {
        assertEquals(2, rewritten(base.copy(originalCents = 2)))
        assertEquals(2, rewritten(base.copy(currency = Currency.CNY)))
        assertEquals(2, rewritten(base.copy(categoryId = 2)))
        assertEquals(2, rewritten(base.copy(originalCents = 500), rates = tiny))
    }

    @Test
    fun `nothing is rewritten without a content change or without anything waiting`() {
        assertEquals(0, rewritten(base))
        assertEquals(0, rewritten(base.copy(note = "假备注")))
        val money = base.copy(originalCents = 1000)
        assertEquals(0, rewritten(money.copy(categoryId = 2), before = money, rates = tiny))
        assertEquals(0, rewritten(base.copy(originalCents = 2), state = waiting.copy(paused = true)))
        assertEquals(0, rewritten(base.copy(originalCents = 2), state = RecurrenceState(MONTHLY, d("2026-12-15"))))
    }

    @Test
    fun `periods dropped by a new schedule are not counted as rewritten`() {
        val state = RecurrenceState(MONTHLY, d("2025-12-08"), handledThrough = d("2026-10-08"))
        assertEquals(1, rewritten(base.copy(originalCents = 2), state = state, frequency = YEARLY))
        assertEquals(0, rewritten(base.copy(originalCents = 2), frequency = WEEKLY))
    }

    @Test
    fun `every waiting period is either dropped or rewritten when the content changes`(): Unit = runBlocking {
        checkAll(
            500,
            Arb.enum<Frequency>(), Arb.int(-400..40), Arb.enum<Frequency>(), Arb.int(0..60),
            Arb.long(1L..2_000L), Arb.boolean(), Arb.boolean(),
        ) { frequency, startOffset, newFrequency, newStartOffset, cents, hasRate, reschedule ->
            val s = RecurrenceState(frequency, today.plusDays(startOffset.toLong()))
            val rates = if (hasRate) tiny else noRate
            val before = base.copy(originalCents = cents)
            val f = if (reschedule) newFrequency else frequency
            val start = if (reschedule) today.plusDays(newStartOffset.toLong()) else s.start

            val status = RuleStatuses.of(s, Currency.USD, rates, today, cents)
            val blocked = !hasRate || FxConverter.toCnyCents(cents, 1_000) == 0L
            assertEquals(if (blocked) Schedule(frequency, s.start).dueDates(null, today).count() else 0, status.waiting)
            assertEquals(hasRate && blocked, status.tooSmall)

            val dropped = RuleStatuses.droppedByReschedule(s, Currency.USD, rates, today, f, start, cents)
            val changed = before.copy(originalCents = cents + 1)
            assertEquals(status.waiting, dropped + RuleStatuses.rewrittenBySave(s, before, changed, rates, today, f, start))
            assertEquals(0, RuleStatuses.rewrittenBySave(s, before, before, rates, today, f, start))
        }
    }
}
