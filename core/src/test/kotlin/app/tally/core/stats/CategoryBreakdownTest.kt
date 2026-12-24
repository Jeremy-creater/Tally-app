package app.tally.core.stats

import app.tally.core.entry.EntryType
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class CategoryBreakdownTest {
    private val dec = FDec.DEC
    private val sh = FDec.SHANGHAI

    private fun breakdown(entries: List<StatEntry>, cats: List<StatCategory> = FDec.categories) =
        CategoryBreakdown.of(entries, cats, dec, sh)

    private fun List<CategoryShare>.triples() = map { Triple(it.name, it.cents, it.basisPoints) }

    private fun exp(id: Long, cat: String, cents: Long) =
        StatEntry(id, EntryType.EXPENSE, cents, FDec.id(cat), FDec.at(2026, 12, 5, 12, 0))

    // W5-08
    @Test
    fun `December parents sorted by amount with largest-remainder basis points`() {
        val parents = breakdown(FDec.entries).map { it.parent }
        assertEquals(
            listOf(Triple("居住", 500000L, 9727), Triple("餐饮", 7499L, 146), Triple("娱乐", 4000L, 78), Triple("交通", 2550L, 49)),
            parents.triples(),
        )
        assertEquals(listOf(FDec.id("居住"), FDec.id("餐饮"), FDec.id("娱乐"), FDec.id("交通")), parents.map { it.categoryId })
        assertTrue(parents.none { it.unsplit })
    }

    // W5-09
    @Test
    fun `children include 未细分 for entries on the parent itself`() {
        val rows = breakdown(FDec.entries)
        fun kids(name: String) = rows.firstOrNull { it.parent.name == name }?.children.orEmpty()
        val food = kids("餐饮")
        assertEquals(
            listOf(Triple("三餐", 3000L, 4000), Triple("未细分", 2500L, 3334), Triple("买菜做饭", 1999L, 2666)),
            food.triples(),
        )
        assertEquals(listOf(false, true, false), food.map { it.unsplit })
        assertEquals(listOf(FDec.id("三餐"), FDec.id("餐饮"), FDec.id("买菜做饭")), food.map { it.categoryId })
        assertEquals(listOf(Triple("打车", 2550L, 10000)), kids("交通").triples())
        assertEquals(listOf(Triple("房贷", 500000L, 10000)), kids("居住").triples())
    }

    @Test
    fun `未细分 tied with a named child comes after it`() {
        val rows = breakdown(listOf(exp(1, "餐饮", 1000), exp(2, "零食水果", 1000)))
        assertEquals(
            listOf(Triple("零食水果", 1000L, 5000), Triple("未细分", 1000L, 5000)),
            rows.flatMap { it.children }.triples(),
        )
    }

    // W5-10
    @Test
    fun `ties go by sort order and an empty month is empty`() {
        assertEquals(
            listOf(Triple("购物", 100L, 5000), Triple("学习", 100L, 5000)),
            breakdown(listOf(exp(1, "学习", 100), exp(2, "购物", 100))).map { it.parent }.triples(),
        )
        assertEquals(
            listOf(Triple("餐饮", 1L, 3334), Triple("居住", 1L, 3333), Triple("交通", 1L, 3333)),
            breakdown(listOf(exp(1, "打车", 1), exp(2, "房贷", 1), exp(3, "三餐", 1))).map { it.parent }.triples(),
        )
        assertEquals(emptyList<ParentShare>(), breakdown(emptyList()))
        assertEquals(emptyList<ParentShare>(), breakdown(listOf(FDec.E8, FDec.E6)))
    }

    // W5-11
    @Test
    fun `basis points sum to 10000, stay within one point and keep rank`(): Unit = runBlocking {
        checkAll(Arb.list(Arb.long(1L..1_000_000_000L), 1..30)) { a ->
            val bp = BasisPoints.split(a)
            val t = a.sum()
            assertEquals(a.size, bp.size)
            assertEquals(10000, bp.sum())
            for (i in a.indices) {
                assertTrue(bp[i] >= 0)
                assertTrue("bp=${bp[i]} a=${a[i]} t=$t", abs(bp[i] * t - 10000 * a[i]) < t)
                // Matrix wrote `a_i ≥ a_j ⇒ bp_i ≥ bp_j`; with equal amounts that forces equal bp, which contradicts
                // W5-10 (1/1/1 → 3334/3333/3333). Rank is kept for strictly larger amounts; equal amounts differ by ≤ 1.
                for (j in a.indices) {
                    if (a[i] > a[j]) assertTrue("rank", bp[i] >= bp[j])
                    if (a[i] == a[j]) assertTrue("tie", abs(bp[i] - bp[j]) <= 1)
                }
            }
        }
    }

    /** 随机分类树：1..6 个一级分类，每个 0..3 个二级，显示顺序随机（可重复）。 */
    private val trees = Arb.list(Arb.bind(Arb.int(0..3), Arb.int(0..5)) { kids, order -> kids to order }, 1..6).map { spec ->
        var next = 1L
        spec.flatMapIndexed { i, (kids, order) ->
            val pid = next++
            listOf(StatCategory(pid, null, "P$i", order)) + (0 until kids).map { k -> StatCategory(next++, pid, "C$i.$k", k % 2) }
        }
    }

    private val treeAndEntries = trees.flatMap { cats ->
        Gen.entries(cats.map { it.id }, times = FDec.at(2026, 11, 25, 0, 0) until FDec.at(2027, 1, 5, 0, 0), size = 0..60)
            .map { cats to it }
    }

    // W5-12
    @Test
    fun `parents add up to the month's expense and children add up to their parent`(): Unit = runBlocking {
        checkAll(treeAndEntries) { (cats, entries) ->
            val rows = breakdown(entries, cats)
            assertEquals(MonthlySummary.of(entries, dec, sh).expenseCents, rows.sumOf { it.parent.cents })
            if (rows.isNotEmpty()) assertEquals(10000, rows.sumOf { it.parent.basisPoints })
            for (r in rows) {
                assertTrue(r.parent.cents > 0)
                assertEquals(r.parent.cents, r.children.sumOf { it.cents })
                assertEquals(10000, r.children.sumOf { it.basisPoints })
                assertTrue(r.children.all { it.cents > 0 })
            }
            val amounts = rows.map { it.parent.cents }
            assertEquals(amounts.sortedDescending(), amounts)
        }
    }

    // W5-13
    @Test
    fun `breakdown and daily groups do not depend on input order`(): Unit = runBlocking {
        checkAll(treeAndEntries, Arb.long()) { (cats, entries), seed ->
            val shuffled = entries.shuffled(Random(seed))
            assertEquals(breakdown(entries, cats), breakdown(shuffled, cats))
            assertEquals(DailyGroups.of(entries, dec, sh), DailyGroups.of(shuffled, dec, sh))
        }
    }
}
