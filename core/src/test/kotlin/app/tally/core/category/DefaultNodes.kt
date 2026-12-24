package app.tally.core.category

import app.tally.core.entry.EntryType

/**
 * 测试用：默认分类做成 [CategoryNode]，id 和建库顺序一致（同 SeededCategories：12 = 交通，56 = 工资）。
 */
object DefaultNodes {
    fun build(): List<CategoryNode> = buildList {
        var next = 1L
        for (type in EntryType.entries) {
            DefaultCategories.of(type).forEachIndexed { i, parent ->
                val pid = next++
                add(CategoryNode(pid, null, type, parent.name, i))
                parent.children.forEachIndexed { j, child -> add(CategoryNode(next++, pid, type, child, j)) }
            }
        }
    }

    fun List<CategoryNode>.named(name: String, type: EntryType = EntryType.EXPENSE): CategoryNode =
        single { it.name == name && it.type == type && (it.parentId == null || name != "其他") }
}
