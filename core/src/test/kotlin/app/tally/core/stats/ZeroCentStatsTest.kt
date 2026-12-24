package app.tally.core.stats

import app.tally.core.entry.EntryType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** FX-1：已经存下的 0 分记录不能让当月统计出错。 */
class ZeroCentStatsTest {
    private fun exp(id: Long, cat: String, cents: Long) =
        StatEntry(id, EntryType.EXPENSE, cents, FDec.id(cat), FDec.at(2026, 12, 5, 12, 0))

    private fun breakdown(vararg entries: StatEntry) =
        CategoryBreakdown.of(entries.toList(), FDec.categories, FDec.DEC, FDec.SHANGHAI)

    @Test
    fun `splitting a zero total gives zero shares without dividing by zero`() {
        val result = runCatching { listOf(BasisPoints.split(listOf(0L)), BasisPoints.split(listOf(0L, 0L))) }
        assertNull(result.exceptionOrNull())
        assertEquals(listOf(listOf(0), listOf(0, 0)), result.getOrNull())
    }

    @Test
    fun `a month holding only a zero-cent record has an empty breakdown`() {
        val result = runCatching { breakdown(exp(1, "三餐", 0)) }
        assertNull(result.exceptionOrNull())
        assertEquals(emptyList<ParentShare>(), result.getOrNull())
    }

    @Test
    fun `zero-cent categories are left out next to real spending`() {
        val result = runCatching { breakdown(exp(1, "三餐", 100), exp(2, "买菜做饭", 0), exp(3, "打车", 0)) }
        assertNull(result.exceptionOrNull())
        val rows = result.getOrThrow()
        assertEquals(listOf("餐饮" to 10000), rows.map { it.parent.name to it.parent.basisPoints })
        assertEquals(listOf("三餐" to 10000), rows.single().children.map { it.name to it.basisPoints })
    }
}
