package app.tally.core.stats

import app.tally.core.entry.EntryType
import java.time.YearMonth
import java.time.ZoneId

/** 一个月的支出、收入、结余（分）。结余 = 收入 − 支出，可以是负数。 */
data class MonthlySummary(val expenseCents: Long, val incomeCents: Long, val balanceCents: Long) {
    companion object {
        fun of(entries: List<StatEntry>, month: YearMonth, zone: ZoneId): MonthlySummary {
            val range = MonthRange.of(month, zone)
            val inMonth = entries.filter { it.occurredAt in range }
            val expense = inMonth.sumOf(EntryType.EXPENSE)
            val income = inMonth.sumOf(EntryType.INCOME)
            return MonthlySummary(expense, income, income - expense)
        }
    }
}
