package app.tally.core.entry

import app.tally.core.money.Currency

/**
 * 正在填写的一笔账。amountCents 为 0 表示还没输入金额。
 * 新账默认：支出、人民币、当前时间、该类型上次用的分类（那个分类已删除或被隐藏就不预选）。
 */
data class EntryDraft(
    val type: EntryType = EntryType.EXPENSE,
    val amountCents: Long = 0,
    val currency: Currency = Currency.CNY,
    val categoryId: Long?,
    val occurredAt: Long,
    val note: String = "",
    val tags: List<String> = emptyList(),
) {
    /** 切换支出/收入：分类换成新类型上次用的那个（没有或不能选就留空），其他内容不变。 */
    fun switchType(type: EntryType, lastUsed: Map<EntryType, Long?>, categories: List<CategoryRef>): EntryDraft =
        copy(type = type, categoryId = preselect(type, lastUsed, categories))

    companion object {
        fun new(now: Long, lastUsed: Map<EntryType, Long?>, categories: List<CategoryRef>): EntryDraft =
            EntryDraft(categoryId = preselect(EntryType.EXPENSE, lastUsed, categories), occurredAt = now)

        /** 修改一笔已存的账时，从它的内容开始填。 */
        fun from(stored: ValidEntry): EntryDraft = EntryDraft(
            type = stored.type,
            amountCents = stored.originalCents,
            currency = stored.currency,
            categoryId = stored.categoryId,
            occurredAt = stored.occurredAt,
            note = stored.note,
            tags = stored.tags.toList(),
        )

        private fun preselect(type: EntryType, lastUsed: Map<EntryType, Long?>, categories: List<CategoryRef>): Long? =
            lastUsed[type]?.takeIf { categories.isSelectable(it, type) }
    }
}
