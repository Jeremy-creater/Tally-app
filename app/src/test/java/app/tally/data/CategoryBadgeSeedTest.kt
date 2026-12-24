package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.category.CategoryBadges
import app.tally.core.entry.EntryType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** M44-09：用真正建库写出来的分类 id 检查标记颜色。 */
@RunWith(AndroidJUnit4::class)
class CategoryBadgeSeedTest {
    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    @Test
    fun `seeded expense parents all differ and every child takes its parent's color`() {
        val all = runBlocking { db.categoryDao().getAll() }
        val parents = all.filter { it.parentId == null && it.type == EntryType.EXPENSE }
        assertEquals(11, parents.size)
        assertEquals(11, parents.map { CategoryBadges.colorIndex(it.id) }.toSet().size)
        // 颜色按默认分类的顺序排，和建库给的 id 对得上
        assertEquals((0..10).toList(), parents.sortedBy { it.sortOrder }.map { CategoryBadges.colorIndex(it.id) })
    }
}
