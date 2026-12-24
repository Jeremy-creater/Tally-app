package app.tally.core.export

import io.kotest.property.Arb
import io.kotest.property.arbitrary.localDate
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 导出页的范围选项（本月 / 上月 / 全部 / 自定义）→ 起止日期和默认文件名。 */
class ExportPeriodTest {
    private val today = LocalDate.of(2026, 12, 8)

    @Test
    fun `this month and last month cover whole calendar months`() {
        assertEquals(LocalDate.of(2026, 12, 1) to LocalDate.of(2026, 12, 31), ExportPeriod.ThisMonth.dates(today))
        assertEquals(LocalDate.of(2026, 11, 1) to LocalDate.of(2026, 11, 30), ExportPeriod.LastMonth.dates(today))
    }

    @Test
    fun `last month wraps the year and knows leap February`() {
        assertEquals(LocalDate.of(2025, 12, 1) to LocalDate.of(2025, 12, 31), ExportPeriod.LastMonth.dates(LocalDate.of(2026, 1, 15)))
        assertEquals(LocalDate.of(2028, 2, 1) to LocalDate.of(2028, 2, 29), ExportPeriod.LastMonth.dates(LocalDate.of(2028, 3, 31)))
    }

    @Test
    fun `all has no date limit and custom keeps its dates`() {
        assertNull(ExportPeriod.All.dates(today))
        val custom = ExportPeriod.Custom(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 15))
        assertEquals(LocalDate.of(2026, 12, 1) to LocalDate.of(2026, 12, 15), custom.dates(today))
    }

    @Test
    fun `default file names`() {
        assertEquals("tally-2026-12.csv", ExportPeriod.ThisMonth.fileName(today))
        assertEquals("tally-2026-11.csv", ExportPeriod.LastMonth.fileName(today))
        assertEquals("tally-all-2026-12-08.csv", ExportPeriod.All.fileName(today))
        assertEquals(
            "tally-2026-12-01_2026-12-15.csv",
            ExportPeriod.Custom(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 15)).fileName(today),
        )
    }

    @Test
    fun `this month always contains today and last month ends the day before this month starts`(): Unit = runBlocking {
        checkAll(Arb.localDate(LocalDate.of(2000, 1, 1), LocalDate.of(2100, 12, 31))) { d ->
            val (from, to) = ExportPeriod.ThisMonth.dates(d)!!
            assertTrue(!d.isBefore(from) && !d.isAfter(to))
            val (_, lastTo) = ExportPeriod.LastMonth.dates(d)!!
            assertEquals(from.minusDays(1), lastTo)
        }
    }
}
