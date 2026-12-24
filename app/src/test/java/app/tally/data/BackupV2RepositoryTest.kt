package app.tally.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.BackupCategoryBudget
import app.tally.core.backup.BackupCodec
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.backup.BackupIssue
import app.tally.core.backup.BackupRecurringRule
import app.tally.core.backup.BackupSnapshot
import app.tally.core.backup.RowKind
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/** 备份第 2 版和真实数据库：预算、周期账原样备份和恢复；恢复是整份替换；任何失败一行都不变。 */
@RunWith(AndroidJUnit4::class)
class BackupV2RepositoryTest {
    private val db = inMemoryDb()
    private val repo = BackupRepository(db, ApplicationProvider.getApplicationContext<Context>().contentResolver, clock = { 1L })

    @After
    fun close() = db.close()

    private fun sql(statement: String) = db.openHelper.writableDatabase.execSQL(statement)

    private fun number(query: String): Long = db.openHelper.writableDatabase.query(query).use {
        it.moveToFirst()
        it.getLong(0)
    }

    private fun ruleCount() = number("SELECT COUNT(*) FROM recurring_rule")
    private fun budgetCount() = number("SELECT COUNT(*) FROM category_budget")

    private fun insertRule(id: Long?, categoryId: Long, note: String = "") = sql(
        "INSERT INTO recurring_rule (id, type, categoryId, currency, originalCents, note, frequency, startDay, " +
            "handledThroughDay, lastGeneratedDay, paused, createdAt) VALUES " +
            "(${id ?: "NULL"}, 'EXPENSE', $categoryId, 'USD', 999, '$note', 'YEARLY', 20700, 20800, NULL, 1, 123)",
    )

    /** 账、汇率、总预算、一条分类预算、一条周期账。 */
    private suspend fun seed() {
        UiFixture.seedFDec(db)
        SettingsRepository(db).setRate(Currency.USD, 7_000_000)
        db.settingDao().put("budget.total", "500000")
        sql("INSERT INTO category_budget (categoryId, cents) VALUES (${db.category("餐饮").id}, 150000)")
        insertRule(7, db.category("三餐").id, "假订阅")
    }

    // M23-01 (database side)
    @Test
    fun `snapshot holds every budget and every rule column`(): Unit = runBlocking {
        seed()
        val s = repo.snapshot()
        assertEquals(listOf(BackupCategoryBudget(db.category("餐饮").id, 150_000)), s.categoryBudgets)
        assertEquals(
            listOf(BackupRecurringRule(7, EntryType.EXPENSE, db.category("三餐").id, Currency.USD, 999, "假订阅", Frequency.YEARLY, 20_700, 20_800, null, true, 123)),
            s.recurringRules,
        )
        assertEquals("500000", s.settings["budget.total"])
    }

    // M23-06
    @Test
    fun `restore over rules and budgets on categories being replaced gives exactly the file`(): Unit = runBlocking {
        seed()
        val s = repo.snapshot()
        val pets = (CategoryRepository(db).add(EntryType.EXPENSE, null, "宠物") as CategoryResult.Ok).id
        insertRule(40, pets, "多出来的")
        insertRule(41, db.category("餐饮").id)
        sql("INSERT INTO category_budget (categoryId, cents) VALUES ($pets, 9)")
        sql("UPDATE category_budget SET cents = 1")
        db.settingDao().put("budget.total", "7")

        assertEquals(RestoreResult.Ok, repo.restore(s))
        assertEquals(s, repo.snapshot())
        assertEquals(1L, ruleCount())
        assertEquals(1L, budgetCount())
    }

    // M23-06: property over many shapes of rules and budgets, through the file format
    @Test
    fun `any rules and budgets come back unchanged after backup, file and restore`(): Unit = runBlocking {
        seed()
        val base = repo.snapshot()
        val parents = base.categories.filter { it.parentId == null && it.type == EntryType.EXPENSE }
        val random = Random(20261208)
        repeat(25) {
            val rules = (1..random.nextInt(0, 6)).map { n ->
                val cat = base.categories.random(random)
                BackupRecurringRule(
                    n * 10L, cat.type, cat.id, Currency.entries.random(random), random.nextLong(1, 1_000_000_001), "n$n",
                    Frequency.entries.random(random), random.nextLong(0, 40_000),
                    if (random.nextBoolean()) random.nextLong(0, 40_000) else null,
                    if (random.nextBoolean()) random.nextLong(0, 40_000) else null,
                    random.nextBoolean(), random.nextLong(),
                )
            }
            val budgets = parents.filter { random.nextBoolean() }.map { BackupCategoryBudget(it.id, random.nextLong(1, 1_000_000_001)) }.sortedBy { it.categoryId }
            val s = base.copy(recurringRules = rules, categoryBudgets = budgets)
            val file = BackupCodec.decode(BackupCodec.encode(s)) as BackupDecodeResult.Ok
            assertEquals(RestoreResult.Ok, repo.restore(file.snapshot))
            assertEquals(s, repo.snapshot())
        }
    }

