package app.tally.core.stats

import app.tally.core.entry.EntryType
import app.tally.core.stats.ReportFixtures.IDS
import app.tally.core.stats.ReportFixtures.TYPES
import app.tally.core.stats.ReportFixtures.ZONES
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
import org.junit.Test

class ReportComparisonTest {
    private val all = FDec.entries

    private fun compare(entries: List<StatEntry>, p: Period, today: String, type: EntryType = EntryType.EXPENSE) =
        report(entries, p, today = day(today), type = type).comparison

    // R5-26: whole previous month used would give Up(9949)
    @Test
    fun `only the same leading days of the previous month are compared`() {
        assertEquals(Comparison.None, compare(all, month(2026, 12), "2026-12-08"))
    }

    // R5-27
    @Test
    fun `a finished month compares whole months`() {
        assertEquals(Comparison.Up(513949), compare(all, month(2026, 12), "2027-01-05"))
    }

    // R5-28
    @Test
    fun `an unfinished week compares the same days of last week`() {
        assertEquals(Comparison.Down(5600), compare(all, week("2026-12-07"), "2026-12-08"))
    }

    // R5-29
    @Test
    fun `a long month against a short February`() {
        val e = listOf(entry(1, 100, "2027-02-28"), entry(2, 700, "2027-03-31"))
        assertEquals(Comparison.Up(600), compare(e, month(2027, 3), "2027-03-31"))
        assertEquals(Comparison.Down(100), compare(e, month(2027, 3), "2027-03-30"))
    }

    // R5-30
    @Test
    fun `the last day of a period still counts as unfinished`() {
        val e = listOf(entry(1, 100, "2027-04-02"), entry(2, 900, "2027-03-31"), entry(3, 40, "2027-03-30"))
        assertEquals(Comparison.Up(60), compare(e, month(2027, 4), "2027-04-30"))
        assertEquals(Comparison.Down(840), compare(e, month(2027, 4), "2027-05-01"))
    }

    // R5-31
    @Test
    fun `a finished February compares with the whole of January`() {
        val e = listOf(entry(1, 500, "2027-01-31"), entry(2, 200, "2027-02-10"))
        assertEquals(Comparison.Down(300), compare(e, month(2027, 2), "2027-03-10"))
    }

    // R5-32
    @Test
    fun `year comparison counts days`() {
        val e = listOf(entry(1, 100, "2027-03-02"), entry(2, 999, "2027-03-03"), entry(3, 150, "2028-01-01"))
        assertEquals(Comparison.Up(50), compare(e, Period.Year(2028), "2028-03-01"))
    }

    // R5-33
    @Test
    fun `equal amounts are Same`() {
        val e = listOf(entry(1, 300, "2026-11-01"), entry(2, 999, "2026-11-02"), entry(3, 300, "2026-12-01"))
        assertEquals(Comparison.Same, compare(e, month(2026, 12), "2026-12-01"))
    }

    // R5-34
    @Test
    fun `a dash when the previous span has no record of the viewed type`() {
        val onlyIncome = listOf(entry(1, 500, "2026-11-02", "工资", EntryType.INCOME), entry(2, 300, "2026-12-02"))
        assertEquals(Comparison.None, compare(onlyIncome, month(2026, 12), "2026-12-08"))
        assertEquals(Comparison.None, compare(listOf(entry(1, 300, "2026-12-02")), month(2026, 12), "2026-12-08"))
    }

    // R5-35
    @Test
    fun `nothing this period is a decrease, nothing in both is a dash`() {
        assertEquals(Comparison.Down(400), compare(listOf(entry(1, 400, "2026-11-02")), month(2026, 12), "2026-12-08"))
        assertEquals(Comparison.None, compare(emptyList(), month(2026, 12), "2026-12-08"))
    }

    // R5-36
    @Test
    fun `comparison equals an oracle built from day counts`(): Unit = runBlocking {
        val times = FDec.at(2024, 6, 1, 0, 0) until FDec.at(2028, 1, 1, 0, 0)
        checkAll(500, Gen.entries(IDS, times, 0..120), ReportFixtures.periods, TYPES, Arb.int(-50..150), ZONES) { entries, p, type, offset, zone ->
            val today = ReportFixtures.todayNear(p, offset)
            assertEquals(
                ReportFixtures.oracleComparison(entries, p, type, today, zone),
                report(entries, p, today, type, zone).comparison,
            )
        }
    }
}
