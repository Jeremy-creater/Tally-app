package app.tally.core.stats

import app.tally.core.entry.EntryType

/** 一个标签下的支出、收入合计和它的账（新的在前）。一笔账有几个标签就在几个标签下都算。 */
data class TagSummary(val expenseCents: Long, val incomeCents: Long, val entries: List<StatEntry>) {
    companion object {
        fun of(entries: List<StatEntry>, tag: String): TagSummary {
            val tagged = entries.filter { tag in it.tags }.sortedWith(NEWEST_FIRST)
            return TagSummary(tagged.sumOf(EntryType.EXPENSE), tagged.sumOf(EntryType.INCOME), tagged)
        }
    }
}
