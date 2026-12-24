package app.tally.core.recurring

import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** M28-01..03：下一次闹钟时间（当地 9:00，总在“现在”之后）和通知文字。 */
class AlarmPlannerTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")

    private fun at(text: String, zone: ZoneId = shanghai): Instant = LocalDateTime.parse(text).atZone(zone).toInstant()

    private fun monthly(start: String, handled: String? = null, paused: Boolean = false) =
        RecurrenceState(Frequency.MONTHLY, d(start), handled?.let(::d), handled?.let(::d), paused)

    private fun next(now: String, vararg rules: RecurrenceState) = AlarmPlanner.next(rules.toList(), at(now), shanghai)

    @Test
    fun `a future due date rings at nine that day`() {
        assertEquals(at("2026-12-15T09:00"), next("2026-12-08T10:00", monthly("2026-09-15", handled = "2026-11-15")))
    }

    @Test
    fun `due today before nine rings today`() {
        assertEquals(at("2026-12-08T09:00"), next("2026-12-08T08:59:59", monthly("2026-12-08")))
    }

    @Test
    fun `at nine exactly after today was recorded it rings next period`() {
        assertEquals(at("2027-01-08T09:00"), next("2026-12-08T09:00", monthly("2026-12-08", handled = "2026-12-08")))
    }

    @Test
    fun `something still pending rings at the next nine o clock`() {
        val pending = monthly("2026-09-15", handled = "2026-10-15")
        assertEquals(at("2026-12-09T09:00"), next("2026-12-08T10:00", pending))
        assertEquals(at("2026-12-09T09:00"), next("2026-12-08T09:00", pending))
        assertEquals(at("2026-12-08T09:00"), next("2026-12-08T07:00", pending))
    }

    @Test
    fun `the earliest rule wins and paused rules are ignored`() {
        val later = monthly("2026-12-20")
        val sooner = monthly("2026-12-12")
        assertEquals(at("2026-12-12T09:00"), next("2026-12-08T10:00", later, sooner))
        assertEquals(at("2026-12-20T09:00"), next("2026-12-08T10:00", later, sooner.copy(paused = true)))
    }

    @Test
    fun `no rules or only paused or finished rules means no alarm`() {
        // 先确认有规则时确实会给时间，免得“永远返回空”也能过
        assertEquals(at("2026-12-12T09:00"), next("2026-12-08T10:00", monthly("2026-12-12")))
        assertNull(next("2026-12-08T10:00"))
        assertNull(next("2026-12-08T10:00", monthly("2026-12-12", paused = true)))
        assertNull(next("2026-12-08T10:00", monthly("2026-12-12", handled = "2200-12-31")))
    }

    @Test
    fun `nine o clock is in the given zone`() {
        val newYork = ZoneId.of("America/New_York")
        val result = AlarmPlanner.next(listOf(monthly("2026-12-15")), at("2026-12-08T10:00"), newYork)
        assertEquals(at("2026-12-15T09:00", newYork), result)
    }

    @Test
    fun `any rules at any time ring only in the future and at nine`() {
        val base = d("2026-01-01")
        val rule = arbitrary {
            val start = base.plusDays(Arb.long(0L, 900L).bind())
            val handled = if (Arb.boolean().bind()) base.plusDays(Arb.long(0L, 900L).bind()) else null
            RecurrenceState(Arb.enum<Frequency>().bind(), start, handled, handled, Arb.boolean().bind())
        }
        val zones = Arb.element("Asia/Shanghai", "America/New_York", "Europe/London", "UTC").let { names ->
            arbitrary { ZoneId.of(names.bind()) }
        }
        runBlocking {
            checkAll(1000, Arb.list(rule, 0..5), Arb.int(0, 900 * 24 * 3600), zones) { rules, seconds, zone ->
                val now = base.atStartOfDay(zone).toInstant().plusSeconds(seconds.toLong())
                val result = AlarmPlanner.next(rules, now, zone)
                if (rules.all { it.paused }) {
                    assertNull(result)
                } else {
                    assertTrue("$rules $now $result", result != null && result > now)
                    assertEquals(LocalTime.of(9, 0), result!!.atZone(zone).toLocalTime())
                }
            }
        }
    }

    @Test
    fun `the notice says only how many were recorded or that a rate is missing`() {
        runBlocking {
            checkAll(1000, Arb.int(1, 999)) { count -> assertEquals("已自动记 $count 笔周期账", RecurringNotice.recorded(count)) }
        }
        assertEquals("有周期账缺汇率", RecurringNotice.MISSING_RATE)
    }
}
