package app.tally.core.stats

import app.tally.core.entry.EntryType
import app.tally.core.stats.ReportFixtures.TYPES
import app.tally.core.stats.ReportFixtures.entry
import app.tally.core.stats.ReportFixtures.month
import app.tally.core.stats.ReportFixtures.report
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

class ReportSharesTest {
    private val dec = month(2026, 12)

    private data class Row(val name: String, val cents: Long, val count: Int, val percent: Int)

    private fun ReportShare.row() = Row(share.name, share.cents, count, percent)

    // R5-45
    @Test
    fun `December expense shares with counts and whole percents`() {
        val r = report(FDec.entries, dec)
        assertEquals(
            listOf(Row("居住", 500000, 1, 97), Row("餐饮", 7499, 3, 1), Row("娱乐", 4000, 1, 1), Row("交通", 2550, 1, 1)),
            r.shares.map { it.parent.row() },
        )
        val food = r.shares.firstOrNull { it.parent.share.name == "餐饮" }?.children.orEmpty()
        assertEquals(listOf(Row("三餐", 3000, 1, 40), Row("未细分", 2500, 1, 33), Row("买菜做饭", 1999, 1, 27)), food.map { it.row() })
        assertEquals(listOf(false, true, false), food.map { it.share.unsplit })
    }

    // R5-46
    @Test
    fun `income shares`() {
        val r = report(FDec.entries, dec, type = EntryType.INCOME)
        assertEquals(listOf("工资" to 98, "副业" to 2), r.shares.map { it.parent.share.name to it.parent.percent })
        assertEquals(listOf(listOf("未细分"), listOf("未细分")), r.shares.map { p -> p.children.map { it.share.name } })
    }

    // R5-47
    @Test
    fun `tiny shares read less than one percent`() {
        fun texts(vararg amounts: Long): List<String> {
            val cats = listOf("三餐", "房贷", "打车")
            val e = amounts.mapIndexed { i, c -> entry(i + 1L, c, "2026-12-02", cats[i]) }
            return report(e, dec).shares.map { it.parent.percentText }
        }
        assertEquals(listOf("100%", "<1%"), texts(99999, 1))
        assertEquals(listOf("100%", "<1%"), texts(995, 5))
        assertEquals(listOf("99%", "1%"), texts(994, 6))
        assertEquals(listOf("34%", "33%", "33%"), texts(5, 5, 5))
    }

    // R5-48
    @Test
    fun `whole percents follow the largest remainder`(): Unit = runBlocking {
        checkAll(500, Arb.list(Arb.long(1L..1_000_000_000L), 1..30)) { a ->
            val p = BasisPoints.split(a, 100)
            val t = a.sum()
            assertEquals(a.size, p.size)
            assertEquals(100, p.sum())
            val up = a.indices.map { i ->
                val floor = (a[i] * 100 / t).toInt()
                assertTrue(p[i] == floor || p[i] == floor + 1)
                p[i] == floor + 1
            }
            for (i in a.indices) {
                for (j in a.indices) {
                    if (up[i] && !up[j]) assertTrue(a[i] * 100 % t >= a[j] * 100 % t)
                }
                assertEquals(p[i] == 0, PercentText.ofWhole(p[i], a[i]) == "<1%")
            }
        }
        assertEquals("0%", PercentText.ofWhole(0, 0))
    }

    // R5-49
    @Test
    fun `ranking by amount then newer then larger id, top ten is a prefix`() {
        val e = listOf(
            entry(1, 100, "2026-12-01"),
            entry(2, 900, "2026-12-02"),
            entry(3, 900, "2026-12-03"),
            entry(5, 500, "2026-12-04"),
            entry(4, 500, "2026-12-04"),
            entry(6, 50, "2026-12-30"),
        ) + (7L..12L).map { entry(it, 10 * it, "2026-12-05") }
        val r = report(e, dec)
        assertEquals(listOf(3L, 2L, 5L, 4L, 12L, 11L, 10L, 1L, 9L, 8L, 7L, 6L), r.ranked.map { it.id })
        assertEquals(r.ranked.take(10), r.top)
        assertEquals(10, r.top.size)
        assertEquals(9, report(e.take(9), dec).top.size)
        assertTrue(report(e, dec).ranked.any { it.id == 6L })
    }

