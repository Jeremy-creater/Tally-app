package app.tally.core.category

import app.tally.core.category.DefaultNodes.named
import app.tally.core.entry.EntryType
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** M44-07/10：标记的颜色只看它的一级分类（图标见 [CategoryIconsTest]）。 */
class CategoryBadgesTest {
    private val nodes = DefaultNodes.build()

    private fun color(c: CategoryNode) = CategoryBadges.colorIndex(c.parentId ?: c.id)

    // M44-07
    @Test
    fun `a subcategory uses its parent's color`() {
        assertEquals(color(nodes.named("餐饮")), color(nodes.named("三餐")))
    }

    @Test
    fun `the eleven default expense parents get eleven different colors`() {
        val parents = nodes.filter { it.parentId == null && it.type == EntryType.EXPENSE }
        assertEquals(11, parents.size)
        assertEquals(11, parents.map { CategoryBadges.colorIndex(it.id) }.toSet().size)
    }

    // M44-10
    @Test
    fun `color survives rename, reorder, hide and new categories, and is always in the palette`(): Unit = runBlocking {
        checkAll(
            Arb.list(Arb.long(1L..100_000L), 1..30),
            Arb.string(0..6),
            Arb.int(0..50),
        ) { ids, name, order ->
            val custom = ids.distinct().map { CategoryNode(it + 1000, null, EntryType.EXPENSE, "自定义$it", 0) }
            val all = nodes + custom
            val before = all.associate { it.id to color(it) }
            val changed = all.shuffled(java.util.Random(order.toLong()))
                .map { it.copy(name = name + it.id, sortOrder = order, hidden = order % 2 == 0) } +
                CategoryNode(900_000, null, EntryType.EXPENSE, "新", order)
            for (c in changed) {
                val index = color(c)
                assertTrue("color $index out of range", index in 0 until CategoryBadges.COLOR_COUNT)
                before[c.id]?.let { assertEquals(it, index) }
                c.parentId?.let { assertEquals(CategoryBadges.colorIndex(it), index) }
            }
        }
    }

    @Test
    fun `negative and huge ids still land in the palette`(): Unit = runBlocking {
        checkAll(Arb.long()) { id -> assertTrue(CategoryBadges.colorIndex(id) in 0 until CategoryBadges.COLOR_COUNT) }
    }

    @Test
    fun `custom parents do not all share one color`() {
        assertTrue((100L..121L).map { CategoryBadges.colorIndex(it) }.toSet().size > 5)
    }
}
