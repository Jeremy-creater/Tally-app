package app.tally.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.stats.CategoryShare
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/** 分类管理落到数据库：删用着的分类被拒绝、改名老账跟着变、隐藏不影响统计、排序能存下。 */
@RunWith(AndroidJUnit4::class)
class CategoryRepositoryTest {
    private val db = inMemoryDb()
    private val repo = CategoryRepository(db)
    private val stats = StatsRepository(db)
    private val dec = YearMonth.of(2026, 12)
    private val x = EntryType.EXPENSE

    @After
    fun close() = db.close()

    private suspend fun names(type: EntryType) = repo.pickerList(type).map { it.name }

    // W7-09
    @Test
    fun `deleting a used child is refused with a typed result and nothing changes`(): Unit = runBlocking {
        val e1 = UiFixture.seedFDec(db)
        val before = EntryRepository(db).getById(e1)
        val sancan = db.category("三餐")

        assertEquals(CategoryResult.InUse, repo.delete(sancan.id))
        assertEquals(sancan, db.category("三餐"))
        assertEquals(before, EntryRepository(db).getById(e1))
        assertEquals(60, db.categoryDao().count())
    }

    // W7-09b
    @Test
    fun `deleting a parent whose child is used is refused, nothing cascades`(): Unit = runBlocking {
        val e1 = db.entryDao().insert(cnyEntry(db.category("三餐").id))
        val before = db.entryDao().getById(e1)

        val result = runCatching { repo.delete(db.category("餐饮").id) }
        assertTrue("raw exception escaped: ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(CategoryResult.InUse, result.getOrNull())
        assertEquals(60, db.categoryDao().count())
        for (n in listOf("餐饮", "三餐", "买菜做饭", "零食水果")) assertEquals(n, db.category(n).name)
        assertEquals(before, db.entryDao().getById(e1))
    }

    // W7-10
    @Test
    fun `unused categories can be deleted, a parent takes its children with it`(): Unit = runBlocking {
        val added = repo.add(x, db.category("餐饮").id, "外卖")
        assertTrue(added is CategoryResult.Ok)
        assertEquals(61, db.categoryDao().count())
        assertEquals(CategoryResult.Ok((added as CategoryResult.Ok).id), repo.delete(added.id))
        assertEquals(60, db.categoryDao().count())
        assertTrue(db.categoryDao().findByName("外卖").isEmpty())

        val study = db.category("学习")
        assertEquals(CategoryResult.Ok(study.id), repo.delete(study.id))
        // Matrix W7-10 said 57; that is an arithmetic slip: 学习 + its 3 children = 4 rows, 60 - 4 = 56.
        assertEquals(56, db.categoryDao().count())
        for (n in listOf("学习", "书籍", "课程", "考试认证")) assertTrue(n, db.categoryDao().findByName(n).isEmpty())
    }

    // W7-11
    @Test
    fun `income parents can get children`(): Unit = runBlocking {
        val r = repo.add(EntryType.INCOME, db.category("副业").id, "稿费")
        assertTrue(r is CategoryResult.Ok)
        val stored = db.category("稿费")
        assertEquals(EntryType.INCOME, stored.type)
        assertEquals(db.category("副业").id, stored.parentId)
        assertEquals(listOf("工资", "年终奖", "副业", "稿费", "投资理财", "其他"), names(EntryType.INCOME))
    }

    // W7-12
    @Test
    fun `hiding a parent removes it and its children from the picker but not from stats, unhide restores`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val fun_ = db.category("娱乐")
        repo.setHidden(fun_.id, false)
        val pickerBefore = repo.pickerList(x)
        val statsBefore = stats.breakdown(dec, UiFixture.zone)
        val entriesBefore = db.entryDao().getAll()

        repo.setHidden(fun_.id, true)
        assertTrue(db.category("娱乐").hidden)
        val hiddenPicker = names(x)
        for (n in listOf("娱乐", "电影演出", "游戏", "旅行出游", "其他娱乐")) assertFalse(n, n in hiddenPicker)
        assertEquals(pickerBefore.size - 5, hiddenPicker.size)
        val statsHidden = stats.breakdown(dec, UiFixture.zone)
        assertEquals(statsBefore, statsHidden)
        assertEquals(4000L, statsHidden.single { it.parent.name == "娱乐" }.parent.cents)
        assertEquals(entriesBefore, db.entryDao().getAll())

        repo.setHidden(fun_.id, false)
        assertEquals(pickerBefore, repo.pickerList(x))
    }

