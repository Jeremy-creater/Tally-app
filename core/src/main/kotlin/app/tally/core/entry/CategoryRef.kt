package app.tally.core.entry

/** 记账和校验时需要知道的分类信息（不依赖数据库）。parentId 为空是一级分类。 */
data class CategoryRef(
    val id: Long,
    val parentId: Long?,
    val type: EntryType,
    val hidden: Boolean = false,
)

/** 分类自己或它的一级分类被隐藏了，记新账时就不能选它。 */
internal fun CategoryRef.isHiddenIn(categories: List<CategoryRef>): Boolean =
    hidden || (parentId != null && categories.firstOrNull { it.id == parentId }?.hidden == true)

/** 这个 id 现在能不能作为 [type] 的分类被选中：存在、类型对、没被隐藏。 */
internal fun List<CategoryRef>.isSelectable(id: Long, type: EntryType): Boolean {
    val c = firstOrNull { it.id == id } ?: return false
    return c.type == type && !c.isHiddenIn(this)
}
