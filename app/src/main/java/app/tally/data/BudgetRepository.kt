package app.tally.data

import androidx.room.withTransaction
import app.tally.core.backup.BackupSnapshot
import app.tally.core.budget.BudgetOverview
import app.tally.core.budget.BudgetRules
import app.tally.core.category.toStat
import app.tally.core.stats.MonthRange
import app.tally.data.entity.CategoryBudgetEntity
import java.time.YearMonth
import java.time.ZoneId

/** 现在设着的预算（分）：每月总预算和各分类预算。 */
data class Budgets(val total: Long? = null, val categories: Map<Long, Long> = emptyMap())

/** 保存预算的结果。不是 [Ok] 时数据库不变。 */
enum class BudgetSaveResult { Ok, OutOfRange, NotExpenseParent }

/**
 * 预算的读写：总预算是设置项 [BackupSnapshot.BUDGET_TOTAL_KEY]，分类预算在表 `category_budget`。
 * 规则和计算都在 core 的 budget 包里。金额传 null 表示清除。
 */
class BudgetRepository(private val db: TallyDatabase) {
    private val dao get() = db.budgetDao()

    suspend fun get(): Budgets = Budgets(
        total = db.settingDao().get(BackupSnapshot.BUDGET_TOTAL_KEY)?.toLongOrNull()?.takeIf(BudgetRules::isValidAmount),
        categories = dao.getAll().associate { it.categoryId to it.cents },
    )

    suspend fun setTotal(cents: Long?): BudgetSaveResult = db.withTransaction {
        if (cents != null && !BudgetRules.isValidAmount(cents)) return@withTransaction BudgetSaveResult.OutOfRange
        writeTotal(cents)
        BudgetSaveResult.Ok
    }

    suspend fun setCategory(categoryId: Long, cents: Long?): BudgetSaveResult = db.withTransaction {
        check(categoryId, cents).also { if (it == BudgetSaveResult.Ok) writeCategory(categoryId, cents) }
    }

    /** 一次保存总预算和若干分类预算；有一项不合格就什么都不改。没列出的分类不动。 */
    suspend fun save(total: Long?, categories: Map<Long, Long?>): BudgetSaveResult = db.withTransaction {
        if (total != null && !BudgetRules.isValidAmount(total)) return@withTransaction BudgetSaveResult.OutOfRange
        for ((id, cents) in categories) {
            val result = check(id, cents)
            if (result != BudgetSaveResult.Ok) return@withTransaction result
        }
        writeTotal(total)
        for ((id, cents) in categories) writeCategory(id, cents)
        BudgetSaveResult.Ok
    }

    /** 首页预算卡的内容；不该显示时返回 null。 */
    suspend fun overview(month: YearMonth, currentMonth: YearMonth, zone: ZoneId): BudgetOverview? {
        val budgets = get()
        val range = MonthRange.of(month, zone)
        return BudgetOverview.of(
            EntryRepository(db).between(range.start, range.endExclusive).map { it.toStat() },
            db.categoryDao().getAll().map { it.toNode().toStat() },
            budgets.total,
            budgets.categories,
            month,
            currentMonth,
            zone,
        )
    }

    /** 清除总是可以；设金额要在范围内，且分类是支出一级分类。 */
    private suspend fun check(categoryId: Long, cents: Long?): BudgetSaveResult {
        if (cents == null) return BudgetSaveResult.Ok
        if (!BudgetRules.isValidAmount(cents)) return BudgetSaveResult.OutOfRange
        val category = db.categoryDao().getById(categoryId)?.toNode()
        return if (category != null && BudgetRules.canHaveBudget(category)) BudgetSaveResult.Ok else BudgetSaveResult.NotExpenseParent
    }

    private suspend fun writeTotal(cents: Long?) {
        if (cents == null) {
            db.settingDao().delete(BackupSnapshot.BUDGET_TOTAL_KEY)
        } else {
            db.settingDao().put(BackupSnapshot.BUDGET_TOTAL_KEY, cents.toString())
        }
    }

    private suspend fun writeCategory(categoryId: Long, cents: Long?) {
        if (cents == null) dao.delete(categoryId) else dao.put(CategoryBudgetEntity(categoryId, cents))
    }
}
