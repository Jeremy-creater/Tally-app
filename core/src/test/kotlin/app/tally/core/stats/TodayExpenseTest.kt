package app.tally.core.stats

import app.tally.core.entry.EntryType
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** M44-01..06：今日支出 = 本地日期是今天的支出合计（人民币分）。全部假数据。 */
class TodayExpenseTest {
    private val sh = ZoneId.of("Asia/Shanghai")
    private val la = ZoneId.of("America/Los_Angeles")
    private val ny = ZoneId.of("America/New_York")

    private fun at(text: String, zone: ZoneId = sh): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private var nextId = 0L
    private fun expense(cents: Long, at: Long) = StatEntry(++nextId, EntryType.EXPENSE, cents, 1, at)
    private fun income(cents: Long, at: Long) = StatEntry(++nextId, EntryType.INCOME, cents, 1, at)

    // M44-01
    @Test
    fun `the whole local day counts, from midnight up to but not including the next`() {
        val entries = listOf(
            expense(1, at("2026-12-07T23:59:59.999")),
            expense(20, at("2026-12-08T00:00")),
            expense(300, at("2026-12-08T23:59:59.999")),
            expense(4000, at("2026-12-09T00:00")),
        )
        assertEquals(320L, TodayExpense.of(entries, at("2026-12-08T12:00"), sh))
        assertEquals(0L, TodayExpense.of(emptyList(), at("2026-12-08T12:00"), sh))
    }

    // M44-02
    @Test
    fun `only today's expenses in converted yuan, never income or the same day elsewhere`() {
        val entries = listOf(
            expense(1250, at("2026-12-08T08:00")),
            income(99999, at("2026-12-08T09:00")),
            // 外币账：统计用的 StatEntry 只带折合人民币
            expense(712, at("2026-12-08T10:00")),
            expense(5000, at("2026-11-08T10:00")),
            expense(5000, at("2025-12-08T10:00")),
        )
        assertEquals(1962L, TodayExpense.of(entries, at("2026-12-08T12:00"), sh))
    }

    // M44-03
    @Test
    fun `the zone passed in decides the day and a later now moves to the next day`() {
        val entries = listOf(expense(10, at("2026-12-07T20:00")), expense(500, at("2026-12-08T01:00")))
        val now = at("2026-12-08T10:00")
        assertEquals(500L, TodayExpense.of(entries, now, sh))
        // 洛杉矶此刻是 12-07 18:00；两笔分别是当地 12-07 04:00 和 09:00
        assertEquals(510L, TodayExpense.of(entries, now, la))
        assertEquals(0L, TodayExpense.of(entries, at("2026-12-09T00:00"), sh))
        assertEquals(10L, TodayExpense.of(entries, at("2026-12-07T23:59:59.999"), sh))
    }

    // M44-04
    @Test
    fun `daylight saving days of 23 and 25 hours are whole days`() {
        for (day in listOf("2026-03-08", "2026-11-01")) {
            val date = LocalDate.parse(day)
            val first = date.atStartOfDay(ny).toInstant().toEpochMilli()
            val end = date.plusDays(1).atStartOfDay(ny).toInstant().toEpochMilli()
            val entries = listOf(expense(1, first - 1), expense(20, first), expense(300, end - 1), expense(4000, end))
            assertEquals(day, 320L, TodayExpense.of(entries, at("${day}T12:00", ny), ny))
        }
    }

    /** 集中在午夜、月末、年末附近的时刻。 */
    private val instants: Arb<Long> = Arb.bind(
        Arb.element("2026-12-01T00:00", "2026-12-08T00:00", "2027-01-01T00:00", "2026-03-08T00:00"),
        Arb.element(-86_400_000L, -3_600_000L, -1L, 0L, 1L, 3_600_000L, 86_399_999L, 86_400_000L),
        Arb.long(-1000L..1000L),
    ) { base, offset, jitter -> at(base) + offset + jitter }

    private val entries = Arb.list(
        Arb.bind(Arb.enum<EntryType>(), Arb.long(1L..1_000_000L), instants) { type, cents, at -> StatEntry(0, type, cents, 1, at) },
        0..40,
    )

    private val zones = Arb.element(sh, la, ny, ZoneId.of("UTC"))

    // M44-05
    @Test
    fun `equals a filter by local date and never exceeds that month's expense`(): Unit = runBlocking {
        checkAll(entries, instants, zones) { list, now, zone ->
            fun date(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
            val expected = list.filter { it.type == EntryType.EXPENSE && date(it.occurredAt) == date(now) }.sumOf { it.cnyCents }
            val today = TodayExpense.of(list, now, zone)
            assertEquals(expected, today)
            assertTrue(today >= 0)
            assertTrue(today <= MonthlySummary.of(list, YearMonth.from(date(now)), zone).expenseCents)
        }
    }

    // M44-06
    @Test
    fun `order does not matter, a today expense adds exactly itself, income and other days add nothing`(): Unit = runBlocking {
        checkAll(entries, instants, Arb.long(1L..1_000_000L)) { list, now, cents ->
            val base = TodayExpense.of(list, now, sh)
            assertEquals(base, TodayExpense.of(list.shuffled(java.util.Random(cents)), now, sh))
            assertEquals(base + cents, TodayExpense.of(list + StatEntry(0, EntryType.EXPENSE, cents, 1, now), now, sh))
            assertEquals(base, TodayExpense.of(list + StatEntry(0, EntryType.INCOME, cents, 1, now), now, sh))
            assertEquals(base, TodayExpense.of(list + StatEntry(0, EntryType.EXPENSE, cents, 1, now - 3 * 86_400_000L), now, sh))
        }
    }
}
