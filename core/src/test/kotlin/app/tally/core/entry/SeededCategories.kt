package app.tally.core.entry

import app.tally.core.category.DefaultCategories

/**
 * 测试用：默认分类，id 按建库时写入的顺序从 1 开始编（先支出：一级后跟它的二级；再收入）。
 * 和 app 的 DatabaseSeeder 顺序一致，所以 12 = 交通，56 = 工资。
 */
class SeededCategories(val list: List<CategoryRef>, private val names: List<Pair<String, Long>>) {
    fun id(name: String): Long = names.filter { it.first == name }.single().second

    fun ref(name: String): CategoryRef = list.single { it.id == id(name) }

    /** 把这些分类设成隐藏。 */
    fun hiding(vararg names: String): SeededCategories {
        val ids = names.map(::id).toSet()
        return SeededCategories(list.map { if (it.id in ids) it.copy(hidden = true) else it }, this.names)
    }

    /** 去掉这些分类（模拟已删除）。 */
    fun without(vararg names: String): SeededCategories {
        val ids = names.map(::id).toSet()
        return SeededCategories(list.filter { it.id !in ids }, this.names)
    }

    /** 能选的分类（自己和上级都没隐藏）。 */
    fun visible(type: EntryType): List<CategoryRef> = list.filter { c ->
        c.type == type && !c.hidden && (c.parentId == null || list.single { it.id == c.parentId }.hidden.not())
    }

    companion object {
        fun build(): SeededCategories {
            val refs = mutableListOf<CategoryRef>()
            val names = mutableListOf<Pair<String, Long>>()
            var next = 1L
            for (type in EntryType.entries) {
                for (parent in DefaultCategories.of(type)) {
                    val pid = next++
                    refs += CategoryRef(pid, null, type)
                    names += parent.name to pid
                    for (child in parent.children) {
                        val cid = next++
                        refs += CategoryRef(cid, pid, type)
                        names += child to cid
                    }
                }
            }
            return SeededCategories(refs, names)
        }
    }
}
