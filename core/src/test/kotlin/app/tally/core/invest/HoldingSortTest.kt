package app.tally.core.invest

import app.tally.core.invest.HoldingSortKey.COST_PRICE
import app.tally.core.invest.HoldingSortKey.MARKET_VALUE
import app.tally.core.invest.HoldingSortKey.QUANTITY
import app.tally.core.invest.HoldingSortKey.RETURN_RATE
import app.tally.core.invest.SortDirection.ASC
import app.tally.core.invest.SortDirection.DESC
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.element
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** PRD F15-4：持仓表头排序。全是假数据。 */
class HoldingSortTest {
    /** id 就是录入顺序；null 表示没有价格算不出来。 */
    private data class H(val id: Int, val mv: Long?, val bp: Long?, val qty: Long, val cost: Long?)

    private fun value(h: H, key: HoldingSortKey): Long? = when (key) {
        MARKET_VALUE -> h.mv
        RETURN_RATE -> h.bp
        QUANTITY -> h.qty
        COST_PRICE -> h.cost
    }

    private fun sort(items: List<H>, state: HoldingSortState?) = HoldingSort.sort(items, state, ::value).map { it.id }

    private val a = H(1, 4_000, 800, 2_000, 1_980_000)
    private val b = H(2, 63_000, 267, 20_200, 3_074_000)
    private val c = H(3, 20_000, -460, 5_000, 3_986_000)
    private val d = H(4, 10_000, -1_496, 6_400, 1_905_000)
    private val none = H(5, null, null, 10_000, 912_000)
    private val all = listOf(a, b, c, d, none)

    // ---------- 点表头：降序 -> 升序 -> 回到录入顺序 ----------

    @Test
    fun `first tap sorts descending, second ascending, third clears`() {
        val s1 = HoldingSort.next(null, MARKET_VALUE)
        assertEquals(HoldingSortState(MARKET_VALUE, DESC), s1)
        val s2 = HoldingSort.next(s1, MARKET_VALUE)
        assertEquals(HoldingSortState(MARKET_VALUE, ASC), s2)
        assertNull(HoldingSort.next(s2, MARKET_VALUE))
    }

    @Test
    fun `tapping another column starts that column at descending`() {
        assertEquals(HoldingSortState(QUANTITY, DESC), HoldingSort.next(HoldingSortState(MARKET_VALUE, ASC), QUANTITY))
        assertEquals(HoldingSortState(RETURN_RATE, DESC), HoldingSort.next(HoldingSortState(COST_PRICE, DESC), RETURN_RATE))
    }

    // ---------- 四个键、两个方向 ----------

    @Test
    fun `market value key`() {
        assertEquals(listOf(2, 3, 4, 1, 5), sort(all, HoldingSortState(MARKET_VALUE, DESC)))
        assertEquals(listOf(1, 4, 3, 2, 5), sort(all, HoldingSortState(MARKET_VALUE, ASC)))
    }

    @Test
    fun `return rate key`() {
        assertEquals(listOf(1, 2, 3, 4, 5), sort(all, HoldingSortState(RETURN_RATE, DESC)))
        assertEquals(listOf(4, 3, 2, 1, 5), sort(all, HoldingSortState(RETURN_RATE, ASC)))
    }

    @Test
    fun `quantity key`() {
        assertEquals(listOf(2, 5, 4, 3, 1), sort(all, HoldingSortState(QUANTITY, DESC)))
        assertEquals(listOf(1, 3, 4, 5, 2), sort(all, HoldingSortState(QUANTITY, ASC)))
    }

    @Test
    fun `cost price key`() {
        assertEquals(listOf(3, 2, 1, 4, 5), sort(all, HoldingSortState(COST_PRICE, DESC)))
        assertEquals(listOf(5, 4, 1, 2, 3), sort(all, HoldingSortState(COST_PRICE, ASC)))
    }

    @Test
    fun `no state keeps the entry order`() {
        assertEquals(listOf(5, 3, 1, 2, 4), sort(listOf(none, c, a, b, d), null))
    }

    // ---------- 没有价格的永远在最后；并列保持录入顺序 ----------

    @Test
    fun `unknown key sorts last in both directions, even when it is the first entered`() {
        val items = listOf(none, a, b)
        assertEquals(listOf(2, 1, 5), sort(items, HoldingSortState(MARKET_VALUE, DESC)))
        assertEquals(listOf(1, 2, 5), sort(items, HoldingSortState(MARKET_VALUE, ASC)))
        assertEquals(listOf(1, 2, 5), sort(items, HoldingSortState(RETURN_RATE, DESC)))
        assertEquals(listOf(2, 1, 5), sort(items, HoldingSortState(RETURN_RATE, ASC)))
    }

    @Test
    fun `several unknown keys keep their entry order at the end`() {
        val n1 = H(10, null, null, 1, 1)
        val n2 = H(11, null, null, 2, 2)
        assertEquals(listOf(1, 10, 11), sort(listOf(n1, a, n2), HoldingSortState(MARKET_VALUE, DESC)))
        assertEquals(listOf(1, 10, 11), sort(listOf(n1, a, n2), HoldingSortState(MARKET_VALUE, ASC)))
    }

    @Test
    fun `ties keep entry order in both directions`() {
        val t1 = H(1, 100, 5, 10, 7)
        val t2 = H(2, 100, 5, 10, 7)
        val t3 = H(3, 100, 5, 10, 7)
        for (key in HoldingSortKey.entries) for (dir in SortDirection.entries) {
            assertEquals("$key $dir", listOf(1, 2, 3), sort(listOf(t1, t2, t3), HoldingSortState(key, dir)))
        }
    }

    @Test
    fun `empty list stays empty`() {
        for (key in HoldingSortKey.entries) for (dir in SortDirection.entries) {
            assertEquals(emptyList<Int>(), sort(emptyList(), HoldingSortState(key, dir)))
        }
    }

    // ---------- 性质 ----------

    private val holdingArb = Arb.list(
        Arb.long(-1_000L..1_000L).orNull(0.2),
        0..12,
    )

    @Test
    fun `property - result is a permutation, known keys are ordered, unknown keys are last`() {
        runBlocking {
            checkAll(holdingArb, Arb.element(HoldingSortKey.entries), Arb.element(SortDirection.entries)) { keys, key, dir ->
                val items = keys.mapIndexed { i, v -> H(i, v, v, v ?: 0, v) }
                val result = HoldingSort.sort(items, HoldingSortState(key, dir), ::value)
                assertEquals(items.map { it.id }.sorted(), result.map { it.id }.sorted())
                val vals = result.map { value(it, key) }
                val known = vals.filterNotNull()
                assertEquals("unknown last", true, vals.takeLast(vals.size - known.size).all { it == null })
                assertEquals(known, vals.take(known.size))
                assertEquals(if (dir == DESC) known.sortedDescending() else known.sorted(), known)
                // 稳定：键相同的保持录入顺序
                result.zipWithNext().filter { value(it.first, key) == value(it.second, key) }.forEach { (x, y) ->
                    assertEquals(true, x.id < y.id)
                }
            }
        }
    }

    @Test
    fun `property - tapping a column three times returns to the start`() {
        runBlocking {
            checkAll(Arb.element(HoldingSortKey.entries)) { key ->
                var s: HoldingSortState? = null
                repeat(3) { s = HoldingSort.next(s, key) }
                assertNull(s)
            }
        }
    }
}
