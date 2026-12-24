package app.tally.core.recurring

import app.tally.core.entry.CategoryRef
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import org.junit.Assert.assertEquals
import org.junit.Test

/** M27-08：能不能存一条周期账。 */
class RuleValidatorTest {
    private val today = d("2026-12-08")
    private val categories = listOf(CategoryRef(1, null, EntryType.EXPENSE), CategoryRef(2, null, EntryType.INCOME))
    private val good = RuleDraft(RecurringTemplate(EntryType.EXPENSE, 1, Currency.CNY, 100, ""), Frequency.MONTHLY, today)

    private fun check(draft: RuleDraft, previousStart: String? = null) =
        RuleValidator.check(draft, previousStart?.let(::d), today, categories)

    private fun withTemplate(change: RecurringTemplate.() -> RecurringTemplate) = good.copy(template = good.template.change())

    @Test
    fun `amount must be between one cent and the cap`() {
        assertEquals(RuleError.NonPositiveAmount, check(withTemplate { copy(originalCents = 0) }))
        assertEquals(RuleError.NonPositiveAmount, check(withTemplate { copy(originalCents = -1) }))
        assertEquals(null, check(withTemplate { copy(originalCents = 1) }))
        assertEquals(null, check(withTemplate { copy(originalCents = 1_000_000_000) }))
        assertEquals(RuleError.OverCap, check(withTemplate { copy(originalCents = 1_000_000_001) }))
    }

    @Test
    fun `category must exist and match the type`() {
        assertEquals(RuleError.UnknownCategory, check(withTemplate { copy(categoryId = 99) }))
        assertEquals(RuleError.CategoryTypeMismatch, check(withTemplate { copy(categoryId = 2) }))
    }

    @Test
    fun `a new or changed first date must be today up to the end of 2200`() {
        assertEquals(null, check(good))
        assertEquals(RuleError.StartInPast, check(good.copy(start = d("2026-12-07"))))
        assertEquals(null, check(good.copy(start = d("2200-12-31"))))
        assertEquals(RuleError.StartTooLate, check(good.copy(start = d("2201-01-01"))))
        assertEquals(RuleError.StartInPast, check(good.copy(start = d("2026-11-01")), previousStart = "2026-10-01"))
        assertEquals(RuleError.StartTooLate, check(good.copy(start = d("2201-01-01")), previousStart = "2026-10-01"))
    }

    @Test
    fun `an unchanged first date in the past is fine`() {
        assertEquals(null, check(good.copy(start = d("2026-10-01")), previousStart = "2026-10-01"))
    }
}
