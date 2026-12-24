package app.tally.core.stats

import app.tally.core.category.DefaultCategories
import app.tally.core.entry.EntryType
import app.tally.core.entry.SeededCategories
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** 测试用的 F-DEC 固定账目（假数据，见测试矩阵），分类用默认分类，id 和建库顺序一致。 */
object FDec {
    val SHANGHAI: ZoneId = ZoneId.of("Asia/Shanghai")
    val UTC: ZoneId = ZoneId.of("UTC")
    val DEC: YearMonth = YearMonth.of(2026, 12)

    val seeded: SeededCategories = SeededCategories.build()

    /** 默认分类（含名字和显示顺序）。娱乐在 F-DEC 里是隐藏的，但统计不看隐藏。 */
    val categories: List<StatCategory> = buildList {
        var next = 1L
        for (type in EntryType.entries) {
            DefaultCategories.of(type).forEachIndexed { i, parent ->
                val pid = next++
                add(StatCategory(pid, null, parent.name, i))
                parent.children.forEachIndexed { j, child -> add(StatCategory(next++, pid, child, j)) }
            }
        }
    }

    fun id(name: String): Long = seeded.id(name)

    fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0, ms: Int = 0): Long =
        LocalDateTime.of(y, mo, d, h, mi, s, ms * 1_000_000).atZone(SHANGHAI).toInstant().toEpochMilli()

    private fun e(id: Long, type: EntryType, cat: String, cents: Long, at: Long, tags: Set<String> = emptySet()) =
        StatEntry(id, type, cents, id(cat), at, "", tags)

    val E1 = e(1, EntryType.EXPENSE, "三餐", 3000, 1_796_081_400_000)
    val E2 = e(2, EntryType.EXPENSE, "餐饮", 2500, at(2026, 12, 1, 12, 0))
    val E3 = e(3, EntryType.EXPENSE, "打车", 2550, at(2026, 12, 3, 9, 0), setOf("旅行"))
    val E4 = e(4, EntryType.EXPENSE, "房贷", 500000, at(2026, 12, 15, 10, 0))
    val E5 = e(5, EntryType.EXPENSE, "买菜做饭", 1999, at(2026, 12, 3, 18, 0), setOf("旅行", "日本"))
    val E6 = e(6, EntryType.INCOME, "工资", 1200000, at(2026, 12, 10, 9, 0))
    val E7 = e(7, EntryType.INCOME, "副业", 30001, 1_798_732_799_999)
    val E8 = e(8, EntryType.EXPENSE, "日用品", 100, 1_796_054_399_999)
    val E9 = e(9, EntryType.EXPENSE, "日用品", 777, 1_798_732_800_000)
    val E10 = e(10, EntryType.EXPENSE, "游戏", 4000, at(2026, 12, 20, 20, 0))

    val entries: List<StatEntry> = listOf(E1, E2, E3, E4, E5, E6, E7, E8, E9, E10)
}
