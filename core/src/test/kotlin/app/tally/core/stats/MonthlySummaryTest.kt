package app.tally.core.stats

import app.tally.core.entry.EntryType
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.YearMonth

class MonthlySummaryTest {
    private val all = FDec.categories.map { it.id }

    // W5-04
    @Test
    fun `December totals in Shanghai`() {
        assertEquals(MonthlySummary(514049, 1230001, 715952), MonthlySummary.of(FDec.entries, FDec.DEC, FDec.SHANGHAI))
    }

    @Test
    fun `November in Shanghai holds only the last-millisecond entry`() {
        assertEquals(MonthlySummary(100, 0, -100), MonthlySummary.of(FDec.entries, YearMonth.of(2026, 11), FDec.SHANGHAI))
    }

    // W5-05
    @Test
    fun `December totals in UTC differ by the boundary entries`() {
        val s = MonthlySummary.of(FDec.entries, FDec.DEC, FDec.UTC)
        assertEquals(511826L, s.expenseCents)
        assertEquals(1230001L, s.incomeCents)
    }

    // W5-06
    @Test
    fun `empty month is all zeros and balance may go negative`() {
        assertEquals(MonthlySummary(0, 0, 0), MonthlySummary.of(emptyList(), FDec.DEC, FDec.SHANGHAI))
        val one = listOf(StatEntry(1, EntryType.EXPENSE, 100, FDec.id("三餐"), FDec.at(2026, 12, 5, 12, 0)))
        assertEquals(MonthlySummary(100, 0, -100), MonthlySummary.of(one, FDec.DEC, FDec.SHANGHAI))
    }

    // W5-07
    @Test
    fun `monthly totals conserve the year's money`(): Unit = runBlocking {
        checkAll(Gen.entries(all)) { entries ->
            val months = (1..12).map { MonthlySummary.of(entries, YearMonth.of(2026, it), FDec.SHANGHAI) }
            for ((i, s) in months.withIndex()) {
                val r = MonthRange.of(YearMonth.of(2026, i + 1), FDec.SHANGHAI)
                val inMonth = entries.filter { it.occurredAt in r }
                assertEquals(inMonth.filter { it.type == EntryType.EXPENSE }.sumOf { it.cnyCents }, s.expenseCents)
                assertEquals(inMonth.filter { it.type == EntryType.INCOME }.sumOf { it.cnyCents }, s.incomeCents)
                assertEquals(s.incomeCents - s.expenseCents, s.balanceCents)
            }
            assertEquals(entries.filter { it.type == EntryType.EXPENSE }.sumOf { it.cnyCents }, months.sumOf { it.expenseCents })
            assertEquals(entries.filter { it.type == EntryType.INCOME }.sumOf { it.cnyCents }, months.sumOf { it.incomeCents })
        }
    }
}
