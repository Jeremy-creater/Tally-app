package app.tally.core.budget

import app.tally.core.category.CategoryNode
import app.tally.core.entry.EntryType
import app.tally.core.money.AmountError
import app.tally.core.money.AmountParser
import app.tally.core.stats.FDec
import app.tally.core.stats.Gen
import app.tally.core.stats.StatEntry
import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.time.YearMonth

class BudgetStatusTest {
    private val cap = AmountParser.MAX_CENTS
    private val food = FDec.id("餐饮")
    private val study = FDec.id("学习")

    private fun overview(
        total: Long? = 500_000,
        categories: Map<Long, Long> = mapOf(food to 10_000L),
        month: YearMonth = FDec.DEC,
        current: YearMonth = month,
        zone: java.time.ZoneId = FDec.SHANGHAI,
        entries: List<StatEntry> = FDec.entries,
    ) = BudgetOverview.of(entries, FDec.categories, total, categories, month, current, zone)

    // M25-01
    @Test
    fun `state and percent at the boundaries`() {
        val table = listOf(
            Triple(10_000L, 0L, BudgetState.Normal to 0L),
            Triple(10_000L, 7_999L, BudgetState.Normal to 79L),
            Triple(10_000L, 8_000L, BudgetState.Warn to 80L),
            Triple(10_000L, 10_000L, BudgetState.Warn to 100L),
            Triple(10_000L, 10_001L, BudgetState.Over to 100L),
            Triple(1L, 1L, BudgetState.Warn to 100L),
            Triple(1L, 2L, BudgetState.Over to 200L),
            Triple(7L, 5L, BudgetState.Normal to 71L),
            Triple(7L, 6L, BudgetState.Warn to 85L),
            Triple(12_501L, 10_000L, BudgetState.Normal to 79L),
            Triple(12_501L, 10_001L, BudgetState.Warn to 80L),
        )
        for ((budget, used, expected) in table) {
            val s = BudgetStatus(budget, used)
            assertEquals("budget=$budget used=$used", expected, s.state to s.percent)
        }
    }

    // M25-02
    @Test
    fun `the law holds and adding an expense never lowers the state`(): Unit = runBlocking {
        checkAll(Arb.long(1L..cap), Arb.long(0L..10_000_000_000_000L), Arb.long(1L..cap)) { budget, used, add ->
            for (u in listOf(used, used % (2 * budget + 1))) {
                val s = BudgetStatus(budget, u)
                val big = BigInteger.valueOf(u) * BigInteger.valueOf(100)
                val expected = when {
                    u > budget -> BudgetState.Over
                    big >= BigInteger.valueOf(budget) * BigInteger.valueOf(80) -> BudgetState.Warn
                    else -> BudgetState.Normal
                }
                assertEquals(expected, s.state)
                assertEquals((big / BigInteger.valueOf(budget)).toLong(), s.percent)
                assertTrue(BudgetStatus(budget, u + add).state >= s.state)
            }
        }
    }

    // M25-03
    @Test
    fun `December usage counts all expenses and each category with its children and unsplit`() {
        val o = overview(categories = mapOf(study to 100L, food to 10_000L))!!
        assertEquals(BudgetStatus(500_000, 514_049), o.total)
        // 按分类的显示顺序
        assertEquals(
            listOf(
                CategoryBudgetStatus(food, "餐饮", BudgetStatus(10_000, 7_499)),
                CategoryBudgetStatus(study, "学习", BudgetStatus(100, 0)),
            ),
            o.categories,
        )
        assertEquals(BudgetState.Normal, o.categories[1].status.state)
    }

    // M25-04
    @Test
    fun `month boundaries follow the zone and a new month starts fresh`() {
        assertEquals(514_049L, overview()!!.total!!.usedCents)
        assertEquals(511_826L, overview(zone = FDec.UTC)!!.total!!.usedCents)
        val january = overview(month = YearMonth.of(2027, 1))!!
        assertEquals(777L, january.total!!.usedCents)
        assertEquals(0L, january.categories.single().status.usedCents)
    }

