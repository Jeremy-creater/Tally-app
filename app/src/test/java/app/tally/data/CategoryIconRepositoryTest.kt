package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.category.CategoryIcons
import app.tally.core.entry.EntryType
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/** 分类的图标只经 setIcon 改；新增、改名、隐藏、排序、清空都不动别人的图标（PRD F4-1）。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class CategoryIconRepositoryTest {
    private val db = inMemoryDb()
    private val repo = CategoryRepository(db)

    @After
    fun close() = db.close()

    private suspend fun icons(): Map<Long, String> = repo.all().associate { it.id to it.icon }

    private suspend fun icon(id: Long) = icons().getValue(id)

    private suspend fun id(name: String) = db.category(name).id

    private suspend fun add(parentId: Long?, name: String) = (repo.add(EntryType.EXPENSE, parentId, name) as CategoryResult.Ok).id

    // M2-18
    @Test
    fun `a new child copies its parent's current icon`(): Unit = runBlocking {
        repo.setIcon(id("餐饮"), "☕")
        assertEquals("☕", icon(id("餐饮")))
        assertEquals("☕", icon(add(id("餐饮"), "咖啡")))
    }

    // M2-19
    @Test
    fun `adding never looks the name up in the defaults`(): Unit = runBlocking {
        repo.delete(id("三餐"))
        assertEquals("🍜", icon(add(id("餐饮"), "三餐")))
        repo.delete(id("房贷"))
        assertEquals("🏷️", icon(add(null, "房贷")))
        assertEquals("🏷️", icon(add(id("房贷"), "车贷2")))
    }

    // M2-20
    @Test
    fun `rename, hide, move and wipe keep every icon`(): Unit = runBlocking {
        val meals = id("三餐")
        val food = id("餐饮")
        repo.setIcon(meals, "🚲")
        val before = icons()
        assertEquals("🚲", before.getValue(meals))
        assertEquals("🍜", before.getValue(food))

        repo.rename(meals, "房贷2")
        repo.setHidden(meals, true)
        repo.move(meals, 2)
        repo.rename(food, "吃喝")
        repo.move(food, 3)
        repo.setHidden(food, true)
        WipeRepository(db).clearEntries()

        assertEquals(before, icons())
    }

    // M2-21
    @Test
    fun `changing a parent's icon leaves its children and everyone else`(): Unit = runBlocking {
        val before = icons()
        val food = id("餐饮")
        repo.setIcon(food, "☕")
        assertEquals(before + (food to "☕"), icons())
    }

    // M2-22
    @Test
    fun `an icon outside the picker set is refused and nothing changes`(): Unit = runBlocking {
        val before = icons()
        for (bad in listOf("", "  ", "abc", "🚀", "🧋", "🍜🍜")) {
            try {
                repo.setIcon(id("餐饮"), bad)
                fail("<$bad> was accepted")
            } catch (e: IllegalArgumentException) {
                assertEquals("<$bad>", before, icons())
            }
        }
    }

    // M2-23
    @Test
    fun `icons follow a simple model over random operations`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 10), Arb.long()) { seed ->
            val r = Random(seed)
            val fresh = inMemoryDb()
            try {
                val repo = CategoryRepository(fresh)
                val model = repo.all().associate { it.id to it.icon }.toMutableMap()
                assertEquals(emptyList<String>(), model.values.filter { it.isBlank() })
                repeat(20) { step ->
                    val all = repo.all()
                    val any = all.random(r)
                    when (r.nextInt(5)) {
                        0 -> {
                            val parent = if (r.nextBoolean()) all.filter { it.parentId == null }.random(r) else null
                            val added = repo.add(EntryType.EXPENSE, parent?.id, "新$step")
                            val expected = parent?.let { model.getValue(it.id) } ?: CategoryIcons.FALLBACK
                            model[(added as CategoryResult.Ok).id] = expected
                        }
                        1 -> repo.rename(any.id, if (r.nextBoolean()) "改$step" else "房贷")
                        2 -> {
                            val picked = CategoryIcons.picker.random(r)
                            repo.setIcon(any.id, picked)
                            model[any.id] = picked
                        }
                        3 -> repo.setHidden(any.id, r.nextBoolean())
                        else -> repo.move(any.id, r.nextInt(all.count { it.type == any.type && it.parentId == any.parentId }))
                    }
                    assertEquals("seed $seed step $step", model.toMap(), repo.all().associate { it.id to it.icon })
                }
            } finally {
                fresh.close()
            }
        }
    }
}
