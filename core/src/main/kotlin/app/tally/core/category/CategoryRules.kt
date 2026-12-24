package app.tally.core.category

import app.tally.core.entry.EntryType
import app.tally.core.stats.StatCategory
import app.tally.core.tag.TagName
import app.tally.core.tag.TagNameResult

/** 分类管理用的分类信息（不依赖数据库）。parentId 为空是一级分类。 */
data class CategoryNode(
    val id: Long,
    val parentId: Long?,
    val type: EntryType,
    val name: String,
    val sortOrder: Int,
    val hidden: Boolean = false,
    /** 表情图标（PRD F3-7）。空的表示还没配，见 [CategoryIcons.fill]。 */
    val icon: String = "",
)

/** 统计只看名字和顺序，不看隐藏：隐藏的分类照样统计。 */
fun CategoryNode.toStat(): StatCategory = StatCategory(id, parentId, name, sortOrder)

/** 分类名检查的结果：整理后的名字，或者为什么不行。 */
sealed interface CategoryNameResult {
    data class Ok(val name: String) : CategoryNameResult
    data object Blank : CategoryNameResult
    data object TooLong : CategoryNameResult
    data object Duplicate : CategoryNameResult
}

enum class RefuseReason { InUse, UsedByRecurring }

sealed interface DeleteCheck {
    data object Allowed : DeleteCheck
    data class Refused(val reason: RefuseReason) : DeleteCheck
}

/** 分类管理的规则：删、起名、排序、隐藏，以及记账时能选哪些分类。 */
object CategoryRules {
    /** 名字最多 20 个字（按字符算，一个表情算一个字）。 */
    const val MAX_NAME_LENGTH = 20

    /**
     * 分类自己和它的二级分类都没有账、也没有周期账在用，才能删（删一级分类会连带删它的二级分类）。
     * [recurringRules] 是这些分类上的周期账条数。有账时优先报“在用”：删掉周期账也还是删不了。
     */
    fun canDelete(ownUsage: Int, childUsages: List<Int> = emptyList(), recurringRules: Int = 0): DeleteCheck = when {
        ownUsage > 0 || childUsages.any { it > 0 } -> DeleteCheck.Refused(RefuseReason.InUse)
        recurringRules > 0 -> DeleteCheck.Refused(RefuseReason.UsedByRecurring)
        else -> DeleteCheck.Allowed
    }

    /**
     * 检查新名字：先整理（去首尾空白，中间连续空白合成一个），不能为空、不超过 20 个字，
     * 不能和同一位置（同类型、同一个上级）的其他分类重名。[selfId] 是改名时的分类自己，不和自己比。
     */
    fun validateName(raw: String, type: EntryType, parentId: Long?, all: List<CategoryNode>, selfId: Long? = null): CategoryNameResult {
        val name = when (val n = TagName.normalize(raw)) {
            is TagNameResult.Ok -> n.name
            TagNameResult.Blank -> return CategoryNameResult.Blank
        }
        if (name.codePointCount(0, name.length) > MAX_NAME_LENGTH) return CategoryNameResult.TooLong
        val clash = all.any { it.id != selfId && it.type == type && it.parentId == parentId && it.name == name }
        return if (clash) CategoryNameResult.Duplicate else CategoryNameResult.Ok(name)
    }

    /** 把第 [from] 个挪到第 [to] 个位置，其余的先后不变；排序号重新编成 0..n-1。 */
    fun reorder(siblings: List<CategoryNode>, from: Int, to: Int): List<CategoryNode> {
        require(from in siblings.indices && to in siblings.indices) { "index out of range: $from -> $to of ${siblings.size}" }
        val moved = siblings.toMutableList()
        moved.add(to, moved.removeAt(from))
        return moved.mapIndexed { i, c -> c.copy(sortOrder = i) }
    }

    /** 管理页的顺序：一级分类按排序号（再按 id），每个一级后面跟它的二级分类。含隐藏的。 */
    fun ordered(all: List<CategoryNode>, type: EntryType): List<CategoryNode> {
        val order = compareBy<CategoryNode>({ it.sortOrder }, { it.id })
        val ofType = all.filter { it.type == type }
        val children = ofType.filter { it.parentId != null }.groupBy { it.parentId }
        return ofType.filter { it.parentId == null }.sortedWith(order).flatMap { p ->
            listOf(p) + children[p.id].orEmpty().sortedWith(order)
        }
    }

    /**
     * 记新账时能选的分类：顺序同 [ordered]，去掉隐藏的分类和隐藏的一级分类下的二级分类。
     * [keepId] 是正在修改的内容原来用的分类：它和它的一级分类即使隐藏了也留着。
     */
    fun pickerList(all: List<CategoryNode>, type: EntryType, keepId: Long? = null): List<CategoryNode> {
        val hiddenParents = all.filter { it.parentId == null && it.hidden }.map { it.id }.toSet()
        val keptParent = all.firstOrNull { it.id == keepId }?.parentId
        return ordered(all, type).filter { (!it.hidden && it.parentId !in hiddenParents) || it.id == keepId || it.id == keptParent }
    }

    fun setHidden(all: List<CategoryNode>, id: Long, hidden: Boolean): List<CategoryNode> =
        all.map { if (it.id == id) it.copy(hidden = hidden) else it }
}