    @Test
    fun `nothing is shown without budgets or outside the current month`() {
        assertNull(overview(total = null, categories = emptyMap()))
        assertNull(overview(month = YearMonth.of(2026, 11), current = FDec.DEC))
        assertNull(overview(month = YearMonth.of(2027, 1), current = FDec.DEC))
        val onlyCategory = overview(total = null)!!
        assertNull(onlyCategory.total)
        assertEquals(listOf(food), onlyCategory.categories.map { it.categoryId })
        assertEquals(emptyList<CategoryBudgetStatus>(), overview(categories = emptyMap())!!.categories)
    }

    // M25 law: adding one expense never lowers any used amount
    @Test
    fun `adding an expense never lowers used`(): Unit = runBlocking {
        val ids = FDec.categories.map { it.id }
        val budgets = ids.filter { id -> FDec.categories.single { it.id == id }.parentId == null }.associateWith { 10_000L }
        checkAll(50, Gen.entries(ids, size = 1..30)) { list ->
            val month = YearMonth.of(2026, 6)
            fun used(entries: List<StatEntry>) = overview(1, budgets, month, month, entries = entries)!!
                .let { o -> listOf(o.total!!.usedCents) + o.categories.map { it.status.usedCents } }
            val extra = list.first().copy(id = 1_000, type = EntryType.EXPENSE, occurredAt = FDec.at(2026, 6, 15, 12, 0))
            val before = used(list)
            val after = used(list + extra)
            assertTrue(before.zip(after).all { (b, a) -> a >= b })
            assertEquals(before[0] + extra.cnyCents, after[0])
        }
    }

    @Test
    fun `input text clears sets or is refused`() {
        assertEquals(BudgetInput.Clear, BudgetInput.parse(""))
        assertEquals(BudgetInput.Clear, BudgetInput.parse("   "))
        assertEquals(BudgetInput.Amount(1), BudgetInput.parse("0.01"))
        assertEquals(BudgetInput.Amount(500_000), BudgetInput.parse("5000"))
        assertEquals(BudgetInput.Amount(cap), BudgetInput.parse("10000000"))
        assertEquals(BudgetInput.Invalid(AmountError.NotPositive), BudgetInput.parse("0"))
        assertEquals(BudgetInput.Invalid(AmountError.OverCap), BudgetInput.parse("10000000.01"))
        assertEquals(BudgetInput.Invalid(AmountError.TooManyDecimals), BudgetInput.parse("1.234"))
        assertEquals(BudgetInput.Invalid(AmountError.NotANumber), BudgetInput.parse("abc"))
    }

    @Test
    fun `only amounts from one cent to the cap and only expense parents`() {
        assertEquals(listOf(false, true, true, false, false), listOf(0L, 1L, cap, cap + 1, -1L).map(BudgetRules::isValidAmount))
        fun node(parent: Long?, type: EntryType) = CategoryNode(5, parent, type, "x", 0)
        assertTrue(BudgetRules.canHaveBudget(node(null, EntryType.EXPENSE)))
        assertEquals(false, BudgetRules.canHaveBudget(node(1, EntryType.EXPENSE)))
        assertEquals(false, BudgetRules.canHaveBudget(node(null, EntryType.INCOME)))
    }

    @Test
    fun `the settings list is the visible expense parents plus hidden ones that have a budget`() {
        val all = listOf(
            CategoryNode(1, null, EntryType.EXPENSE, "乙", 1),
            CategoryNode(2, null, EntryType.EXPENSE, "甲", 0),
            CategoryNode(3, 2, EntryType.EXPENSE, "子", 0),
            CategoryNode(4, null, EntryType.INCOME, "收", 0),
            CategoryNode(5, null, EntryType.EXPENSE, "藏有预算", 2, hidden = true),
            CategoryNode(6, null, EntryType.EXPENSE, "藏无预算", 3, hidden = true),
        )
        assertEquals(listOf(2L, 1L, 5L), BudgetRules.editable(all, setOf(5L)).map { it.id })
    }
}
