package app.tally.core.stats

import app.tally.core.entry.EntryType
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** 不限月份的按天分组（按标签查看、备注搜索用）。 */
class DailyGroupsAllTest {
    private val sh = FDec.SHANGHAI

    @Test
    fun `entries from different years are grouped by day, newest first`() {
        val a = StatEntry(1, EntryType.EXPENSE, 100, 1, FDec.at(2025, 12, 3, 9, 0))
        val b = StatEntry(2, EntryType.INCOME, 700, 1, FDec.at(2026, 12, 3, 9, 0))
        val c = StatEntry(3, EntryType.EXPENSE, 50, 1, FDec.at(2026, 12, 3, 18, 0))
        assertEquals(
            listOf(
                DayGroup(LocalDate.of(2026, 12, 3), 700, 50, listOf(c, b)),
                DayGroup(LocalDate.of(2025, 12, 3), 0, 100, listOf(a)),
            ),
            DailyGroups.all(listOf(a, b, c), sh),
        )
        assertEquals(emptyList<DayGroup>(), DailyGroups.all(emptyList(), sh))
    }

    /** 守恒：每笔账正好出现一次，整体仍是新的在前，各天合计加起来等于总数。 */
    @Test
    fun `grouping loses and invents nothing`(): Unit = runBlocking {
        val times = FDec.at(2025, 1, 1, 0, 0) until FDec.at(2027, 1, 1, 0, 0)
        checkAll(Gen.entries(listOf(1L, 2L), times = times, size = 0..80)) { entries ->
            val days = DailyGroups.all(entries, sh)
            val newestFirst = entries.sortedWith(compareByDescending<StatEntry> { it.occurredAt }.thenByDescending { it.id })
            assertEquals(newestFirst, days.flatMap { it.entries })
            assertEquals(days.map { it.date }.distinct().sortedDescending(), days.map { it.date })
            assertEquals(entries.filter { it.type == EntryType.EXPENSE }.sumOf { it.cnyCents }, days.sumOf { it.expenseCents })
            assertEquals(entries.filter { it.type == EntryType.INCOME }.sumOf { it.cnyCents }, days.sumOf { it.incomeCents })
            for (g in days) {
                assertEquals(listOf(g.date), g.entries.map { Instant.ofEpochMilli(it.occurredAt).atZone(sh).toLocalDate() }.distinct())
            }
        }
    }
}
