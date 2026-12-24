package app.tally.core.recurring

import app.tally.core.recurring.Frequency.MONTHLY
import app.tally.core.recurring.Frequency.WEEKLY
import app.tally.core.recurring.Frequency.YEARLY
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.pair
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 修改、暂停、恢复、清空对游标的影响。今天是 2026-12-08（周二）。 */
class RuleEditsTest {
    private val today = d("2026-12-08")

    private fun state(frequency: Frequency, start: String, handled: String?, generated: String?, paused: Boolean = false) =
        RecurrenceState(frequency, d(start), handled?.let(::d), generated?.let(::d), paused)

    private fun firstAfterEdit(s: RecurrenceState) = Schedule(s.frequency, s.start).next(s.handledThrough)

    // M26-08
    @Test
    fun `resume skips the paused periods but keeps one due today`() {
        val paused = state(MONTHLY, "2026-01-15", "2026-09-15", "2026-09-15", paused = true)
        val resumed = RuleEdits.resume(paused, today)
        assertEquals(state(MONTHLY, "2026-01-15", "2026-12-07", "2026-09-15"), resumed)
        assertEquals(d("2026-12-15"), firstAfterEdit(resumed))

        val onThe8th = RuleEdits.resume(state(MONTHLY, "2026-09-08", "2026-09-08", "2026-09-08", paused = true), today)
        assertEquals(dates("2026-12-08"), CatchUpPlanner.plan(onThe8th, today).due)

        val doneToday = state(MONTHLY, "2026-09-08", "2026-12-08", "2026-12-08", paused = true)
        assertEquals(doneToday.copy(paused = false), RuleEdits.resume(doneToday, today))
    }

    @Test
    fun `pause only sets the flag, and resuming a running rule drops nothing`() {
        val running = state(MONTHLY, "2026-01-15", "2026-09-15", "2026-09-15")
        assertEquals(running.copy(paused = true), RuleEdits.pause(running))
        assertEquals(running, RuleEdits.resume(running, today))
    }

    // M26-09: 只改金额、备注、分类、币种时，周期和首次日期原样传进来
    @Test
    fun `saving with the same frequency and first date leaves the cursor alone`() {
        val s = state(MONTHLY, "2026-01-15", "2026-09-15", "2026-09-15")
        assertEquals(s, RuleEdits.reschedule(s, MONTHLY, d("2026-01-15"), today))
    }

    // M26-10
    @Test
    fun `a schedule edit never records the same month, week or year again`() {
        fun edit(s: RecurrenceState, frequency: Frequency, start: String) = RuleEdits.reschedule(s, frequency, d(start), today)

        val a = edit(state(MONTHLY, "2026-10-01", "2026-12-01", "2026-12-01"), MONTHLY, "2026-12-20")
        assertEquals(state(MONTHLY, "2026-12-20", "2026-12-31", "2026-12-01"), a)
        assertEquals(d("2027-01-20"), firstAfterEdit(a))

        val b = edit(state(WEEKLY, "2026-11-10", "2026-12-08", "2026-12-08"), WEEKLY, "2026-12-10")
        assertEquals(state(WEEKLY, "2026-12-10", "2026-12-13", "2026-12-08"), b)
        assertEquals(d("2026-12-17"), firstAfterEdit(b))

        val c = edit(state(MONTHLY, "2026-10-01", "2026-12-01", "2026-12-01"), YEARLY, "2026-12-25")
        assertEquals(state(YEARLY, "2026-12-25", "2026-12-31", "2026-12-01"), c)
        assertEquals(d("2027-12-25"), firstAfterEdit(c))

        val never = edit(state(MONTHLY, "2026-12-20", null, null), MONTHLY, "2026-12-08")
        assertEquals(state(MONTHLY, "2026-12-08", "2026-12-07", null), never)
        assertEquals(dates("2026-12-08"), CatchUpPlanner.plan(never, today).due)

        val ahead = edit(state(MONTHLY, "2026-10-01", "2026-12-31", null), WEEKLY, "2026-12-09")
        assertEquals(d("2026-12-31"), ahead.handledThrough)
    }

    @Test
    fun `changing only the frequency or only the first date is a schedule edit`() {
        val s = state(MONTHLY, "2026-10-01", "2026-10-01", null)
        assertEquals(d("2026-12-07"), RuleEdits.reschedule(s, WEEKLY, s.start, today).handledThrough)
        assertEquals(d("2026-12-07"), RuleEdits.reschedule(s, MONTHLY, d("2026-12-09"), today).handledThrough)
    }

