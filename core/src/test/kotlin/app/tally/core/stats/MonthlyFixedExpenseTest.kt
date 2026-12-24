package app.tally.core.stats

import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.money.RateTable
import app.tally.core.recurring.Frequency
import app.tally.core.recurring.RecurrenceState
import app.tally.core.recurring.d
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.orNull
import io.kotest.property.checkAll
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 每月固定支出合计（PRD F8-6）。结果按（合计, 未计入, 生效, 暂停）写。 */
class MonthlyFixedExpenseTest {
    private val today = d("2026-12-15")

    /** 没设任何外币汇率。 */
    private val r0 = RateTable(usd = null)

    private fun rule(
        cents: Long,
        currency: Currency = Currency.CNY,
        frequency: Frequency = Frequency.MONTHLY,
        type: EntryType = EntryType.EXPENSE,
        start: String = "2026-12-20",
        handled: String? = null,
        paused: Boolean = false,
    ) = FixedExpenseRule(
        type,
        currency,
        cents,
        RecurrenceState(frequency, d(start), handled?.let(::d), handled?.let(::d), paused),
    )

    private fun of(rules: List<FixedExpenseRule>, rates: RateTable = r0) = MonthlyFixedExpenses.of(rules, rates, today)

    private fun result(total: Long, excluded: Int, active: Int, paused: Int) =
        MonthlyFixedExpense(total, excluded, active, paused)

    // 1
    @Test
    fun `no rules give four zeros`() {
        assertEquals(result(0, 0, 0, 0), of(emptyList()))
    }

    // 2
    @Test
    fun `each frequency is converted to a month`() {
        val weekly = rule(1000, frequency = Frequency.WEEKLY)
        val monthly = rule(1000, frequency = Frequency.MONTHLY)
        val yearly = rule(1000, frequency = Frequency.YEARLY)
        assertEquals(result(4333, 0, 1, 0), of(listOf(weekly)))
        assertEquals(result(1000, 0, 1, 0), of(listOf(monthly)))
        assertEquals(result(83, 0, 1, 0), of(listOf(yearly)))
        assertEquals(result(5417, 0, 3, 0), of(listOf(weekly, monthly, yearly)))
    }

    // 3
    @Test
    fun `half a cent rounds up`() {
        val totals = listOf(5L to 0L, 6L to 1L, 17L to 1L, 18L to 2L, 30L to 3L)
        for ((cents, total) in totals) {
            assertEquals("cents=$cents", result(total, 0, 1, 0), of(listOf(rule(cents, frequency = Frequency.YEARLY))))
        }
    }

    // 4
    @Test
    fun `rounding happens once on the sum`() {
        assertEquals(result(1, 0, 6, 0), of(List(6) { rule(1, frequency = Frequency.YEARLY) }))
        assertEquals(result(13, 0, 3, 0), of(List(3) { rule(1, frequency = Frequency.WEEKLY) }))
    }

    // 5
    @Test
    fun `half boundary stays exact on a large sum`() {
        val rates = RateTable(usd = 1_000_000_000, usdt = 1)
        val big = rule(1_000_000_000, Currency.USD, Frequency.YEARLY)
        assertEquals(
            result(83_333_333_333, 0, 2, 0),
            of(listOf(big, rule(1_999_999, Currency.USDT, Frequency.YEARLY)), rates),
        )
        assertEquals(
            result(83_333_333_334, 0, 2, 0),
            of(listOf(big, rule(2_000_000, Currency.USDT, Frequency.YEARLY)), rates),
        )
    }

    // 6
    @Test
    fun `largest amounts and rates do not overflow`() {
        val rates = RateTable(usd = 1_000_000_000)
        val max = rule(1_000_000_000, Currency.USD, Frequency.WEEKLY)
        assertEquals(result(4_333_333_333_333, 0, 1, 0), of(listOf(max), rates))
        assertEquals(result(13_000_000_000_000, 0, 3, 0), of(List(3) { max }, rates))
    }

    // 7
    @Test
    fun `stablecoins follow usd unless set`() {
        val rules = listOf(rule(1000, Currency.USD), rule(2000, Currency.USDT), rule(3000, Currency.USDC))
        assertEquals(result(42800, 0, 3, 0), of(rules, RateTable(usd = 7_100_000, usdt = 7_200_000)))
        assertEquals(result(42300, 0, 3, 0), of(rules, RateTable(usd = 7_100_000, usdc = 7_000_000)))
    }

    // 8
    @Test
    fun `rules without a rate are excluded but still active`() {
        val rules = listOf(
            rule(300000),
            rule(1000, Currency.USD),
            rule(100, Currency.USDT),
            rule(500, Currency.USDC),
        )
        assertEquals(result(300700, 2, 4, 0), of(rules, RateTable(usd = null, usdt = 7_000_000)))
    }

