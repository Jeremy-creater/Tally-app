package app.tally.data

import androidx.room.withTransaction
import app.tally.core.category.CategoryIcons
import app.tally.core.category.CategoryNameResult
import app.tally.core.category.CategoryNode
import app.tally.core.category.CategoryRules
import app.tally.core.category.DeleteCheck
import app.tally.core.category.RefuseReason
import app.tally.core.entry.EntryType
import app.tally.data.entity.CategoryEntity

/** 分类管理操作的结果：成功（分类 id），或者为什么没做。没做时数据库不变。 */
sealed interface CategoryResult {
    data class Ok(val id: Long) : CategoryResult
    data object Blank : CategoryResult
    data object TooLong : CategoryResult
    data object Duplicate : CategoryResult
    data object InUse : CategoryResult
    data object UsedByRecurring : CategoryResult
}

/**
 * 分类管理（新增、改名、隐藏、删除、排序）。规则都在 core 的 [CategoryRules]，这里只读写数据库。
 * 改名只改名字，id 不变，所以老账显示新名字；隐藏只影响记新账时能不能选，统计照样算。
 */
class CategoryRepository(private val db: TallyDatabase) {
    private val dao get() = db.categoryDao()

    suspend fun all(): List<CategoryNode> = dao.getAll().map { it.toNode() }

    /** 管理页用：一级后面跟它的二级，含隐藏的。 */
    suspend fun manageList(type: EntryType): List<CategoryNode> = CategoryRules.ordered(all(), type)

    /** 记新账时能选的分类。 */
    suspend fun pickerList(type: EntryType): List<CategoryNode> = CategoryRules.pickerList(all(), type)

    /** 新增分类，排在同一级的最后。[parentId] 不为空时类型和图标跟上级走；一级用 🏷️（不按名字猜，PRD F4-1）。 */
    suspend fun add(type: EntryType, parentId: Long?, raw: String): CategoryResult = db.withTransaction {
        val all = all()
        val actualType = parentId?.let { pid -> all.single { it.id == pid }.also { require(it.parentId == null) { "not a parent: $pid" } }.type } ?: type
        when (val r = CategoryRules.validateName(raw, actualType, parentId, all)) {
            is CategoryNameResult.Ok -> {
                val last = all.filter { it.type == actualType && it.parentId == parentId }.maxOfOrNull { it.sortOrder } ?: -1
                val icon = all.firstOrNull { it.id == parentId }?.icon ?: CategoryIcons.FALLBACK
                CategoryResult.Ok(
                    dao.insert(CategoryEntity(parentId = parentId, type = actualType, name = r.name, sortOrder = last + 1, icon = icon)),
                )
            }
            else -> r.toFailure()
        }
    }

    suspend fun rename(id: Long, raw: String): CategoryResult = db.withTransaction {
        val all = all()
        val self = all.single { it.id == id }
        when (val r = CategoryRules.validateName(raw, self.type, self.parentId, all, selfId = id)) {
            is CategoryNameResult.Ok -> {
                dao.update(entity(id).copy(name = r.name))
                CategoryResult.Ok(id)
            }
            else -> r.toFailure()
        }
    }

    /** 换图标，只改这一个分类。[icon] 必须是内置可选的那一组，否则抛 [IllegalArgumentException]。 */
    suspend fun setIcon(id: Long, icon: String) = db.withTransaction {
        require(icon in CategoryIcons.picker) { "not a built-in icon: $icon" }
        dao.update(entity(id).copy(icon = icon))
    }

    suspend fun setHidden(id: Long, hidden: Boolean) = db.withTransaction {
        dao.update(entity(id).copy(hidden = hidden))
    }

    /**
     * 删除分类（一级连同它的二级），它们的预算由数据库跟着删。其中有一笔账就返回 [CategoryResult.InUse]，
     * 有周期账在用（暂停的也算）就返回 [CategoryResult.UsedByRecurring]。
     */
    suspend fun delete(id: Long): CategoryResult = db.withTransaction {
        val target = entity(id)
        val entries = db.entryDao()
        val childIds = if (target.parentId == null) dao.children(id).map { it.id } else emptyList()
        val check = CategoryRules.canDelete(
            ownUsage = entries.countInCategory(id),
            childUsages = childIds.map { entries.countInCategory(it) },
            recurringRules = (childIds + id).sumOf { dao.countRecurringRules(it) },
        )
        when (check) {
            DeleteCheck.Allowed -> {
                dao.delete(target)
                CategoryResult.Ok(id)
            }
            is DeleteCheck.Refused -> when (check.reason) {
                RefuseReason.InUse -> CategoryResult.InUse
                RefuseReason.UsedByRecurring -> CategoryResult.UsedByRecurring
            }
        }
    }

    /** 把分类挪到同一级里的第 [to] 个位置（从 0 数），同一级的排序号重新编成 0..n-1。 */
    suspend fun move(id: Long, to: Int) = db.withTransaction {
        val target = entity(id)
        val siblings = (if (target.parentId == null) dao.parents(target.type) else dao.children(target.parentId)).map { it.toNode() }
        val from = siblings.indexOfFirst { it.id == id }
        val byId = siblings.associate { it.id to it }
        for (node in CategoryRules.reorder(siblings, from, to)) {
            if (byId.getValue(node.id).sortOrder != node.sortOrder) dao.update(entity(node.id).copy(sortOrder = node.sortOrder))
        }
    }

    private suspend fun entity(id: Long): CategoryEntity =
        requireNotNull(dao.getById(id)) { "no category $id" }

    private fun CategoryNameResult.toFailure(): CategoryResult = when (this) {
        CategoryNameResult.Blank -> CategoryResult.Blank
        CategoryNameResult.TooLong -> CategoryResult.TooLong
        CategoryNameResult.Duplicate -> CategoryResult.Duplicate
        is CategoryNameResult.Ok -> error("not a failure")
    }
}

fun CategoryEntity.toNode(): CategoryNode = CategoryNode(id, parentId, type, name, sortOrder, hidden, icon)