    @Test
    fun `a week runs from Monday to Sunday`() {
        fun cursor(generated: String) =
            RuleEdits.reschedule(state(MONTHLY, "2026-01-01", null, generated), WEEKLY, d("2026-12-09"), today).handledThrough
        assertEquals(d("2026-12-13"), cursor("2026-12-07")) // 周一
        assertEquals(d("2026-12-13"), cursor("2026-12-13")) // 周日
        assertEquals(d("2026-12-20"), cursor("2026-12-14")) // 下周一
    }

    @Test
    fun `wipe raises the cursor to yesterday and never lowers it`() {
        val pending = state(MONTHLY, "2026-01-15", "2026-10-15", "2026-10-15")
        assertEquals(pending.copy(handledThrough = d("2026-12-07")), RuleEdits.afterWipe(pending, today))
        val done = state(MONTHLY, "2026-01-08", "2026-12-08", "2026-12-08")
        assertEquals(done, RuleEdits.afterWipe(done, today))
        val fresh = state(MONTHLY, "2026-12-08", null, null, paused = true)
        val wiped = RuleEdits.afterWipe(fresh, today)
        assertEquals(fresh.copy(handledThrough = d("2026-12-07")), wiped)
    }

    @Test
    fun `edits at the edge of the calendar do not crash and stay within 1900 to 2200`() {
        for (frequency in Frequency.entries) {
            for (edge in listOf(LocalDate.MIN, LocalDate.MAX)) {
                val s = RecurrenceState(frequency, edge, null, edge, paused = true)
                val results = listOf(
                    RuleEdits.resume(s, edge),
                    RuleEdits.afterWipe(s, edge),
                    RuleEdits.reschedule(s, frequency, d("2026-12-09"), edge),
                )
                for (r in results) {
                    assertTrue("$frequency $edge $r", r.handledThrough!! in d("1900-01-01")..d("2200-12-31"))
                }
            }
        }
        val lastWeek = RecurrenceState(MONTHLY, d("2200-01-01"), null, d("2200-12-31"))
        assertEquals(d("2200-12-31"), RuleEdits.reschedule(lastWeek, WEEKLY, d("2200-12-31"), today).handledThrough)
    }

    private enum class Op { RUN, ADVANCE, PAUSE, RESUME, EDIT, WIPE }

    // M26-11
    @Test
    fun `no sequence of operations records a date or period twice`(): Unit = runBlocking {
        val step = Arb.pair(Arb.enum<Op>(), Arb.pair(Arb.enum<Frequency>(), Arb.int(0..45)))
        checkAll(PropTestConfig(iterations = 1000), Arb.enum<Frequency>(), Arb.list(step, 1..40)) { initial, steps ->
            var now = d("2026-12-08")
            var s = RecurrenceState(initial, now)
            val produced = mutableListOf<LocalDate>()
            var pausedOn: LocalDate? = null
            val pausedSpans = mutableListOf<Pair<LocalDate, LocalDate>>()
            for ((op, args) in steps) {
                val (frequency, n) = args
                val before = s
                when (op) {
                    Op.RUN -> {
                        val run = CatchUpPlanner.plan(s, now)
                        for (day in run.due) {
                            produced.lastOrNull()?.let { last ->
                                assertTrue("$last then $day", day > last)
                                assertTrue("$last and $day share a ${s.frequency} period", period(s.frequency, last) != period(s.frequency, day))
                            }
                            for ((from, to) in pausedSpans) assertTrue("$day was paused", day <= from || day >= to)
                            produced += day
                        }
                        s = run.state
                    }
                    Op.ADVANCE -> now = now.plusDays(n.toLong())
                    Op.PAUSE -> {
                        if (!s.paused) pausedOn = now
                        s = RuleEdits.pause(s)
                    }
                    Op.RESUME -> {
                        if (s.paused) pausedSpans += pausedOn!! to now
                        s = RuleEdits.resume(s, now)
                    }
                    Op.EDIT -> s = RuleEdits.reschedule(s, frequency, now.plusDays(n.toLong()), now)
                    Op.WIPE -> s = RuleEdits.afterWipe(s, now)
                }
                assertTrue(notLower(before.handledThrough, s.handledThrough))
                assertTrue(notLower(before.lastGenerated, s.lastGenerated))
            }
        }
    }
}
