package app.tally.core.stats

import app.tally.core.entry.EntryType
import app.tally.core.stats.ReportFixtures.IDS
import app.tally.core.stats.ReportFixtures.TIMES_2024_2028
import app.tally.core.stats.ReportFixtures.TYPES
import app.tally.core.stats.ReportFixtures.ZONES
import app.tally.core.stats.ReportFixtures.custom
import app.tally.core.stats.ReportFixtures.day
import app.tally.core.stats.ReportFixtures.entry
import app.tally.core.stats.ReportFixtures.month
import app.tally.core.stats.ReportFixtures.report
import app.tally.core.stats.ReportFixtures.week
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.YearMonth
import java.time.temporal.ChronoUnit

class ReportTrendTest {
    private val all = FDec.entries

    private fun Report.cents() = trend.map { it.cents }
    private fun Report.past() = history.map { it.cents }

    // R5-37
    @Test
    fun `December by day with zeros kept and the highest marked`() {
        val r = report(all, month(2026, 12))
        val expected = MutableList(31) { 0L }
        expected[0] = 5500
        expected[2] = 4549
        expected[14] = 500000
        expected[19] = 4000
        assertEquals(TrendUnit.DAY, r.trendUnit)
        assertEquals(expected, r.cents())
        assertEquals((1..31).map { day("2026-12-01").withDayOfMonth(it) }, r.trend.map { it.start })
        assertEquals(14, r.highestIndex)
    }

    // R5-38 (includes the cases moved from YearSummaryTest / StatsYearlyTest)
    @Test
    fun `bucket counts and year figures`() {
        assertEquals(7, report(all, week("2026-12-07")).trend.size)
        assertEquals(29, report(all, month(2028, 2)).trend.size)

        val y2026 = report(all, Period.Year(2026))
        assertEquals(TrendUnit.MONTH, y2026.trendUnit)
        assertEquals(List(10) { 0L } + 100L + 514049L, y2026.cents())
        assertEquals((1..12).map { YearMonth.of(2026, it).atDay(1) }, y2026.trend.map { it.start })
        assertEquals((1..12).map { YearMonth.of(2026, it).atEndOfMonth() }, y2026.trend.map { it.endInclusive })

        val income = report(all, Period.Year(2026), type = EntryType.INCOME)
        assertEquals(1230001L to 715852L, income.totalCents to income.balanceCents)
        assertEquals(List(11) { 0L } + 1230001L, income.cents())

        val y2027 = report(all, Period.Year(2027))
        assertEquals(777L to -777L, y2027.totalCents to y2027.balanceCents)
        assertEquals(listOf(777L) + List(11) { 0L }, y2027.cents())

        val utc = report(all, Period.Year(2026), zone = FDec.UTC)
        assertEquals(514926L, utc.totalCents)
        assertEquals(3100L, utc.trend.getOrNull(10)?.cents)

        val utc2027 = report(all, Period.Year(2027), zone = FDec.UTC)
        assertEquals(0L to 0L, utc2027.totalCents to utc2027.balanceCents)
        assertEquals(List(12) { 0L }, utc2027.cents())
    }

    // R5-39
    @Test
    fun `custom switches to months after 62 days`() {
        val short = report(all, custom("2026-10-01", "2026-12-01"))
        assertEquals(TrendUnit.DAY to 62, short.trendUnit to short.trend.size)
        val long = report(all, custom("2026-10-01", "2026-12-02"))
        assertEquals(TrendUnit.MONTH to 3, long.trendUnit to long.trend.size)
        val one = report(all, custom("2026-12-01", "2026-12-01"))
        assertEquals(listOf(5500L), one.cents())
    }

    // R5-40
    @Test
    fun `month buckets of a custom range are cut at both ends`() {
        val e = listOf(entry(1, 1, "2026-09-14"), entry(2, 2, "2026-09-15"), entry(3, 4, "2026-11-20"), entry(4, 8, "2026-11-21"))
        val r = report(e, custom("2026-09-15", "2026-11-20"))
        assertEquals(
            listOf(
                TrendBucket(day("2026-09-15"), day("2026-09-30"), 2),
                TrendBucket(day("2026-10-01"), day("2026-10-31"), 0),
                TrendBucket(day("2026-11-01"), day("2026-11-20"), 4),
            ),
            r.trend,
        )
        assertEquals(6L, r.totalCents)
    }

