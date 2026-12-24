package app.tally.core.stats

/** 按备注搜账：备注里任意位置包含搜索词就算（不分大小写），新的在前。空白搜索词不返回任何账。 */
object NoteSearch {
    fun search(entries: List<StatEntry>, query: String): List<StatEntry> {
        if (query.isBlank()) return emptyList()
        return entries.filter { it.note.contains(query, ignoreCase = true) }.sortedWith(NEWEST_FIRST)
    }
}
