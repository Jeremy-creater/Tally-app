package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.pair
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 分类和周期账、预算的关系：周期账用着的不能删；删得掉的分类连带删预算；任何时候没有悬空引用。 */
@RunWith(AndroidJUnit4::class)
class CategoryRelationsTest {
    private val db = inMemoryDb()
    private val repo = CategoryRepository(db)

    @After
    fun close() = db.close()

    private fun sql(statement: String) = db.openHelper.writableDatabase.execSQL(statement)

    private fun rows(query: String): List<String> = db.openHelper.writableDatabase.query(query).use { c ->
        buildList { while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { c.getString(it).orEmpty() }) }
    }

    private fun rules() = rows("SELECT * FROM recurring_rule ORDER BY id")
    private fun budgets() = rows("SELECT * FROM category_budget ORDER BY categoryId")
    private fun budgetIds() = rows("SELECT categoryId FROM category_budget ORDER BY categoryId").map { it.toLong() }

    private fun addRule(categoryId: Long, paused: Boolean = false) = sql(
        "INSERT INTO recurring_rule (type, categoryId, currency, originalCents, note, frequency, startDay, paused, createdAt) " +
            "VALUES ('EXPENSE', $categoryId, 'CNY', 300000, '', 'MONTHLY', 20800, ${if (paused) 1 else 0}, 1)",
    )

    private fun setBudget(categoryId: Long, cents: Long = 10_000) =
        sql("INSERT OR REPLACE INTO category_budget (categoryId, cents) VALUES ($categoryId, $cents)")

    private suspend fun attemptDelete(id: Long): Any? = runCatching { repo.delete(id) }.let { it.getOrNull() ?: it.exceptionOrNull() }

    private suspend fun assertRefusedUnchanged(id: Long) {
        val categories = db.categoryDao().getAll()
        val rulesBefore = rules()
        val budgetsBefore = budgets()
        assertEquals(CategoryResult.UsedByRecurring, attemptDelete(id))
        assertEquals(categories, db.categoryDao().getAll())
        assertEquals(rulesBefore, rules())
        assertEquals(budgetsBefore, budgets())
    }

    // M24-01
    @Test
    fun `a rule on a child blocks deleting the child and its parent, nothing changes`(): Unit = runBlocking {
        val loan = db.category("车贷").id
        val transport = db.category("车贷").parentId!!
        setBudget(transport)
        addRule(loan)
        assertRefusedUnchanged(loan)
        assertRefusedUnchanged(transport)
    }

    // M24-01 (paused rule, and a rule directly on a parent that has a budget)
    @Test
    fun `a paused rule and a rule on the parent itself also block deletion`(): Unit = runBlocking {
        val study = db.category("学习").id
        setBudget(study)
        addRule(study, paused = true)
        assertRefusedUnchanged(study)
    }

    // M24-02
    @Test
    fun `deleting an unused category removes its budget and keeps the others`(): Unit = runBlocking {
        val study = db.category("学习").id
        val food = db.category("餐饮").id
        setBudget(study)
        setBudget(food, 20_000)
        db.settingDao().put("budget.total", "500000")

        assertEquals(CategoryResult.Ok(study), repo.delete(study))
        assertEquals(listOf("$food|20000"), budgets())
        assertEquals("500000", db.settingDao().get("budget.total"))
    }

    // M24-02
    @Test
    fun `once the rule is moved or deleted the category can be deleted`(): Unit = runBlocking {
        val loan = db.category("车贷").id
        addRule(loan)
        assertRefusedUnchanged(loan)
        sql("UPDATE recurring_rule SET categoryId = ${db.category("餐饮").id}")
        assertEquals(CategoryResult.Ok(loan), repo.delete(loan))

        val study = db.category("学习").id
        addRule(study)
        assertRefusedUnchanged(study)
        sql("DELETE FROM recurring_rule WHERE categoryId = $study")
        assertEquals(CategoryResult.Ok(study), repo.delete(study))
    }

    // M24-03 (the part that exists now: generation and budget status come with later work)
    @Test
    fun `hiding keeps rules and budgets and does not change the delete rule`(): Unit = runBlocking {
        val loan = db.category("车贷").id
        val transport = db.category("车贷").parentId!!
        setBudget(transport)
        addRule(loan)
        val rulesBefore = rules()
        val budgetsBefore = budgets()
        repo.setHidden(transport, true)
        assertEquals(rulesBefore, rules())
        assertEquals(budgetsBefore, budgets())
        assertRefusedUnchanged(transport)
    }

    // M24-04
    @Test
    fun `no sequence of operations leaves a rule or budget pointing at a missing category`(): Unit = runBlocking {
        val pool = listOf("车贷", "学习", "书籍", "课程", "餐饮", "三餐").map { db.category(it).id } +
            db.category("车贷").parentId!!
        checkAll(20, Arb.list(Arb.pair(Arb.int(0..4), Arb.int(0..pool.lastIndex)), 1..25)) { ops ->
            for ((op, pick) in ops) {
                val all = db.categoryDao().getAll()
                val id = pool[pick]
                if (all.none { it.id == id }) continue
                when (op) {
                    0 -> addRule(id)
                    1 -> sql("DELETE FROM recurring_rule WHERE categoryId = $id")
                    2 -> setBudget(id)
                    3 -> sql("DELETE FROM category_budget WHERE categoryId = $id")
                    else -> {
                        val subtree = all.filter { it.id == id || it.parentId == id }.map { it.id }.toSet()
                        val used = rows("SELECT categoryId FROM recurring_rule").any { it.toLong() in subtree }
                        val budgetsBefore = budgetIds()
                        if (used) {
                            assertRefusedUnchanged(id)
                        } else {
                            assertEquals(CategoryResult.Ok(id), attemptDelete(id))
                            assertEquals(budgetsBefore.filterNot { it in subtree }, budgetIds())
                        }
                    }
                }
                for (table in listOf("recurring_rule", "category_budget")) {
                    assertEquals(
                        table,
                        listOf("0"),
                        rows("SELECT COUNT(*) FROM $table WHERE categoryId NOT IN (SELECT id FROM category)"),
                    )
                }
            }
        }
    }
}
