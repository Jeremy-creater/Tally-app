package app.tally.core.stats

import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

class MonthRangeTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val newYork = ZoneId.of("America/New_York")

    // W5-01
    @Test
    fun `December 2026 in Shanghai starts and ends at local midnight`() {
        assertEquals(MonthRange(1_796_054_400_000, 1_798_732_800_000), MonthRange.of(YearMonth.of(2026, 12), shanghai))
    }

    // W5-02
    @Test
    fun `range is half-open and follows the calendar and daylight saving`() {
        val feb = MonthRange.of(YearMonth.of(2028, 2), shanghai)
        assertEquals(2_505_600_000L, feb.endExclusive - feb.start)
        val mar = MonthRange.of(YearMonth.of(2026, 3), newYork)
        assertEquals(2_674_800_000L, mar.endExclusive - mar.start)
        for (r in listOf(feb, mar)) {
            assertTrue(r.start in r)
            assertTrue(r.endExclusive - 1 in r)
            assertFalse(r.endExclusive in r)
            assertFalse(r.start - 1 in r)
        }
    }

    // W5-03
    @Test
    fun `months partition time with no gap or overlap`(): Unit = runBlocking {
        val from = Instant.parse("2000-01-01T00:00:00Z").toEpochMilli()
        val to = Instant.parse("2100-01-01T00:00:00Z").toEpochMilli()
        checkAll(Arb.long(from until to), Arb.element(shanghai, newYork, ZoneId.of("UTC"))) { t, zone ->
            val m = YearMonth.from(Instant.ofEpochMilli(t).atZone(zone))
            val around = listOf(m.minusMonths(1), m, m.plusMonths(1))
            assertEquals(listOf(m), around.filter { t in MonthRange.of(it, zone) })
            assertEquals(MonthRange.of(m, zone).endExclusive, MonthRange.of(m.plusMonths(1), zone).start)
        }
    }
}