    // 9
    @Test
    fun `an occurrence under one cent is excluded`() {
        val rates = RateTable(usd = 1000)
        val tiny = rule(499, Currency.USD, Frequency.WEEKLY)
        assertEquals(result(0, 10, 10, 0), of(List(10) { tiny }, rates))
        assertEquals(result(2, 0, 1, 0), of(listOf(rule(500, Currency.USD, Frequency.WEEKLY)), rates))
    }

    // 10
    @Test
    fun `a share under one cent a month is still counted`() {
        assertEquals(result(0, 0, 1, 0), of(listOf(rule(1, frequency = Frequency.YEARLY))))
    }

    // 11
    @Test
    fun `income rules count nowhere`() {
        val income = listOf(
            rule(500000, type = EntryType.INCOME),
            rule(1000, Currency.USD, type = EntryType.INCOME),
            rule(100, type = EntryType.INCOME, paused = true),
        )
        assertEquals(result(0, 0, 0, 0), of(income))
        assertEquals(result(300000, 0, 1, 0), of(income + rule(300000)))
    }

    // 12
    @Test
    fun `paused rules only raise the paused count`() {
        val rules = listOf(
            rule(9999, paused = true),
            rule(1000, Currency.USD, paused = true),
            rule(100),
        )
        assertEquals(result(100, 0, 1, 2), of(rules))
    }

    // 13
    @Test
    fun `rules with no next date are in no count`() {
        fun dead(cents: Long, currency: Currency, paused: Boolean = false) =
            rule(cents, currency, Frequency.YEARLY, start = "2200-01-01", handled = "2200-01-01", paused = paused)
        val rules = listOf(dead(5000, Currency.CNY), dead(1000, Currency.USD), rule(100))
        assertEquals(result(100, 0, 1, 0), of(rules))
        assertEquals(result(100, 0, 1, 1), of(rules + dead(5000, Currency.CNY, paused = true)))
    }

    // 14
    @Test
    fun `overdue future and just handled rules are all active`() {
        assertEquals(result(100000, 0, 1, 0), of(listOf(rule(100000, start = "2026-01-15"))))
        assertEquals(result(100000, 0, 1, 0), of(listOf(rule(100000, start = "2027-03-01"))))
        assertEquals(result(100000, 0, 1, 0), of(listOf(rule(100000, start = "2026-12-15", handled = "2026-12-15"))))
        assertEquals(result(0, 1, 1, 0), of(listOf(rule(1000, Currency.USD, start = "2026-10-15"))))
    }

    // ---- 属性测试 ----

    private val cents: Arb<Long> = Arb.choice(Arb.long(1L..20L), Arb.long(1L..1_000_000_000L))

    private val dayFrom = LocalDate.of(2000, 1, 1).toEpochDay()

    private val rules: Arb<FixedExpenseRule> = arbitrary {
        val start = LocalDate.ofEpochDay(Arb.long(dayFrom..LocalDate.of(2100, 12, 31).toEpochDay()).bind())
        val handled = Arb.long(dayFrom..today.toEpochDay()).orNull(0.3).bind()?.let(LocalDate::ofEpochDay)
        FixedExpenseRule(
            Arb.enum<EntryType>().bind(),
            Arb.enum<Currency>().bind(),
            cents.bind(),
            RecurrenceState(Arb.enum<Frequency>().bind(), start, handled, handled, Arb.boolean().bind()),
        )
    }

    private val ruleLists: Arb<List<FixedExpenseRule>> = Arb.list(rules, 0..30)

    private val rate: Arb<Long?> = Arb.choice(Arb.long(1L..1000L), Arb.long(1L..1_000_000_000L)).orNull(0.25)

    private val rateTables: Arb<RateTable> = arbitrary { RateTable(rate.bind(), rate.bind(), rate.bind()) }

    /** 对照实现：用 BigDecimal 全部加完再舍入一次。 */
    private fun oracle(list: List<FixedExpenseRule>, rates: RateTable): MonthlyFixedExpense {
        val expenses = list.filter { it.type == EntryType.EXPENSE }
        val active = expenses.filter { !it.state.paused }
        var sum = BigDecimal.ZERO
        var excluded = 0
        for (r in active) {
            val micros = when (r.currency) {
                Currency.CNY -> 1_000_000L
                Currency.USD -> rates.usd
                Currency.USDT -> rates.usdt ?: rates.usd
                Currency.USDC -> rates.usdc ?: rates.usd
            }
            val one = micros?.let { BigDecimal(r.originalCents).multiply(BigDecimal(it)) }
            if (one == null || one < BigDecimal(500_000)) {
                excluded++
                continue
            }
            val factor = when (r.state.frequency) {
                Frequency.WEEKLY -> 52L
                Frequency.MONTHLY -> 12L
                Frequency.YEARLY -> 1L
            }
            sum = sum.add(one.multiply(BigDecimal(factor)))
        }
        val total = sum.divide(BigDecimal(12_000_000), 0, RoundingMode.HALF_UP).longValueExact()
        return MonthlyFixedExpense(total, excluded, active.size, expenses.size - active.size)
    }

