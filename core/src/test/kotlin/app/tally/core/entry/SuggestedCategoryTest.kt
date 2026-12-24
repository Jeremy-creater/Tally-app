package app.tally.core.entry

import app.tally.core.money.RateTable
import org.junit.Assert.assertEquals
import org.junit.Test

/** 记住的商户分类隐藏了也能用（M34-09 的纯逻辑部分）。 */
class SuggestedCategoryTest {
    private val categories = listOf(
        CategoryRef(1, null, EntryType.EXPENSE, hidden = true),
        CategoryRef(2, 1, EntryType.EXPENSE),
        CategoryRef(3, null, EntryType.EXPENSE, hidden = true),
        CategoryRef(4, null, EntryType.INCOME),
    )
    private val rates = RateTable(null, null, null)

    private fun check(categoryId: Long, suggested: Long?) = EntryValidator.validateSuggested(
        EntryDraft(amountCents = 100, categoryId = categoryId, occurredAt = 5),
        categories,
        rates,
        suggested,
    )

    @Test
    fun `only the suggested category may be hidden`() {
        for (id in listOf(1L, 2L, 3L)) {
            assertEquals(id, (check(id, suggested = id) as EntryResult.Ok).entry.categoryId)
            assertEquals(EntryResult.Err(EntryError.CategoryHidden), check(id, suggested = null))
        }
        assertEquals(EntryResult.Err(EntryError.CategoryHidden), check(3, suggested = 1))
        assertEquals(EntryResult.Err(EntryError.CategoryTypeMismatch), check(4, suggested = 4))
    }
}
