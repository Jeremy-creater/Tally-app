package app.tally.core.stats

import app.tally.core.entry.EntryType
import app.tally.core.money.AmountParser
import app.tally.core.stats.ReportFixtures.IDS
import app.tally.core.stats.ReportFixtures.NEW_YORK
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
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class ReportFiguresTest {
    private val all = FDec.entries
    private val dec = month(2026, 12)

    // R5-07
    @Test
    fun `December expense seen on the 8th`() {
        val r = report(all, dec)
        assertEquals(514049L, r.totalCents)
        assertEquals(6, r.count)
        assertEquals(715952L, r.balanceCents)
        assertEquals(1256L, r.averageCents)
    }

    // R5-08
    @Test
    fun `a finished month divides by all its days`() {
        val r = report(all, dec, today = day("2027-01-05"))
        assertEquals(514049L, r.totalCents)
        assertEquals(16582L, r.averageCents)
    }

    // R5-09
    @Test
    fun `income view keeps the same balance`() {
        val r = report(all, dec, type = EntryType.INCOME)
        assertEquals(1230001L, r.totalCents)
        assertEquals(715952L, r.balanceCents)
        assertEquals(0L, r.averageCents)
    }

    // R5-10
    @Test
    fun `a week crossing two months`() {
        val r = report(all, week("2026-11-30"))
        assertEquals(10149L, r.totalCents)
        assertEquals(1450L, r.averageCents)
    }

    // R5-11
    @Test
    fun `first day of the month averages over one day`() {
        val r = report(listOf(entry(1, 700, "2026-12-01")), dec, today = day("2026-12-01"))
        assertEquals(700L, r.averageCents)
    }

    // R5-12
    @Test
    fun `average rounds half up`() {
        fun avg(cents: Long, today: String) = report(listOf(entry(1, cents, "2026-12-01")), dec, today = day(today)).averageCents
        assertEquals(3L, avg(5, "2026-12-02"))
        assertEquals(2L, avg(7, "2026-12-03"))
        assertEquals(3L, avg(8, "2026-12-03"))
    }

    // R5-13
    @Test
    fun `a period that has not started has a total but no average or comparison`() {
        val r = report(listOf(entry(1, 500, "2027-01-10")), month(2027, 1))
        assertEquals(500L, r.totalCents)
        assertNull(r.averageCents)
        assertEquals(Comparison.None, r.comparison)
    }

    // R5-14
    @Test
    fun `year 2026 averages per month and leaves future entries out of the average`() {
        val r = report(all, Period.Year(2026))
        assertEquals(514149L, r.totalCents)
        assertEquals(846L, r.averageCents)
        assertEquals(715852L, r.balanceCents)
        assertEquals(Comparison.None, r.comparison)
    }

    // R5-15
    @Test
    fun `year average counts the current month`() {
        val r = report(listOf(entry(1, 300, "2027-01-10")), Period.Year(2027), today = day("2027-03-15"))
        assertEquals(100L, r.averageCents)
    }

    // R5-16
    @Test
    fun `custom average uses elapsed days only`() {
        val entries = listOf(entry(1, 800, "2026-12-02"), entry(2, 100, "2026-12-20"))
        val r = report(entries, custom("2026-12-01", "2026-12-31"))
        assertEquals(900L, r.totalCents)
        assertEquals(100L, r.averageCents)
        assertNull(report(entries, custom("2026-12-09", "2026-12-31")).averageCents)
    }

    // R5-17
    @Test
    fun `custom shows the record count of the viewed type instead of a comparison`() {
        val entries = listOf(
            entry(1, 100, "2026-11-09"),
            entry(2, 100, "2026-11-20"),
            entry(3, 100, "2026-12-08"),
            entry(4, 100, "2026-11-10", "工资", EntryType.INCOME),
            entry(5, 100, "2026-12-01", "工资", EntryType.INCOME),
        )
        val r = report(entries, custom("2026-11-09", "2026-12-08"))
        assertEquals(3, r.count)
        assertNull(r.comparison)
        val withFuture = report(entries + entry(6, 100, "2026-12-30"), custom("2026-12-01", "2026-12-31"))
        assertEquals(2, withFuture.count)
        assertNull(withFuture.comparison)
    }

    // R5-18
    @Test
    fun `a later time today still counts as today`() {
        val r = report(listOf(entry(1, 800, "2026-12-08", time = "23:00")), dec)
        assertEquals(100L, r.averageCents)
    }

    // R5-19
    @Test
    fun `the zone decides which month an entry belongs to`() {
        val e = listOf(StatEntry(1, EntryType.EXPENSE, 900, FDec.id("三餐"), java.time.Instant.parse("2026-11-30T16:30:00Z").toEpochMilli()))
        assertEquals(900L, report(e, dec).totalCents)
        assertEquals(0L, report(e, month(2026, 11)).totalCents)
        assertEquals(0L, report(e, dec, zone = FDec.UTC).totalCents)
        assertEquals(900L, report(e, month(2026, 11), zone = FDec.UTC).totalCents)
    }

    // R5-20
    @Test
    fun `daylight saving does not move the end of a week`() {
        val e = listOf(
            entry(1, 100, "2026-03-08", time = "23:30", zone = NEW_YORK),
            entry(2, 999, "2026-03-09", time = "00:30", zone = NEW_YORK),
        )
        val r = report(e, week("2026-03-02"), zone = NEW_YORK)
        assertEquals(100L, r.totalCents)
        assertEquals(day("2026-03-08") to 100L, r.trend.lastOrNull()?.let { it.start to it.cents })
    }

    // R5-21
    @Test
    fun `very large totals do not overflow`() {
        val e = entry(1, AmountParser.MAX_CENTS, "2026-12-02")
        val r = report(List(100_000) { e.copy(id = it + 1L) }, dec)
        assertEquals(100_000_000_000_000L, r.totalCents)
        assertEquals(12_500_000_000_000L, r.averageCents)
        assertEquals(listOf(100), r.shares.map { it.parent.percent })
        assertEquals(100_000, r.count)
    }

    // R5-22
    @Test
    fun `figures equal a date-filtering oracle and ignore input order`(): Unit = runBlocking {
        checkAll(
            300,
            Gen.entries(IDS, TIMES_2024_2028, 0..150),
            ReportFixtures.periods,
            TYPES,
            Arb.int(-50..150),
            ZONES,
        ) { entries, p, type, offset, zone ->
            val today = ReportFixtures.todayNear(p, offset)
            val r = report(entries, p, today, type, zone)
            val mine = ReportFixtures.within(entries, p.start, p.endInclusive, type, zone)
            val total = mine.sumOf { it.cnyCents }
            fun sumOf(t: EntryType) = ReportFixtures.within(entries, p.start, p.endInclusive, t, zone).sumOf { it.cnyCents }
            assertEquals(total, r.totalCents)
            assertEquals(mine.size, r.count)
            assertEquals(sumOf(EntryType.INCOME) - sumOf(EntryType.EXPENSE), r.balanceCents)
            assertEquals(ReportFixtures.oracleAverage(entries, p, type, today, zone), r.averageCents)
            assertEquals(total, r.trend.sumOf { it.cents })
            assertEquals(total, r.shares.sumOf { it.parent.share.cents })
            assertEquals(total, r.ranked.sumOf { it.cnyCents })
            assertEquals(r, report(entries.shuffled(Random(offset)), p, today, type, zone))
        }
    }

    // R5-23
    @Test
    fun `a future-dated entry adds to the total but not to average or comparison`(): Unit = runBlocking {
        checkAll(
            200,
            Gen.entries(IDS, TIMES_2024_2028, 0..100),
            ReportFixtures.stepped,
            Arb.long(1L..1_000_000L),
            Arb.int(0..99),
        ) { entries, p, x, offset ->
            val today = minOf(ReportFixtures.todayNear(p, offset), p.endInclusive.minusDays(1))
            val extraDay = today.plusDays(1)
            val extra = entry(9999, x, extraDay.toString())
            val before = report(entries, p, today)
            val after = report(entries + extra, p, today)
            assertEquals(before.totalCents + x, after.totalCents)
            assertEquals(before.averageCents, after.averageCents)
            assertEquals(before.comparison, after.comparison)
        }
    }

    // R5-24
    @Test
    fun `entries outside every range used change nothing`(): Unit = runBlocking {
        checkAll(200, Gen.entries(IDS, TIMES_2024_2028, 0..100), ReportFixtures.periods, Arb.int(-50..150)) { entries, p, offset ->
            val today = ReportFixtures.todayNear(p, offset)
            var oldest: Period = p
            if (p is Period.Stepped) {
                var s: Period.Stepped = p
                repeat(5) { s = s.previous() }
                oldest = s
            }
            val outside = listOf(
                entry(9001, 123, oldest.start.minusDays(1).toString()),
                entry(9002, 456, p.endInclusive.plusDays(1).toString()),
                entry(9003, 789, oldest.start.minusDays(1).toString(), "工资", EntryType.INCOME),
                entry(9004, 321, p.endInclusive.plusDays(1).toString(), "工资", EntryType.INCOME),
            )
            assertEquals(report(entries, p, today), report(entries + outside, p, today))
        }
    }

    // R5-25
    @Test
    fun `swapping every type with the viewed type mirrors the report`(): Unit = runBlocking {
        fun EntryType.flip() = if (this == EntryType.EXPENSE) EntryType.INCOME else EntryType.EXPENSE
        checkAll(200, Gen.entries(IDS, TIMES_2024_2028, 0..100), ReportFixtures.periods, TYPES, Arb.int(-50..150)) { entries, p, type, offset ->
            val today = ReportFixtures.todayNear(p, offset)
            val a = report(entries, p, today, type)
            val b = report(entries.map { it.copy(type = it.type.flip()) }, p, today, type.flip())
            assertEquals(a.totalCents, b.totalCents)
            assertEquals(a.averageCents, b.averageCents)
            assertEquals(a.comparison, b.comparison)
            assertEquals(a.trend, b.trend)
            assertEquals(a.history, b.history)
            assertEquals(a.ranked.map { it.cnyCents }, b.ranked.map { it.cnyCents })
            assertEquals(a.balanceCents, -b.balanceCents)
        }
    }

    // G2 (core part): the report works on the converted CNY amount, USD 200.00 @7.1234 = 1424.68
    @Test
    fun `a foreign entry counts with its converted amount`() {
        val cny = app.tally.core.money.FxConverter.toCnyCents(20000, 7_123_400)
        assertEquals(142468L, cny)
        val usd = entry(11, cny, "2026-12-05")
        val r = report(all + usd, dec)
        assertEquals(656517L, r.totalCents)
        assertEquals(listOf(4L, 11L), r.top.take(2).map { it.id })
        assertEquals(142468L, r.ranked.getOrNull(1)?.cnyCents)
        val meals = DrillDown.Direct(FDec.id("三餐")).select(r.ranked, FDec.categories)
        assertEquals(listOf(11L, 1L), meals.map { it.id })
    }
}
