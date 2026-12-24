package app.tally.core.stats

import app.tally.core.entry.EntryType
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class DailyGroupsTest {
    private val dec = FDec.DEC
    private val sh = FDec.SHANGHAI

    private fun d(day: Int) = LocalDate.of(2026, 12, day)

    // W5-14
    @Test
    fun `December days newest first with per-day totals`() {
        with(FDec) {
            assertEquals(
                listOf(
                    DayGroup(d(31), 30001, 0, listOf(E7)),
                    DayGroup(d(20), 0, 4000, listOf(E10)),
                    DayGroup(d(15), 0, 500000, listOf(E4)),
                    DayGroup(d(10), 1200000, 0, listOf(E6)),
                    DayGroup(d(3), 0, 4549, listOf(E5, E3)),
                    DayGroup(d(1), 0, 5500, listOf(E2, E1)),
                ),
                DailyGroups.of(entries, dec, sh),
            )
        }
    }

    // W5-14b
    @Test
    fun `same-time entries are ordered by id, newest id first, whatever the input order`() {
        val t = FDec.at(2026, 12, 2, 10, 0)
        val e7 = StatEntry(7, EntryType.EXPENSE, 100, FDec.id("三餐"), t)
        val e3 = StatEntry(3, EntryType.EXPENSE, 100, FDec.id("三餐"), t)
        for (input in listOf(listOf(e7, e3), listOf(e3, e7))) {
            assertEquals(listOf(DayGroup(d(2), 0, 200, listOf(e7, e3))), DailyGroups.of(input, dec, sh))
        }
    }

    // W5-15
    @Test
    fun `every entry of the month lands in exactly one day and totals reconcile`(): Unit = runBlocking {
        val times = FDec.at(2026, 11, 28, 0, 0) until FDec.at(2027, 1, 3, 0, 0)
        checkAll(Gen.entries(FDec.categories.map { it.id }, times = times, size = 0..80)) { entries ->
            val days = DailyGroups.of(entries, dec, sh)
            val inMonth = entries.filter { it.occurredAt in MonthRange.of(dec, sh) }
            assertEquals(inMonth.map { it.id }.sorted(), days.flatMap { it.entries }.map { it.id }.sorted())
            assertEquals(days.map { it.date }.sortedDescending().distinct(), days.map { it.date })
            val s = MonthlySummary.of(entries, dec, sh)
            assertEquals(s.expenseCents, days.sumOf { it.expenseCents })
            assertEquals(s.incomeCents, days.sumOf { it.incomeCents })
            for (g in days) {
                assertTrue(g.entries.isNotEmpty())
                assertTrue(g.entries.all { Instant.ofEpochMilli(it.occurredAt).atZone(sh).toLocalDate() == g.date })
                assertEquals(g.entries.filter { it.type == EntryType.EXPENSE }.sumOf { it.cnyCents }, g.expenseCents)
                assertEquals(g.entries.filter { it.type == EntryType.INCOME }.sumOf { it.cnyCents }, g.incomeCents)
                assertEquals(g.entries.sortedWith(compareByDescending<StatEntry> { it.occurredAt }.thenByDescending { it.id }), g.entries)
            }
        }
    }
}
