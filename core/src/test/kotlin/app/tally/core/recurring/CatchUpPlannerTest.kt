package app.tally.core.recurring

import app.tally.core.recurring.Frequency.MONTHLY
import app.tally.core.recurring.Frequency.WEEKLY
import app.tally.core.recurring.Frequency.YEARLY
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.orNull
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 到期日计算和补记计划。 */
class CatchUpPlannerTest {
    private fun rule(frequency: Frequency, start: String, handled: String? = null) =
        RecurrenceState(frequency, d(start), handled?.let(::d))

    private fun due(state: RecurrenceState, today: String) = CatchUpPlanner.plan(state, d(today)).due

    // M26-01
    @Test
    fun `monthly on the 31st uses month end and returns to the 31st`() {
        val expected = dates("2027-01-31", "2027-02-28", "2027-03-31", "2027-04-30", "2027-05-31")
        val start = rule(MONTHLY, "2027-01-31")
        assertEquals(expected, due(start, "2027-05-31"))

        var state = start
        val pieces = dates("2027-01-31", "2027-02-28", "2027-03-31", "2027-04-30", "2027-05-31").flatMap { today ->
            CatchUpPlanner.plan(state, today).also { state = it.state }.due
        }
        assertEquals(expected, pieces)
        assertEquals(d("2027-05-31"), state.handledThrough)
        assertEquals(d("2027-05-31"), state.lastGenerated)
    }

    // M26-02
    @Test
    fun `monthly handles leap February and the year boundary`() {
        assertEquals(dates("2028-01-30", "2028-02-29", "2028-03-30"), due(rule(MONTHLY, "2028-01-30"), "2028-03-30"))
        assertEquals(dates("2027-01-29", "2027-02-28", "2027-03-29"), due(rule(MONTHLY, "2027-01-29"), "2027-03-29"))
        assertEquals(dates("2026-12-31", "2027-01-31"), due(rule(MONTHLY, "2026-12-31"), "2027-01-31"))
    }

    // M26-03
    @Test
    fun `yearly on 29 February comes back in the next leap year`() {
        assertEquals(
            dates("2028-02-29", "2029-02-28", "2030-02-28", "2031-02-28", "2032-02-29"),
            due(rule(YEARLY, "2028-02-29"), "2032-03-01"),
        )
    }

    // M26-04
    @Test
    fun `start day and today are both included, handled days are not`() {
        assertEquals(
            dates("2026-12-08", "2026-12-15", "2026-12-22", "2026-12-29", "2027-01-05"),
            due(rule(WEEKLY, "2026-12-08"), "2027-01-05"),
        )
        assertEquals(dates("2026-12-08"), due(rule(WEEKLY, "2026-12-08"), "2026-12-08"))
        assertEquals(dates(), due(rule(WEEKLY, "2026-12-09"), "2026-12-08"))
        assertEquals(dates(), due(rule(WEEKLY, "2026-12-01", handled = "2026-12-08"), "2026-12-08"))
    }

    @Test
    fun `a run with nothing due changes nothing`() {
        val state = RecurrenceState(MONTHLY, d("2026-12-15"), d("2026-11-15"), d("2026-11-15"))
        assertEquals(CatchUp(emptyList(), state), CatchUpPlanner.plan(state, d("2026-12-08")))
    }

    @Test
    fun `next gives the first occurrence after a day`() {
        val schedule = Schedule(MONTHLY, d("2027-01-31"))
        assertEquals(d("2027-01-31"), schedule.next(null))
        assertEquals(d("2027-01-31"), schedule.next(d("2026-06-01")))
        assertEquals(d("2027-02-28"), schedule.next(d("2027-01-31")))
        assertEquals(d("2027-03-31"), schedule.next(d("2027-02-28")))
    }