    private val trees = Arb.list(Arb.bind(Arb.int(0..3), Arb.int(0..5)) { kids, order -> kids to order }, 1..6).map { spec ->
        var next = 1L
        spec.flatMapIndexed { i, (kids, order) ->
            val pid = next++
            listOf(StatCategory(pid, null, "P$i", order)) + (0 until kids).map { k -> StatCategory(next++, pid, "C$i.$k", k % 2) }
        }
    }

    private val treeAndEntries = trees.flatMap { cats ->
        Gen.entries(cats.map { it.id }, times = FDec.at(2025, 1, 1, 0, 0) until FDec.at(2028, 1, 1, 0, 0), size = 0..150)
            .map { cats to it }
    }

    // R5-50, R5-52
    @Test
    fun `ranking is the sorted period list and drill-down lists partition it`(): Unit = runBlocking {
        checkAll(300, treeAndEntries, ReportFixtures.periods, TYPES) { (cats, entries), p, type ->
            val r = report(entries, p, type = type, categories = cats)
            val mine = ReportFixtures.within(entries, p.start, p.endInclusive, type, FDec.SHANGHAI)
            val sorted = mine.sortedWith(
                compareByDescending<StatEntry> { it.cnyCents }.thenByDescending { it.occurredAt }.thenByDescending { it.id },
            )
            assertEquals(sorted, r.ranked)
            assertEquals(sorted.take(10), r.top)
            assertEquals(sorted, DrillDown.All.select(r.ranked, cats))

            val amounts = r.shares.map { it.parent.share.cents }
            assertEquals(amounts.sortedDescending(), amounts)
            if (r.shares.isNotEmpty()) assertEquals(100, r.shares.sumOf { it.parent.percent })

            val fromParents = mutableListOf<StatEntry>()
            for (s in r.shares) {
                val parentList = DrillDown.Parent(s.parent.share.categoryId).select(r.ranked, cats)
                fromParents += parentList
                assertEquals(s.parent.count, parentList.size)
                assertEquals(s.parent.share.cents, parentList.sumOf { it.cnyCents })
                assertEquals(s.parent.share.cents, s.children.sumOf { it.share.cents })
                assertEquals(s.parent.count, s.children.sumOf { it.count })
                assertEquals(100, s.children.sumOf { it.percent })
                val fromChildren = mutableListOf<StatEntry>()
                for (c in s.children) {
                    val list = DrillDown.Direct(c.share.categoryId).select(r.ranked, cats)
                    fromChildren += list
                    assertEquals(c.count, list.size)
                    assertEquals(c.share.cents, list.sumOf { it.cnyCents })
                }
                assertEquals(parentList.map { it.id }.sorted(), fromChildren.map { it.id }.sorted())
            }
            assertEquals(mine.map { it.id }.sorted(), fromParents.map { it.id }.sorted())
        }
    }

    // R5-51
    @Test
    fun `December drill-down lists`() {
        val ranked = report(FDec.entries, dec).ranked
        fun ids(d: DrillDown) = d.select(ranked, FDec.categories).map { it.id }
        assertEquals(listOf(1L), ids(DrillDown.Direct(FDec.id("三餐"))))
        assertEquals(listOf(2L), ids(DrillDown.Direct(FDec.id("餐饮"))))
        assertEquals(listOf(1L, 2L, 5L), ids(DrillDown.Parent(FDec.id("餐饮"))))
        assertEquals(listOf(4L, 10L, 1L, 3L, 2L, 5L), ids(DrillDown.All))
    }
}
