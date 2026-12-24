package app.tally.core.entry

import app.tally.core.money.AmountParser
import app.tally.core.money.Currency
import app.tally.core.money.FxConverter
import app.tally.core.money.MoneyResult
import app.tally.core.money.RateTable
import app.tally.core.tag.TagName
import app.tally.core.tag.TagNameResult

/**
 * 通过校验、可以存的一笔账：人民币金额和汇率已定死，以后改汇率设置不影响它。
 * 永远满足 cnyCents == FxConverter.toCnyCents(originalCents, rateMicros)；人民币账 rateMicros == 1_000_000。
 * tags 是整理过的标签名。
 */
data class ValidEntry(
    val type: EntryType,
    val cnyCents: Long,
    val currency: Currency,
    val originalCents: Long,
    val rateMicros: Long,
    val categoryId: Long,
    val occurredAt: Long,
    val note: String,
    val tags: Set<String>,
)

/** 这笔账为什么不能存。按 金额 → 分类 → 汇率 → 折算结果 的顺序检查，报第一个问题。 */
sealed interface EntryError {
    data object NonPositiveAmount : EntryError
    data object OverCap : EntryError
    data object NoCategory : EntryError
    data object UnknownCategory : EntryError
    data object CategoryTypeMismatch : EntryError
    data object CategoryHidden : EntryError
    data class MissingRate(val currency: Currency) : EntryError

    /** 外币折成人民币四舍五入后是 0 分。 */
    data object RoundsToZero : EntryError
}

sealed interface EntryResult {
    data class Ok(val entry: ValidEntry) : EntryResult
    data class Err(val error: EntryError) : EntryResult
}

object EntryValidator {
    /** 新记一笔：用当前汇率设置定下汇率；不能记到隐藏的分类里。 */
    fun validate(draft: EntryDraft, categories: List<CategoryRef>, rates: RateTable): EntryResult =
        check(draft, categories, rates, keptCategoryId = null, keptRate = null)

    /**
     * 新记一笔，分类可能是程序带出来的 [suggestedCategoryId]（记住的商户分类）：
     * 选的就是它时即使已隐藏也能用；换成别的分类时和 [validate] 一样。
     */
    fun validateSuggested(
        draft: EntryDraft,
        categories: List<CategoryRef>,
        rates: RateTable,
        suggestedCategoryId: Long?,
    ): EntryResult = check(draft, categories, rates, keptCategoryId = suggestedCategoryId, keptRate = null)

    /**
     * 修改已存的一笔：币种没变就沿用存着的汇率（不看当前设置）；换了币种才取当前汇率。
     * 分类没变时即使它已被隐藏也能改（老账在隐藏分类里也要能改）。
     */
    fun revalidateEdit(stored: ValidEntry, draft: EntryDraft, categories: List<CategoryRef>, rates: RateTable): EntryResult =
        check(
            draft,
            categories,
            rates,
            keptCategoryId = stored.categoryId,
            keptRate = stored.rateMicros.takeIf { draft.currency == stored.currency },
        )

    private fun check(
        draft: EntryDraft,
        categories: List<CategoryRef>,
        rates: RateTable,
        keptCategoryId: Long?,
        keptRate: Long?,
    ): EntryResult {
        val amount = draft.amountCents
        if (amount <= 0) return EntryResult.Err(EntryError.NonPositiveAmount)
        if (amount > AmountParser.MAX_CENTS) return EntryResult.Err(EntryError.OverCap)

        val categoryId = draft.categoryId ?: return EntryResult.Err(EntryError.NoCategory)
        val category = categories.firstOrNull { it.id == categoryId } ?: return EntryResult.Err(EntryError.UnknownCategory)
        if (category.type != draft.type) return EntryResult.Err(EntryError.CategoryTypeMismatch)
        if (categoryId != keptCategoryId && category.isHiddenIn(categories)) return EntryResult.Err(EntryError.CategoryHidden)

        val rate = keptRate ?: when (val r = rates.rate(draft.currency)) {
            is MoneyResult.Ok -> r.value
            is MoneyResult.Err -> return EntryResult.Err(EntryError.MissingRate(draft.currency))
        }

        val cnyCents = FxConverter.toCnyCents(amount, rate)
        if (cnyCents <= 0) return EntryResult.Err(EntryError.RoundsToZero)

        val tags = draft.tags.mapNotNull { (TagName.normalize(it) as? TagNameResult.Ok)?.name }.toSet()
        return EntryResult.Ok(
            ValidEntry(
                type = draft.type,
                cnyCents = cnyCents,
                currency = draft.currency,
                originalCents = amount,
                rateMicros = rate,
                categoryId = categoryId,
                occurredAt = draft.occurredAt,
                note = draft.note,
                tags = tags,
            ),
        )
    }
}