    // M26-05
    @Test
    fun `planning in two pieces equals planning once and matches the anchored dates`(): Unit = runBlocking {
        checkAll(
            PropTestConfig(iterations = 1000),
            Arb.enum<Frequency>(), Arb.int(0..1500), Arb.int(-60..60).orNull(0.3), Arb.int(-30..800), Arb.int(-30..800),
        ) { frequency, startOffset, handledOffset, a, b ->
            val start = d("2027-01-01").plusDays(startOffset.toLong())
            val handled = handledOffset?.let { start.plusDays(it.toLong()) }
            val t1 = start.plusDays(minOf(a, b).toLong())
            val t2 = start.plusDays(maxOf(a, b).toLong())
            val state = RecurrenceState(frequency, start, handled)

            val once = CatchUpPlanner.plan(state, t2)
            val first = CatchUpPlanner.plan(state, t1)
            val second = CatchUpPlanner.plan(first.state, t2)

            assertEquals(anchored(frequency, start).filter { it <= t2 && (handled == null || it > handled) }, once.due)
            assertEquals(once.due, first.due + second.due)
            assertEquals(once.state, second.state)
            assertEquals(CatchUp(emptyList(), once.state), CatchUpPlanner.plan(once.state, t2))
            assertEquals(once.due.size, once.due.map { period(frequency, it) }.distinct().size)
        }
    }

    // M26-06
    @Test
    fun `a clock that goes backwards never repeats a date or lowers the cursor`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.enum<Frequency>(), Arb.list(Arb.int(-30..800), 1..8)) { frequency, offsets ->
            val start = d("2027-01-31")
            var state = RecurrenceState(frequency, start)
            val produced = mutableListOf<java.time.LocalDate>()
            for (offset in offsets) {
                val run = CatchUpPlanner.plan(state, start.plusDays(offset.toLong()))
                assertTrue(notLower(state.handledThrough, run.state.handledThrough))
                assertTrue(notLower(state.lastGenerated, run.state.lastGenerated))
                produced += run.due
                state = run.state
            }
            val latest = start.plusDays(offsets.max().toLong())
            assertEquals(anchored(frequency, start).filter { it <= latest }, produced)
        }
    }

    // M26-07
    @Test
    fun `at most 120 per run, oldest first, the rest next time`() {
        val start = d("2024-01-01")
        fun weeks(range: IntRange) = range.map { start.plusWeeks(it.toLong()) }
        for (count in listOf(120, 121, 250)) {
            val today = start.plusWeeks(count - 1L)
            var state = RecurrenceState(WEEKLY, start)
            val first = CatchUpPlanner.plan(state, today)
            assertEquals("$count", weeks(0 until 120), first.due)
            assertEquals("$count", start.plusWeeks(119), first.state.handledThrough)
            assertEquals("$count", start.plusWeeks(119), first.state.lastGenerated)

            state = first.state
            val all = first.due.toMutableList()
            while (true) {
                val run = CatchUpPlanner.plan(state, today)
                if (run.due.isEmpty()) break
                assertTrue(run.due.size <= 120)
                all += run.due
                state = run.state
            }
            assertEquals("$count", weeks(0 until count), all)
        }
    }

    // M26-08
    @Test
    fun `a paused rule produces nothing and keeps its cursor`() {
        val state = RecurrenceState(MONTHLY, d("2026-01-15"), d("2026-09-15"), d("2026-09-15"), paused = true)
        assertEquals(CatchUp(emptyList(), state), CatchUpPlanner.plan(state, d("2027-05-01")))
    }

    @Test
    fun `dates at the edge of the calendar do not crash`() {
        val far = java.time.LocalDate.MAX
        val early = java.time.LocalDate.MIN
        for (frequency in Frequency.entries) {
            assertEquals(dates(), CatchUpPlanner.plan(RecurrenceState(frequency, far), d("2026-12-08")).due)
            assertEquals(dates(), CatchUpPlanner.plan(RecurrenceState(frequency, d("2026-12-08")), early).due)
            val handledFar = RecurrenceState(frequency, d("2026-12-08"), far, far)
            assertEquals(CatchUp(emptyList(), handledFar), CatchUpPlanner.plan(handledFar, far))
            assertEquals(null, Schedule(frequency, far).next(far))
        }
        // 手机时间调得离谱时，也只生成到 2200 年底
        assertEquals(dates("2200-12-01"), CatchUpPlanner.plan(RecurrenceState(MONTHLY, d("2200-12-01")), far).due)
        // 起始日离谱地早：从 1900 年开始算，照样分批
        val old = CatchUpPlanner.plan(RecurrenceState(YEARLY, early.withMonth(3).withDayOfMonth(1), early), d("1902-06-01"))
        assertEquals(dates("1900-03-01", "1901-03-01", "1902-03-01"), old.due)
    }
}