    // W7-13
    @Test
    fun `renaming a category shows the new name on old entries`(): Unit = runBlocking {
        val e1 = UiFixture.seedFDec(db)
        val sancan = db.category("三餐")
        assertEquals(CategoryResult.Ok(sancan.id), repo.rename(sancan.id, "正餐"))
        val canyin = stats.breakdown(dec, UiFixture.zone).single { it.parent.name == "餐饮" }
        assertEquals(CategoryShare(sancan.id, "正餐", 3000, canyin.children.first().basisPoints), canyin.children.first())
        assertEquals(sancan.id, db.entryDao().getById(e1)!!.categoryId)
        assertEquals(60, db.categoryDao().count())
    }

    // W7-13b
    @Test
    fun `add and rename go through the name rules`(): Unit = runBlocking {
        val canyin = db.category("餐饮").id
        val r = repo.add(x, canyin, " 外卖 ")
        assertTrue(r is CategoryResult.Ok)
        assertEquals("外卖", db.categoryDao().getAll().single { it.id == (r as CategoryResult.Ok).id }.name)
        assertEquals(61, db.categoryDao().count())

        assertEquals(CategoryResult.Duplicate, repo.add(x, canyin, "外卖"))
        assertEquals(61, db.categoryDao().count())

        val sancan = db.category("三餐")
        assertEquals(CategoryResult.Duplicate, repo.rename(sancan.id, "买菜做饭"))
        assertEquals(sancan, db.category("三餐"))
        assertEquals(1, db.categoryDao().findByName("买菜做饭").size)
        assertEquals(61, db.categoryDao().count())

        assertEquals(CategoryResult.Blank, repo.add(x, canyin, "  "))
        assertEquals(CategoryResult.TooLong, repo.add(x, canyin, "饭".repeat(21)))
        assertEquals(CategoryResult.Blank, repo.rename(sancan.id, ""))
        assertEquals(61, db.categoryDao().count())
        assertEquals("三餐", db.category("三餐").name)
    }

    // W7-13b (added): a new parent goes last among its type, a child cannot be added under a parent of the other type
    @Test
    fun `a new parent is added at the end of its type`(): Unit = runBlocking {
        val r = repo.add(x, null, "宠物")
        assertTrue(r is CategoryResult.Ok)
        assertEquals("宠物", repo.pickerList(x).last().name)
        assertEquals(CategoryResult.Duplicate, repo.add(x, null, "餐饮"))
        assertTrue(repo.add(EntryType.INCOME, null, "餐饮") is CategoryResult.Ok)
    }

    // W7-14
    @Test
    fun `moving a parent to the top is stored and survives reopening`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = "w7-14.db"
        context.deleteDatabase(file)
        try {
            val first = TallyDatabase.builder(context, file).build()
            val r = CategoryRepository(first)
            r.move(first.category("交通").id, 0)
            first.close()

            val again = TallyDatabase.builder(context, file).build()
            val parents = CategoryRepository(again).pickerList(x).filter { it.parentId == null }.map { it.name }
            assertEquals(listOf("交通", "餐饮", "居住", "购物"), parents.take(4))
            assertEquals(11, parents.size)
            assertEquals((0..10).toList(), again.categoryDao().parents(x).map { it.sortOrder })
            again.close()
        } finally {
            context.deleteDatabase(file)
        }
    }

    // W7-14 (added): moving a child stays within its parent
    @Test
    fun `moving a child reorders only its siblings`(): Unit = runBlocking {
        repo.move(db.category("零食水果").id, 0)
        val canyin = db.category("餐饮").id
        assertEquals(listOf("零食水果", "三餐", "买菜做饭"), db.categoryDao().children(canyin).map { it.name })
        assertEquals(listOf("餐饮", "零食水果", "三餐", "买菜做饭", "居住"), names(x).take(5))
    }
}
