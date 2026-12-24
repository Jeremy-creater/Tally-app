package app.tally.core.stats

import app.tally.core.entry.EntryType

/** 统计用的一笔账：id、类型、人民币金额（分）、分类、发生时间（毫秒）、备注、标签。 */
data class StatEntry(
    val id: Long,
    val type: EntryType,
    val cnyCents: Long,
    val categoryId: Long,
    val occurredAt: Long,
    val note: String = "",
    val tags: Set<String> = emptySet(),
)

/** 统计用的分类：名字和显示顺序。parentId 为空是一级分类。隐藏的分类照样统计。 */
data class StatCategory(
    val id: Long,
    val parentId: Long?,
    val name: String,
    val sortOrder: Int,
)

/** 统计里统一的先后顺序：时间新的在前，同一时刻 id 大的在前。 */
internal val NEWEST_FIRST: Comparator<StatEntry> =
    compareByDescending<StatEntry> { it.occurredAt }.thenByDescending { it.id }

internal fun List<StatEntry>.sumOf(type: EntryType): Long =
    filter { it.type == type }.sumOf { it.cnyCents }
