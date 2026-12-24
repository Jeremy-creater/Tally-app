package app.tally.core.stats

import app.tally.core.stats.ReportFixtures.custom
import app.tally.core.stats.ReportFixtures.day
import app.tally.core.stats.ReportFixtures.month
import app.tally.core.stats.ReportFixtures.week
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.DayOfWeek
import java.time.YearMonth
import java.time.temporal.ChronoUnit

class PeriodTest {
    private fun Period.bounds() = start.toString() to endInclusive.toString()
    private fun Period.days() = ChronoUnit.DAYS.between(start, endInclusive) + 1

    // R5-01
    @Test
    fun `a week runs Monday to Sunday`() {
        for (d in listOf("2026-12-08", "2026-12-07", "2026-12-13")) {
            assertEquals("2026-12-07" to "2026-12-13", week(d).bounds())
        }
        assertEquals("2026-11-30" to "2026-12-06", week("2026-12-06").bounds())
    }

    // R5-02
    @Test
    fun `a week may span New Year`() {
        val w = week("2027-01-01")
        assertEquals("2026-12-28" to "2027-01-03", w.bounds())
        assertEquals("2026-12-21" to "2026-12-27", w.previous().bounds())
        assertEquals("2027-01-04" to "2027-01-10", w.next().bounds())
    }

    // R5-03
    @Test
    fun `leap February, leap year and the month before January`() {
        assertEquals(29L, month(2028, 2).days())
        assertEquals(366L, Period.Year(2028).days())
        assertEquals(month(2026, 12), month(2027, 1).previous())
        assertEquals("2026-12-01" to "2026-12-31", month(2027, 1).previous().bounds())
    }

    // R5-04
    @Test
    fun `default custom range is the last 30 days ending today`() {
        val p = Period.Custom.default(day("2026-12-08"))
        assertEquals("2026-11-09" to "2026-12-08", p.bounds())
        assertEquals(30L, p.days())
    }

    // R5-05
    @Test
    fun `custom range limits`() {
        fun of(a: String, b: String) = Period.Custom.of(day(a), day(b))
        assertEquals(custom("2026-12-08", "2026-12-08"), of("2026-12-08", "2026-12-08"))
        assertEquals(1L, of("2026-12-08", "2026-12-08")!!.days())
        assertNull(of("2026-12-08", "2026-12-07"))
        assertEquals(custom("2017-01-01", "2026-12-31"), of("2017-01-01", "2026-12-31"))
        assertNull(of("2017-01-01", "2027-01-01"))
    }

    // Added after green: the constructors refuse what `of` would never build
    @Test
    fun `constructors reject a non-Monday week and an invalid custom range`() {
        assertThrows(IllegalArgumentException::class.java) { Period.Week(day("2026-12-08")) }
        assertThrows(IllegalArgumentException::class.java) { custom("2026-12-08", "2026-12-07") }
    }

    // R5-06
    @Test
    fun `previous and next are inverse and leave no gap`(): Unit = runBlocking {
        checkAll(1000, Arb.int(0..40_000), Arb.int(0..2)) { offset, tier ->
            val date = day("1990-01-01").plusDays(offset.toLong())
            val p: Period.Stepped = when (tier) {
                0 -> Period.Week.of(date)
                1 -> Period.Month(YearMonth.from(date))
                else -> Period.Year(date.year)
            }
            assertEquals(true, date >= p.start && date <= p.endInclusive)
            assertEquals(p, p.next().previous())
            assertEquals(p, p.previous().next())
            assertEquals(p.endInclusive.plusDays(1), p.next().start)
            assertEquals(p.start.minusDays(1), p.previous().endInclusive)
            when (p) {
                is Period.Week -> {
                    assertEquals(7L, p.days())
                    assertEquals(DayOfWeek.MONDAY, p.start.dayOfWeek)
                }
                is Period.Month -> assertEquals(date.lengthOfMonth().toLong(), p.days())
                is Period.Year -> assertEquals(date.lengthOfYear().toLong(), p.days())
            }
        }
    }
}
