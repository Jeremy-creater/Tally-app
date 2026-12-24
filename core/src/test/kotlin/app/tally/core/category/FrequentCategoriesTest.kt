package app.tally.core.category

import app.tally.core.entry.EntryType
import app.tally.core.stats.StatEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * FX-5：首页常用分类 = 近 90 天支出记录按一级分类计次，次数多的在前，同次按排序号；
 * 不足用默认顺序补到 6 个；不含隐藏。
 */
class FrequentCategoriesTest {
    private val day = 86_400_000L
    private val now = 1_000 * day

    private fun parent(id: Long, order: Int, hidden: Boolean = false, type: EntryType = EntryType.EXPENSE) =
        CategoryNode(id, null, type, "P$id", order, hidden)

    private fun child(id: Long, parentId: Long, hidden: Boolean = false) =
        CategoryNode(id, parentId, EntryType.EXPENSE, "C$id", 0, hidden)

    /** 八个一级支出分类，id 1..8 按顺序排；101 是 7 号的二级；50 是收入分类。 */
    private val categories = (1L..8L).map { parent(it, it.toInt() - 1) } +
        child(101, 7) + parent(50, 0, type = EntryType.INCOME)

    private var nextId = 0L

    private fun spend(categoryId: Long, at: Long = now - day, type: EntryType = EntryType.EXPENSE) =
        StatEntry(++nextId, type, 100, categoryId, at)

    private fun ids(entries: List<StatEntry>, nodes: List<CategoryNode> = categories) =
        FrequentCategories.of(entries, nodes, now).map { it.id }

    @Test
    fun `without records the first six parents in their order are shown`() {
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), ids(emptyList()))
    }

    @Test
    fun `more used comes first ties follow sort order and the rest fill up in order`() {
        val entries = listOf(spend(8), spend(8), spend(8), spend(6), spend(4))
        assertEquals(listOf(8L, 4L, 6L, 1L, 2L, 3L), ids(entries))
    }

    @Test
    fun `ties follow sort order not id`() {
        val nodes = listOf(parent(1, 5), parent(2, 1), parent(3, 0))
        assertEquals(listOf(3L, 2L, 1L), ids(listOf(spend(1), spend(2), spend(3)), nodes))
    }

    @Test
    fun `a record on a child counts for its parent`() {
        val entries = listOf(spend(101), spend(7), spend(8))
        assertEquals(listOf(7L, 8L), ids(entries).take(2))
    }

    @Test
    fun `income records and income categories are ignored`() {
        val entries = listOf(spend(50, type = EntryType.INCOME), spend(8, type = EntryType.INCOME))
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), ids(entries))
    }

    @Test
    fun `exactly 90 days old counts and one millisecond older or in the future does not`() {
        assertEquals(8L, ids(listOf(spend(8, at = now - 90 * day))).first())
        assertEquals(8L, ids(listOf(spend(8, at = now))).first())
        assertEquals(1L, ids(listOf(spend(8, at = now - 90 * day - 1))).first())
        assertEquals(1L, ids(listOf(spend(8, at = now + 1))).first())
    }

    @Test
    fun `hidden parents are left out even when used most`() {
        val nodes = categories.map { if (it.id == 8L || it.id == 1L) it.copy(hidden = true) else it }
        assertEquals(listOf(2L, 3L, 4L, 5L, 6L, 7L), ids(listOf(spend(8), spend(8)), nodes))
    }

    @Test
    fun `fewer than six visible parents gives only those`() {
        assertEquals(listOf(2L, 1L), ids(listOf(spend(2)), listOf(parent(1, 0), parent(2, 1))))
    }

    /** 规律：任意账目下，结果是可见一级支出分类里不重复的 min(6, n) 个；没入选的不会比入选的更靠前；与输入顺序无关。 */
    @Test
    fun `result is always the top of the visible parents whatever the records`() {
        repeat(300) { seed ->
            val r = Random(seed)
            val nodes = (1L..r.nextLong(1, 12)).map { parent(it, r.nextInt(5), hidden = r.nextInt(4) == 0) }
            val entries = List(r.nextInt(30)) { spend(r.nextLong(1, nodes.size + 1L)) }
            val result = FrequentCategories.of(entries, nodes, now)
            val visible = nodes.filter { !it.hidden }
            val order = compareByDescending<CategoryNode> { n -> entries.count { it.categoryId == n.id } }
                .thenBy { it.sortOrder }.thenBy { it.id }
            assertEquals("seed=$seed", visible.sortedWith(order).take(6), result)
            assertEquals("seed=$seed", result, FrequentCategories.of(entries.shuffled(r), nodes.shuffled(r), now))
        }
    }
}