    // R5-41
    @Test
    fun `highest takes the earliest on a tie and none when all zero`() {
        val e = listOf(entry(1, 100, "2026-12-09"), entry(2, 100, "2026-12-03"))
        assertEquals(2, report(e, month(2026, 12)).highestIndex)
        assertNull(report(emptyList(), month(2026, 12)).highestIndex)
    }

    // R5-42
    @Test
    fun `six periods ending at the selected one, oldest first`() {
        val months = report(all, month(2026, 12))
        assertEquals((7..12).map { month(2026, it) }, months.history.map { it.period })
        assertEquals(listOf(0L, 0L, 0L, 0L, 100L, 514049L), months.past())

        val years = report(all, Period.Year(2026))
        assertEquals((2021..2026).map { Period.Year(it) }, years.history.map { it.period })
        assertEquals(listOf(0L, 0L, 0L, 0L, 0L, 514149L), years.past())

        val weeks = report(all, week("2026-12-07"))
        assertEquals(
            listOf("2026-11-02", "2026-11-09", "2026-11-16", "2026-11-23", "2026-11-30", "2026-12-07").map { week(it) },
            weeks.history.map { it.period },
        )
        assertEquals(listOf(0L, 0L, 0L, 0L, 10149L, 0L), weeks.past())
    }

    // R5-43
    @Test
    fun `history ends at the selected period, custom has none`() {
        val nov = report(all, month(2026, 11))
        assertEquals(month(2026, 11) as Period to 100L, nov.history.lastOrNull()?.let { (it.period as Period) to it.cents })
        assertEquals(6, nov.history.size)
        val r = report(all, custom("2026-12-01", "2026-12-08"))
        assertEquals(emptyList<PeriodTotal>(), r.history)
        assertEquals(8, r.trend.size)
    }

    // R5-44
    @Test
    fun `buckets cover the period once and history matches each period's own report`(): Unit = runBlocking {
        checkAll(200, Gen.entries(IDS, TIMES_2024_2028, 0..100), ReportFixtures.periods, TYPES, ZONES, Arb.int(-50..150)) { entries, p, type, zone, offset ->
            val today = ReportFixtures.todayNear(p, offset)
            val r = report(entries, p, today, type, zone)
            val days = ChronoUnit.DAYS.between(p.start, p.endInclusive) + 1
            val size = when {
                p is Period.Year -> 12L
                p is Period.Custom && days > 62 -> ChronoUnit.MONTHS.between(YearMonth.from(p.start), YearMonth.from(p.endInclusive)) + 1
                else -> days
            }
            assertEquals(size, r.trend.size.toLong())
            assertEquals(p.start, r.trend.first().start)
            assertEquals(p.endInclusive, r.trend.last().endInclusive)
            r.trend.zipWithNext { a, b -> assertEquals(a.endInclusive.plusDays(1), b.start) }
            for (b in r.trend) {
                assertEquals(ReportFixtures.within(entries, b.start, b.endInclusive, type, zone).sumOf { it.cnyCents }, b.cents)
            }
            assertEquals(r.totalCents, r.trend.sumOf { it.cents })
            val max = r.trend.maxOf { it.cents }
            assertEquals(if (max == 0L) null else r.trend.indexOfFirst { it.cents == max }, r.highestIndex)
            if (p is Period.Custom) {
                assertEquals(0, r.history.size)
            } else {
                assertEquals(6, r.history.size)
                assertEquals(p, r.history.last().period)
                r.history.zipWithNext { a, b -> assertEquals(a.period.next(), b.period) }
                for (h in r.history) assertEquals(report(entries, h.period, today, type, zone).totalCents, h.cents)
                assertEquals(r.totalCents, r.history.last().cents)
            }
        }
    }
}
