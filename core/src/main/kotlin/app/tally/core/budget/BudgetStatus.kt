package app.tally.core.budget

import app.tally.core.category.CategoryNode
import app.tally.core.entry.EntryType
import app.tally.core.money.AmountError
import app.tally.core.money.AmountParser
import app.tally.core.money.MoneyResult
import app.tally.core.stats.CategoryBreakdown
import app.tally.core.stats.MonthlySummary
import app.tally.core.stats.StatCategory
import app.tally.core.stats.StatEntry
import java.time.YearMonth
import java.time.ZoneId

/** 预算用到什么程度。顺序从轻到重。 */
enum class BudgetState { Normal, Warn, Over }

/** 一项预算和它已经用掉的钱（分）。budgetCents 至少 1 分。只用整数运算。 */
data class BudgetStatus(val budgetCents: Long, val usedCents: Long) {
    /** 超过预算是超支；没超但用到 80% 是提醒。直接比金额，不看取整后的百分比。 */
    val state: BudgetState
        get() = when {
            usedCents > budgetCents -> BudgetState.Over
            usedCents * 100 >= budgetCents * 80 -> BudgetState.Warn
            else -> BudgetState.Normal
        }

    /** 用掉的百分比，向下取整，可以超过 100。 */
    val percent: Long get() = usedCents * 100 / budgetCents

    /** 还剩多少；超支时是负数。 */
    val remainingCents: Long get() = budgetCents - usedCents
}

data class CategoryBudgetStatus(val categoryId: Long, val name: String, val status: BudgetStatus)

/** 首页预算卡要显示的内容。total 为空表示没设总预算。 */
data class BudgetOverview(val total: BudgetStatus?, val categories: List<CategoryBudgetStatus>) {
    companion object {
        /**
         * [month] 里的预算使用情况。只在当月显示：[month] 不是 [currentMonth]、或一项预算都没设时返回 null。
         * 总预算算当月全部支出；分类预算算这个一级分类连同它的二级分类（隐藏的照样算），按分类的显示顺序排。
         */
        fun of(
            entries: List<StatEntry>,
            categories: List<StatCategory>,
            totalCents: Long?,
            categoryCents: Map<Long, Long>,
            month: YearMonth,
            currentMonth: YearMonth,
            zone: ZoneId,
        ): BudgetOverview? {
            if (month != currentMonth) return null
            val spent = CategoryBreakdown.of(entries, categories, month, zone).associate { it.parent.categoryId to it.parent.cents }
            val lines = categories
                .filter { it.id in categoryCents }
                .sortedWith(compareBy<StatCategory>({ it.sortOrder }, { it.id }))
                .map { CategoryBudgetStatus(it.id, it.name, BudgetStatus(categoryCents.getValue(it.id), spent[it.id] ?: 0)) }
            val total = totalCents?.let { BudgetStatus(it, MonthlySummary.of(entries, month, zone).expenseCents) }
            return if (total == null && lines.isEmpty()) null else BudgetOverview(total, lines)
        }
    }
}

/** 预算输入框里的内容：留空是不设（清除），否则是金额或者为什么不行。 */
sealed interface BudgetInput {
    data object Clear : BudgetInput
    data class Amount(val cents: Long) : BudgetInput
    data class Invalid(val error: AmountError) : BudgetInput

    companion object {
        fun parse(text: String): BudgetInput {
            if (text.isBlank()) return Clear
            return when (val r = AmountParser.parseYuanToCents(text)) {
                is MoneyResult.Ok -> Amount(r.value)
                is MoneyResult.Err -> Invalid(r.error)
            }
        }
    }
}

object BudgetRules {
    /** 预算范围：1 分到单笔上限。 */
    fun isValidAmount(cents: Long): Boolean = cents in 1..AmountParser.MAX_CENTS

    /** 只有支出的一级分类能单独设预算。 */
    fun canHaveBudget(category: CategoryNode): Boolean = category.parentId == null && category.type == EntryType.EXPENSE

    /** 设置页列出的分类：没隐藏的支出一级分类，加上隐藏了但还有预算的（好让人能清掉）。按显示顺序。 */
    fun editable(all: List<CategoryNode>, budgeted: Set<Long>): List<CategoryNode> = all
        .filter { canHaveBudget(it) && (!it.hidden || it.id in budgeted) }
        .sortedWith(compareBy<CategoryNode>({ it.sortOrder }, { it.id }))
}
