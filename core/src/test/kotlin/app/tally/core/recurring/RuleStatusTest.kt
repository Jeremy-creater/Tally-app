package app.tally.core.recurring

import app.tally.core.money.Currency
import app.tally.core.money.RateTable
import app.tally.core.recurring.Frequency.MONTHLY
import app.tally.core.recurring.Frequency.WEEKLY
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.orNull
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 周期账列表上显示什么，以及暂停、改期会丢掉几期缺汇率挂着的账。今天固定 2026-12-08。 */
class RuleStatusTest {
    private val today = d("2026-12-08")
    private val noRate = RateTable(usd = null)
    private val withRate = RateTable(usd = 7_000_000)

    private fun state(frequency: Frequency, start: String, handled: String? = null, paused: Boolean = false) =
        RecurrenceState(frequency, d(start), handled?.let(::d), paused = paused)

    private fun of(state: RecurrenceState, currency: Currency = Currency.CNY, rates: RateTable = noRate) =
        RuleStatuses.of(state, currency, rates, today)

    @Test
    fun `the next date is the first one not yet handled`() {
        assertEquals(RuleStatus(d("2026-12-15"), false, 0), of(state(MONTHLY, "2026-12-15")))
        assertEquals(RuleStatus(d("2027-01-08"), false, 0), of(state(MONTHLY, "2026-12-08", handled = "2026-12-08")))
        assertEquals(RuleStatus(d("2026-12-08"), false, 0), of(state(MONTHLY, "2026-12-08")))
    }

    @Test
    fun `a paused rule has no next date and nothing waiting`() {
        assertEquals(RuleStatus(null, true, 0), of(state(MONTHLY, "2026-10-15", paused = true), Currency.USD))
    }

    @Test
    fun `a missing rate counts the periods waiting and shows the next one still ahead`() {
        val waiting = state(MONTHLY, "2026-10-15")
        assertEquals(RuleStatus(d("2026-12-15"), true, 2), of(waiting, Currency.USD))
        assertEquals(RuleStatus(d("2026-12-15"), true, 0), of(state(MONTHLY, "2026-12-15"), Currency.USDT))
        assertEquals(RuleStatus(d("2026-10-15"), false, 0), of(waiting, Currency.USD, withRate))
    }

    @Test
    fun `changing the schedule drops the waiting periods, keeping one due today that the new schedule still has`() {
        fun dropped(state: RecurrenceState, frequency: Frequency, start: String, currency: Currency = Currency.USD, rates: RateTable = noRate) =
            RuleStatuses.droppedByReschedule(state, currency, rates, today, frequency, d(start))

        val waiting = state(MONTHLY, "2026-10-15")
        assertEquals(0, dropped(waiting, MONTHLY, "2026-10-15"))
        assertEquals(2, dropped(waiting, WEEKLY, "2026-10-15"))
        assertEquals(2, dropped(waiting, MONTHLY, "2026-12-20"))
        assertEquals(0, dropped(waiting, WEEKLY, "2026-10-15", rates = withRate))
        assertEquals(0, dropped(waiting, WEEKLY, "2026-10-15", currency = Currency.CNY))
        // 11-08、12-08 挂着；新安排今天仍到期，只丢 11-08
        assertEquals(1, dropped(state(MONTHLY, "2026-11-08"), WEEKLY, "2026-12-08"))
    }

    @Test
    fun `waiting is positive only with a missing rate and an active rule, and drops never exceed it`(): Unit = runBlocking {
        checkAll(
            500,
            Arb.enum<Frequency>(), Arb.int(-400..40), Arb.int(-400..40).orNull(0.3),
            Arb.boolean(), Arb.boolean(), Arb.enum<Frequency>(), Arb.int(0..60),
        ) { frequency, startOffset, handledOffset, paused, hasRate, newFrequency, newStartOffset ->
            val s = RecurrenceState(frequency, today.plusDays(startOffset.toLong()), handledOffset?.let { today.plusDays(it.toLong()) }, paused = paused)
            val rates = if (hasRate) withRate else noRate
            val status = RuleStatuses.of(s, Currency.USD, rates, today)
            val pending = if (paused) 0 else Schedule(frequency, s.start).dueDates(s.handledThrough, today).count()
            assertEquals(if (hasRate) 0 else pending, status.waiting)
            assertEquals(!hasRate, status.missingRate)
            status.next?.let { assertTrue(s.handledThrough == null || it > s.handledThrough) }

            val dropped = RuleStatuses.droppedByReschedule(s, Currency.USD, rates, today, newFrequency, today.plusDays(newStartOffset.toLong()))
            assertTrue(dropped in 0..status.waiting)
            assertEquals(0, RuleStatuses.droppedByReschedule(s, Currency.USD, rates, today, frequency, s.start))
        }
    }
}
