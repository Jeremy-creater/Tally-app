package app.tally.core.recurring

import app.tally.core.entry.CategoryRef
import app.tally.core.money.AmountParser
import java.time.LocalDate

/** 要保存的周期账；[id] 为 null 表示新建。 */
data class RuleDraft(
    val template: RecurringTemplate,
    val frequency: Frequency,
    val start: LocalDate,
    val id: Long? = null,
)

/** 周期账为什么不能存。 */
enum class RuleError { NonPositiveAmount, OverCap, UnknownCategory, CategoryTypeMismatch, StartInPast, StartTooLate }

object RuleValidator {
    /**
     * 能存就返回 null。[previousStart] 是原来的首次日期（新建时为 null）：
     * 首次日期没改就不检查它（早就开始的周期账也要能改金额）；新填或改过的要在今天到 [RecurringDates.MAX] 之间。
     */
    fun check(draft: RuleDraft, previousStart: LocalDate?, today: LocalDate, categories: List<CategoryRef>): RuleError? {
        val template = draft.template
        if (template.originalCents <= 0) return RuleError.NonPositiveAmount
        if (template.originalCents > AmountParser.MAX_CENTS) return RuleError.OverCap
        val category = categories.firstOrNull { it.id == template.categoryId } ?: return RuleError.UnknownCategory
        if (category.type != template.type) return RuleError.CategoryTypeMismatch
        if (draft.start != previousStart) {
            if (draft.start < today) return RuleError.StartInPast
            if (draft.start > RecurringDates.MAX) return RuleError.StartTooLate
        }
        return null
    }
}