    // 15
    @Test
    fun `equals the exact oracle`(): Unit = runBlocking {
        checkAll(500, ruleLists, rateTables) { list, rates ->
            assertEquals(oracle(list, rates), of(list, rates))
        }
    }

    // 16
    @Test
    fun `rule order does not matter`(): Unit = runBlocking {
        checkAll(500, ruleLists, rateTables, Arb.int()) { list, rates, seed ->
            assertEquals(of(list, rates), of(list.shuffled(Random(seed)), rates))
        }
    }

    // 17
    @Test
    fun `splitting the rules keeps counts and total within one cent`(): Unit = runBlocking {
        checkAll(500, ruleLists, ruleLists, rateTables) { a, b, rates ->
            val both = of(a + b, rates)
            val first = of(a, rates)
            val second = of(b, rates)
            assertEquals(first.excludedCount + second.excludedCount, both.excludedCount)
            assertEquals(first.activeCount + second.activeCount, both.activeCount)
            assertEquals(first.pausedCount + second.pausedCount, both.pausedCount)
            val gap = both.totalCnyCents - first.totalCnyCents - second.totalCnyCents
            assertTrue("gap=$gap", gap in -1L..1L)
        }
    }

    // 18
    @Test
    fun `income changes nothing and paused changes only the paused count`(): Unit = runBlocking {
        checkAll(500, ruleLists, Arb.list(rules, 1..5), rateTables) { list, extra, rates ->
            val base = of(list, rates)
            val income = extra.map { it.copy(type = EntryType.INCOME) }
            assertEquals(base, of(list + income, rates))
            val paused = extra.map { it.copy(type = EntryType.EXPENSE, state = it.state.copy(paused = true)) }
            assertEquals(base.copy(pausedCount = base.pausedCount + extra.size), of(list + paused, rates))
        }
    }

    // 19
    @Test
    fun `equivalent frequencies give the same result`(): Unit = runBlocking {
        val usable = Arb.long(500_000L..1_000_000_000L)
        checkAll(500, Arb.long(1L..19_230_769L), Arb.enum<Currency>(), usable, usable.orNull(0.3), usable.orNull(0.3)) { c, currency, usd, usdt, usdc ->
            val rates = RateTable(usd, usdt, usdc)
            assertEquals(
                of(listOf(rule(c, currency, Frequency.WEEKLY)), rates),
                of(listOf(rule(52 * c, currency, Frequency.YEARLY)), rates),
            )
            assertEquals(
                of(listOf(rule(c, currency, Frequency.MONTHLY)), rates),
                of(listOf(rule(12 * c, currency, Frequency.YEARLY)), rates),
            )
        }
    }

    // 20
    @Test
    fun `raising a rate never lowers the total and removing one never raises it`(): Unit = runBlocking {
        val up = Arb.long(0L..1_000_000_000L)
        checkAll(500, ruleLists, rateTables, up, up, up) { list, rates, a, b, c ->
            fun raise(value: Long?, by: Long) = value?.let { minOf(it + by, 1_000_000_000L) }
            val base = of(list, rates)

            val higher = of(list, RateTable(raise(rates.usd, a), raise(rates.usdt, b), raise(rates.usdc, c)))
            assertTrue("$base -> $higher", higher.totalCnyCents >= base.totalCnyCents)
            assertTrue("$base -> $higher", higher.excludedCount <= base.excludedCount)
            assertEquals(base.activeCount, higher.activeCount)
            assertEquals(base.pausedCount, higher.pausedCount)

            // 撤掉汇率指撤掉后那个币种没汇率可用：撤美元汇率；美元本来就没设时撤单独设的 USDT、USDC。
            // （美元还在时撤掉单独汇率是改为跟随美元，可能变高，不算撤掉。）
            val removed = if (rates.usd != null) {
                listOf(rates.copy(usd = null))
            } else {
                listOf(rates.copy(usdt = null), rates.copy(usdc = null))
            }
            for (fewer in removed) {
                val lower = of(list, fewer)
                assertTrue("$base -> $lower", lower.totalCnyCents <= base.totalCnyCents)
                assertTrue("$base -> $lower", lower.excludedCount >= base.excludedCount)
            }
        }
    }
}
