package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.budget.BudgetState
import app.tally.core.budget.BudgetStatus
import app.tally.core.money.AmountParser
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/** 预算的读写清除和当月用量。 */
@RunWith(AndroidJUnit4::class)
class BudgetRepositoryTest {
    private val db = inMemoryDb()
    private val repo = BudgetRepository(db)
    private val cap = AmountParser.MAX_CENTS
    private val dec = YearMonth.of(2026, 12)

    @After
    fun close() = db.close()

    private fun rows(query: String): List<String> = db.openHelper.writableDatabase.query(query).use { c ->
        buildList { while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { c.getString(it).orEmpty() }) }
    }

    private fun stored() = rows("SELECT categoryId, cents FROM category_budget ORDER BY categoryId") +
        rows("SELECT `key`, value FROM setting WHERE `key` = 'budget.total'")

    // M25-05
    @Test
    fun `set overwrite and clear keep one row per category and the total setting`(): Unit = runBlocking {
        val food = db.category("餐饮").id
        assertEquals(Budgets(), repo.get())
        assertEquals(BudgetSaveResult.Ok, repo.setTotal(500_000))
        assertEquals(BudgetSaveResult.Ok, repo.setCategory(food, 10_000))
        assertEquals(BudgetSaveResult.Ok, repo.setCategory(food, 20_000))
        assertEquals(Budgets(500_000, mapOf(food to 20_000L)), repo.get())
        assertEquals(listOf("$food|20000", "budget.total|500000"), stored())

        assertEquals(BudgetSaveResult.Ok, repo.setCategory(food, null))
        assertEquals(Budgets(500_000), repo.get())
        assertEquals(BudgetSaveResult.Ok, repo.setTotal(null))
        assertEquals(emptyList<String>(), stored())
    }

    // M25-05
    @Test
    fun `bad amounts children income and unknown categories are refused and nothing changes`(): Unit = runBlocking {
        val food = db.category("餐饮").id
        repo.setTotal(1)
        repo.setCategory(food, cap)
        val before = stored()
        assertEquals(listOf("$food|$cap", "budget.total|1"), before)
        for (bad in listOf(0L, -1L, cap + 1)) {
            assertEquals(BudgetSaveResult.OutOfRange, repo.setTotal(bad))
            assertEquals(BudgetSaveResult.OutOfRange, repo.setCategory(food, bad))
        }
        for (id in listOf(db.category("三餐").id, db.category("工资").id, 9_999L)) {
            assertEquals(BudgetSaveResult.NotExpenseParent, repo.setCategory(id, 100))
        }
        assertEquals(before, stored())
    }

    @Test
    fun `saving several at once is all or nothing`(): Unit = runBlocking {
        val food = db.category("餐饮").id
        val study = db.category("学习").id
        repo.setCategory(study, 700)
        val before = stored()
        assertEquals(BudgetSaveResult.OutOfRange, repo.save(100, mapOf(study to null, food to 0L)))
        assertEquals(before, stored())
        assertEquals(BudgetSaveResult.Ok, repo.save(100, mapOf(study to null, food to 300L)))
        assertEquals(Budgets(100, mapOf(food to 300L)), repo.get())
    }

    @Test
    fun `an unreadable stored total counts as not set`(): Unit = runBlocking {
        for (junk in listOf("abc", "0", "-5", (cap + 1).toString())) {
            db.settingDao().put("budget.total", junk)
            assertNull(junk, repo.get().total)
        }
        db.settingDao().put("budget.total", "1")
        assertEquals(1L, repo.get().total)
    }

    @Test
    fun `overview reads the month's entries and is absent for other months`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val food = db.category("餐饮").id
        repo.save(500_000, mapOf(food to 10_000L))
        val o = repo.overview(dec, dec, UiFixture.zone)!!
        assertEquals(BudgetStatus(500_000, 514_049), o.total)
        assertEquals(BudgetStatus(10_000, 7_499), o.categories.single().status)
        assertNull(repo.overview(dec.minusMonths(1), dec, UiFixture.zone))
    }

    // M24-03（预算部分）：隐藏分类的预算照样算、照样显示
    @Test
    fun `hiding a category leaves its budget status unchanged`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val transport = db.category("交通").id
        repo.setCategory(transport, 3_000)
        val before = repo.overview(dec, dec, UiFixture.zone)
        assertEquals(BudgetStatus(3_000, 2_550), before?.categories?.single()?.status)
        assertEquals(BudgetState.Warn, before!!.categories.single().status.state)
        CategoryRepository(db).setHidden(transport, true)
        assertEquals(before, repo.overview(dec, dec, UiFixture.zone))
    }
}
