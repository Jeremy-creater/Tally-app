package app.tally.core.category

import app.tally.core.entry.EntryType

/**
 * 分类圆形标记的颜色（PRD F3-7）：只按它的一级分类的 id 定，所以改名、调顺序、隐藏、恢复备份都不变色。
 * 圆里的图标是分类自己的，见 [CategoryIcons]。
 */
object CategoryBadges {
    const val COLOR_COUNT = 11

    /** 默认支出一级分类建库时拿到的 id → 第几种颜色，保证这 11 个颜色各不相同。 */
    private val defaultColors: Map<Long, Int> = buildMap {
        var next = 1L
        DefaultCategories.of(EntryType.EXPENSE).forEachIndexed { i, parent ->
            put(next, i % COLOR_COUNT)
            next += 1 + parent.children.size
        }
    }

    /** [topId] 是一级分类的 id；返回 0 until [COLOR_COUNT]。 */
    fun colorIndex(topId: Long): Int = defaultColors[topId] ?: Math.floorMod(topId, COLOR_COUNT.toLong()).toInt()
}
