package app.tally.core.invest

/** 持仓表头能排序的四个依据（PRD F15-4）：名称/市值→市值，盈亏→收益率，持仓→数量，成本/现价→摊薄成本价。 */
enum class HoldingSortKey { MARKET_VALUE, RETURN_RATE, QUANTITY, COST_PRICE }

enum class SortDirection { DESC, ASC }

/** 当前排序：哪一列、哪个方向。没有排序（录入顺序）用 null 表示。 */
data class HoldingSortState(val key: HoldingSortKey, val direction: SortDirection)

/**
 * 持仓表头排序（F15-4），纯逻辑。点一次表头从大到小，再点从小到大，第三次回到录入顺序；
 * 换点别的列从那一列的“从大到小”开始。值未知（没有价格）的永远排最后，升降序都一样；键相同的保持传入顺序。
 */
object HoldingSort {
    fun next(current: HoldingSortState?, tapped: HoldingSortKey): HoldingSortState? = when {
        current == null || current.key != tapped -> HoldingSortState(tapped, SortDirection.DESC)
        current.direction == SortDirection.DESC -> HoldingSortState(tapped, SortDirection.ASC)
        else -> null
    }

    /** [value] 给出某一行在某个依据下的值，未知给 null。[state] 为 null 原样返回（录入顺序）。 */
    fun <T> sort(items: List<T>, state: HoldingSortState?, value: (T, HoldingSortKey) -> Long?): List<T> {
        if (state == null) return items
        val known = ArrayList<Pair<T, Long>>()
        val unknown = ArrayList<T>()
        for (item in items) {
            val v = value(item, state.key)
            if (v == null) unknown += item else known += item to v
        }
        // sortedWith 是稳定排序：键相同的保持传入顺序
        val ordered = when (state.direction) {
            SortDirection.DESC -> known.sortedWith(compareByDescending { it.second })
            SortDirection.ASC -> known.sortedWith(compareBy { it.second })
        }
        return ordered.map { it.first } + unknown
    }
}
