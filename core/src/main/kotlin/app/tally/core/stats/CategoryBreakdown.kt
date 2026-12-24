package app.tally.core.stats

import app.tally.core.entry.EntryType
import java.time.YearMonth
import java.time.ZoneId

/** 一行分类占比。basisPoints 是万分比（10000 = 100%）。unsplit 为 true 表示“未细分”（记在一级分类本身上的账）。 */
data class CategoryShare(
    val categoryId: Long,
    val name: String,
    val cents: Long,
    val basisPoints: Int,
    val unsplit: Boolean = false,
)

/** 一个一级分类的占比，加上它下面各二级分类（含“未细分”）相对于它的占比。 */
data class ParentShare(val parent: CategoryShare, val children: List<CategoryShare>)

/**
 * 按分类拆分（隐藏的分类照样算）。[of] 是当月支出；报表用 [ofEntries] 对任意一组账拆分。
 * 一级分类按金额从大到小，金额相同按显示顺序、再按 id。二级分类同理；“未细分”和同金额的二级分类相比排在后面。
 * 金额为 0 的分类不出现。
 */
object CategoryBreakdown {
    const val UNSPLIT_NAME = "未细分"

    fun of(entries: List<StatEntry>, categories: List<StatCategory>, month: YearMonth, zone: ZoneId): List<ParentShare> {
        val range = MonthRange.of(month, zone)
        return ofEntries(entries.filter { it.type == EntryType.EXPENSE && it.occurredAt in range }, categories)
    }

    /** 给进来的账全部拆分；时间和类型由调用的一方先筛好。 */
    fun ofEntries(entries: List<StatEntry>, categories: List<StatCategory>): List<ParentShare> {
        val byId = categories.associateBy { it.id }
        // 每笔账归到 (一级分类, 直接所属分类) 下
        val byParent = entries.groupBy { byId.getValue(it.categoryId).parentId ?: it.categoryId }

        val parents = byParent.map { (pid, list) -> Row(byId.getValue(pid), list.sumOf { it.cnyCents }, unsplit = false) }.ranked()
        val parentBp = BasisPoints.split(parents.map { it.cents })
        return parents.mapIndexed { i, p ->
            val children = byParent.getValue(p.category.id)
                .groupBy { it.categoryId }
                .map { (cid, list) -> Row(byId.getValue(cid), list.sumOf { it.cnyCents }, unsplit = cid == p.category.id) }
                .ranked()
            val childBp = BasisPoints.split(children.map { it.cents })
            ParentShare(p.share(parentBp[i]), children.mapIndexed { j, c -> c.share(childBp[j]) })
        }
    }

    private class Row(val category: StatCategory, val cents: Long, val unsplit: Boolean) {
        fun share(bp: Int) = CategoryShare(category.id, if (unsplit) UNSPLIT_NAME else category.name, cents, bp, unsplit)
    }

    private fun List<Row>.ranked(): List<Row> = filter { it.cents > 0 }.sortedWith(
        compareByDescending<Row> { it.cents }
            .thenBy { it.unsplit }
            .thenBy { it.category.sortOrder }
            .thenBy { it.category.id },
    )
}

object BasisPoints {
    const val WHOLE = 10_000

    /**
     * 把金额按占比分成万分比，合计正好 10000（[whole] 传 100 就是整数百分比；最大余数法）：先向下取整，剩下的点数按余数从大到小分，
     * 余数相同时给排在前面的。金额不能为负；空列表返回空列表，总额为 0 时每项都是 0。不用浮点数。
     */
    fun split(amounts: List<Long>, whole: Int = WHOLE): List<Int> {
        if (amounts.isEmpty()) return emptyList()
        val total = amounts.sum()
        if (total == 0L) return amounts.map { 0 }
        val scaled = amounts.map { Math.multiplyExact(it, whole.toLong()) }
        val floors = scaled.map { (it / total).toInt() }.toMutableList()
        val left = whole - floors.sum()
        amounts.indices
            .sortedWith(compareByDescending<Int> { scaled[it] % total }.thenBy { it })
            .take(left)
            .forEach { floors[it]++ }
        return floors
    }
}
