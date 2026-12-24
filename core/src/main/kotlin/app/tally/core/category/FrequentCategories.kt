package app.tally.core.category

import app.tally.core.entry.EntryType
import app.tally.core.stats.StatEntry

/** 首页常用分类（PRD F1-3）。 */
object FrequentCategories {
    const val COUNT = 6
    private const val WINDOW_MILLIS = 90L * 24 * 60 * 60 * 1000

    /** “近 90 天”从什么时候算起（含）。 */
    fun since(now: Long): Long = now - WINDOW_MILLIS

    /**
     * 最多 [COUNT] 个没隐藏的一级支出分类：近 90 天（到 [now] 为止）记得多的在前，二级分类的账算到一级上；
     * 次数一样（包括没记过的，用来补足）按分类的排序号。
     */
    fun of(entries: List<StatEntry>, categories: List<CategoryNode>, now: Long): List<CategoryNode> {
        val parentOf = categories.associate { it.id to (it.parentId ?: it.id) }
        val uses = entries
            .filter { it.type == EntryType.EXPENSE && it.occurredAt in since(now)..now }
            .groupingBy { parentOf[it.categoryId] }
            .eachCount()
        return categories
            .filter { it.parentId == null && it.type == EntryType.EXPENSE && !it.hidden }
            .sortedWith(compareByDescending<CategoryNode> { uses[it.id] ?: 0 }.thenBy { it.sortOrder }.thenBy { it.id })
            .take(COUNT)
    }
}
