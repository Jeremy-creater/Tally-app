package app.tally.core.notify

import app.tally.core.category.CategoryNode
import app.tally.core.entry.EntryType

/** 记住的商户设置：这个商户的这类账上次选了哪个分类、是否信任。 */
data class MerchantMemory(
    val merchant: String,
    val type: EntryType,
    val categoryId: Long,
    val trusted: Boolean = false,
)

/** 按商户猜分类（PRD F10-4、F10-11）。 */
object CategoryGuess {
    private const val FALLBACK_NAME = "其他"

    /**
     * 商户名一字不差、类型相同的记忆优先（分类隐藏了也照用）；商户为空没有记忆。
     * 否则用没隐藏的一级“其他”，再否则按排序号取最后一个没隐藏的一级分类；都没有返回 null。
     */
    fun guess(type: EntryType, merchant: String, memories: List<MerchantMemory>, categories: List<CategoryNode>): Long? {
        val ofType = categories.filter { it.type == type }
        val remembered = memories
            .firstOrNull { merchant.isNotEmpty() && it.merchant == merchant && it.type == type }
            ?.categoryId
        if (remembered != null && ofType.any { it.id == remembered }) return remembered

        val visibleTop = ofType.filter { it.parentId == null && !it.hidden }
        val fallback = visibleTop.firstOrNull { it.name == FALLBACK_NAME }
            ?: visibleTop.maxWithOrNull(compareBy<CategoryNode> { it.sortOrder }.thenBy { it.id })
        return fallback?.id
    }
}