    // M23-07
    @Test
    fun `restoring the v1 sample leaves no rules, budgets or total budget and keeps the lock`(): Unit = runBlocking {
        seed()
        db.settingDao().put("lock.enabled", "true")
        db.settingDao().put("lock.pinHash", "fake-hash")
        val text = File("../core/src/test/resources/backup/v1-sample.json").readText(Charsets.UTF_8)
        val v1 = (BackupCodec.decode(text) as BackupDecodeResult.Ok).snapshot

        assertEquals(RestoreResult.Ok, repo.restore(v1))
        assertEquals(0L, ruleCount())
        assertEquals(0L, budgetCount())
        assertEquals(null, db.settingDao().get("budget.total"))
        assertEquals("true", db.settingDao().get("lock.enabled"))
        assertEquals("fake-hash", db.settingDao().get("lock.pinHash"))
        assertEquals(2, db.entryDao().count())
    }

    // M23-08
    @Test
    fun `restoring twice equals once and the next rule id follows the restored maximum`(): Unit = runBlocking {
        seed()
        val s = repo.snapshot()
        insertRule(90, db.category("三餐").id)
        assertEquals(RestoreResult.Ok, repo.restore(s))
        val once = repo.snapshot()
        assertEquals(RestoreResult.Ok, repo.restore(s))
        assertEquals(once, repo.snapshot())
        assertEquals(s, once)
        assertEquals(1L, ruleCount())

        insertRule(null, db.category("三餐").id, "新的")
        assertEquals(8L, number("SELECT id FROM recurring_rule WHERE note = '新的'"))
    }

    // M23-09
    @Test
    fun `every rejected backup leaves the database as it was`(): Unit = runBlocking {
        seed()
        val before = repo.snapshot()
        val rule = BackupRecurringRule(7, EntryType.EXPENSE, db.category("三餐").id, Currency.CNY, 100, "", Frequency.WEEKLY, 20_700, null, null, false, 1)
        val food = db.category("餐饮").id
        val meals = db.category("三餐").id
        val salary = db.category("工资").id
        fun rules(vararg r: BackupRecurringRule) = before.copy(recurringRules = r.toList())
        fun budgets(vararg b: BackupCategoryBudget) = before.copy(categoryBudgets = b.toList())
        fun total(v: String) = before.copy(settings = before.settings + ("budget.total" to v))
        val cases: List<Pair<BackupSnapshot, BackupIssue>> = listOf(
            rules(rule.copy(categoryId = 999_999)) to BackupIssue.DanglingRuleCategory(7),
            rules(rule.copy(categoryId = salary)) to BackupIssue.RuleTypeMismatch(7),
            rules(rule.copy(originalCents = 0)) to BackupIssue.InvalidRuleAmount(7),
            rules(rule.copy(originalCents = 1_000_000_001)) to BackupIssue.InvalidRuleAmount(7),
            rules(rule, rule) to BackupIssue.DuplicateId(RowKind.RULE, 7),
            rules(rule.copy(id = 0)) to BackupIssue.InvalidId(RowKind.RULE, 0),
            budgets(BackupCategoryBudget(999_999, 1)) to BackupIssue.DanglingBudgetCategory(999_999),
            budgets(BackupCategoryBudget(meals, 1)) to BackupIssue.BudgetNotTopExpense(meals),
            budgets(BackupCategoryBudget(salary, 1)) to BackupIssue.BudgetNotTopExpense(salary),
            budgets(BackupCategoryBudget(food, 1), BackupCategoryBudget(food, 2)) to BackupIssue.DuplicateBudget(food),
            budgets(BackupCategoryBudget(food, 0)) to BackupIssue.InvalidBudgetAmount(food),
            budgets(BackupCategoryBudget(food, 1_000_000_001)) to BackupIssue.InvalidBudgetAmount(food),
        ) + listOf("", "abc", "0", "-1", "1.5", "1000000001").map { total(it) to BackupIssue.InvalidTotalBudget(it) }

        for ((bad, issue) in cases) {
            assertEquals("$issue", RestoreResult.Invalid(issue), repo.restore(bad))
            assertEquals("$issue", before, repo.snapshot())
        }
    }

    // M23-09
    @Test
    fun `a failure while writing rules or budgets undoes the whole restore`(): Unit = runBlocking {
        seed()
        val backup = repo.snapshot()
        db.entryDao().insert(cnyEntry(db.category("三餐").id, cents = 4321))
        sql("UPDATE recurring_rule SET originalCents = 5")
        sql("UPDATE category_budget SET cents = 6")
        val before = repo.snapshot()

        for (table in listOf("recurring_rule", "category_budget")) {
            sql("CREATE TRIGGER boom BEFORE INSERT ON `$table` BEGIN SELECT RAISE(ABORT, 'boom'); END")
            assertEquals(table, RestoreResult.Failed, repo.restore(backup))
            sql("DROP TRIGGER boom")
            assertEquals(table, before, repo.snapshot())
            assertEquals(table, 5L, number("SELECT originalCents FROM recurring_rule"))
            assertEquals(table, 6L, number("SELECT cents FROM category_budget"))
        }
        assertEquals(RestoreResult.Ok, repo.restore(backup))
        assertEquals(backup, repo.snapshot())
    }
}
