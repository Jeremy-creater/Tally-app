package app.tally.core.entry

import app.tally.core.entry.EntryType.EXPENSE
import app.tally.core.entry.EntryType.INCOME
import app.tally.core.money.Currency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EntryDraftTest {
    private val cats = SeededCategories.build()
    private val now = 1_796_097_600_000

    @Test
    fun `fixture ids follow the seeding order`() {
        assertEquals(12L, cats.id("交通"))
        assertEquals(56L, cats.id("工资"))
    }

    // W4-01
    @Test
    fun `new draft defaults to expense, now, CNY and the last-used expense category`() {
        val draft = EntryDraft.new(now, mapOf(EXPENSE to 12L, INCOME to null), cats.list)
        assertEquals(
            EntryDraft(
                type = EXPENSE,
                amountCents = 0,
                currency = Currency.CNY,
                categoryId = 12,
                occurredAt = now,
                note = "",
                tags = emptyList(),
            ),
            draft,
        )
    }

    // W4-02 — the matrix's INCOME id "50" is an expense category (人身保险) in seeding
    // order, so the selectable income category 工资 (56) stands in for it.
    @Test
    fun `last-used category follows the type`() {
        assertNull(EntryDraft.new(now, emptyMap(), cats.list).categoryId)

        val lastUsed = mapOf(EXPENSE to 12L, INCOME to 56L)
        val draft = EntryDraft.new(now, lastUsed, cats.list)
        assertEquals(12L, draft.categoryId)
        val income = draft.switchType(INCOME, lastUsed, cats.list)
        assertEquals(INCOME, income.type)
        assertEquals(56L, income.categoryId)
        val back = income.switchType(EXPENSE, lastUsed, cats.list)
        assertEquals(EXPENSE, back.type)
        assertEquals(12L, back.categoryId)

        val noIncome = mapOf(EXPENSE to 12L)
        val switched = EntryDraft.new(now, noIncome, cats.list).switchType(INCOME, noIncome, cats.list)
        assertEquals(INCOME, switched.type)
        assertNull(switched.categoryId)
    }

    @Test
    fun `switching type keeps amount, currency, time, note and tags`() {
        val lastUsed = mapOf(EXPENSE to 12L, INCOME to 56L)
        val draft = EntryDraft.new(now, lastUsed, cats.list)
            .copy(amountCents = 1230, currency = Currency.USD, note = "n", tags = listOf("旅行"))
        val switched = draft.switchType(INCOME, lastUsed, cats.list)
        assertEquals(draft.copy(type = INCOME, categoryId = 56L), switched)
    }

    // W4-02b
    @Test
    fun `a deleted or hidden last-used category is not preselected`() {
        val sanCan = cats.id("三餐")
        val game = cats.id("游戏")
        assertNull(EntryDraft.new(now, mapOf(EXPENSE to sanCan), cats.without("三餐").list).categoryId)
        assertNull(EntryDraft.new(now, mapOf(EXPENSE to game), cats.hiding("娱乐").list).categoryId)
        assertNull(EntryDraft.new(now, mapOf(EXPENSE to game), cats.hiding("游戏").list).categoryId)
        assertEquals(game, EntryDraft.new(now, mapOf(EXPENSE to game), cats.list).categoryId)
    }

    @Test
    fun `a last-used category of the other type is not preselected`() {
        assertNull(EntryDraft.new(now, mapOf(EXPENSE to cats.id("工资")), cats.list).categoryId)
    }

    @Test
    fun `draft from a stored entry carries every field`() {
        val stored = ValidEntry(INCOME, 7000, Currency.USD, 1000, 7_000_000, 56, now, "备注", setOf("日本", "旅行"))
        val draft = EntryDraft.from(stored)
        assertEquals(
            EntryDraft(INCOME, 1000, Currency.USD, 56, now, "备注", listOf("旅行", "日本")),
            draft.copy(tags = draft.tags.sorted()),
        )
    }
}
