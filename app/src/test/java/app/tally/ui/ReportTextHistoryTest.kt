package app.tally.ui

import app.tally.core.stats.Period
import app.tally.core.stats.PeriodTotal
import app.tally.ui.report.ReportText
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Test

/** 近 6 期柱子下面的字：当前这一期和过去的期。 */
class ReportTextHistoryTest {
    private val today = LocalDate.parse("2026-12-08")

    private fun label(p: Period.Stepped) = ReportText.historyLabel(PeriodTotal(p, 100), today)

    @Test
    fun `the current week, month and year are named relative to today`() {
        assertEquals("本周", label(Period.Week.of(today)))
        assertEquals("本月", label(Period.Month(YearMonth.of(2026, 12))))
        assertEquals("今年", label(Period.Year(2026)))
    }

    @Test
    fun `past weeks, months and years show their date`() {
        assertEquals("11/30", label(Period.Week.of(LocalDate.parse("2026-12-06"))))
        assertEquals("11月", label(Period.Month(YearMonth.of(2026, 11))))
        assertEquals("2025", label(Period.Year(2025)))
    }
}
