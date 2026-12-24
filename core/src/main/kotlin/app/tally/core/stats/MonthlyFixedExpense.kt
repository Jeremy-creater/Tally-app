package app.tally.core.stats

import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.money.MoneyResult
import app.tally.core.money.RateTable
import app.tally.core.recurring.Frequency
import app.tally.core.recurring.RecurrenceState
import app.tally.core.recurring.RuleStatuses
import java.math.BigInteger
import java.time.LocalDate

/** 算每月固定支出要用到的周期账内容。 */
data class FixedExpenseRule(
    val type: EntryType,
    val currency: Currency,
    val originalCents: Long,
    val state: RecurrenceState,
)

/**
 * [totalCnyCents]：每月固定支出（人民币分）；[activeCount]：生效中的支出周期账数；
 * [excludedCount]：生效中但没算进合计的数（缺汇率，或单期折合不到 0.01 元）；[pausedCount]：暂停的数。
 */
data class MonthlyFixedExpense(val totalCnyCents: Long, val excludedCount: Int, val activeCount: Int, val pausedCount: Int)

/** 每月固定支出（PRD F8-6）：按现在的汇率，每周 ×52÷12，每月 ×1，每年 ÷12。 */
object MonthlyFixedExpenses {
    /** 原币分 × 汇率（百万分之一）× 每年期数，除以这个数得到每月人民币分。 */
    private val DIVISOR = BigInteger.valueOf(12L * 1_000_000L)
    private val HALF = DIVISOR.shiftRight(1)

    fun of(rules: List<FixedExpenseRule>, rates: RateTable, today: LocalDate): MonthlyFixedExpense {
        var sum = BigInteger.ZERO
        var excluded = 0
        var active = 0
        var paused = 0
        for (rule in rules) {
            if (rule.type != EntryType.EXPENSE) continue
            if (rule.state.paused) {
                paused++
                continue
            }
            val status = RuleStatuses.of(rule.state, rule.currency, rates, today, rule.originalCents)
            if (status.next == null) continue
            active++
            val rate = rates.rate(rule.currency)
            if (rate !is MoneyResult.Ok || status.tooSmall) {
                excluded++
                continue
            }
            sum += BigInteger.valueOf(rule.originalCents) *
                BigInteger.valueOf(rate.value) *
                BigInteger.valueOf(timesPerYear(rule.state.frequency))
        }
        // 全部加完只舍入一次（.5 进位）。用 BigDecimal 的 longValueExact：BigInteger 的同名方法安卓 12 才有。
        val total = ((sum + HALF) / DIVISOR).toBigDecimal().longValueExact()
        return MonthlyFixedExpense(total, excluded, active, paused)
    }

    private fun timesPerYear(frequency: Frequency): Long = when (frequency) {
        Frequency.WEEKLY -> 52
        Frequency.MONTHLY -> 12
        Frequency.YEARLY -> 1
    }
}
