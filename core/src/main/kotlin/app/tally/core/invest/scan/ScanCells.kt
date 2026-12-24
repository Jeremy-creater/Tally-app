package app.tally.core.invest.scan

import app.tally.core.ocr.TextLine
import kotlin.math.abs
import kotlin.math.min

/** 认出的一行字，全角标点和数字已经转成半角。 */
internal class Cell(line: TextLine) {
    val left = line.left
    val top = line.top
    val right = line.right
    val bottom = line.bottom
    val height = (bottom - top).coerceAtLeast(1)

    /** 中线高度的两倍（全用整数算）。 */
    val y = top + bottom

    val text: String = halfWidth(line.text).trim()

    /** 去掉所有空白和末尾冒号，用来认标签。 */
    val label: String = text.filterNot { it.isWhitespace() }.removeSuffix(":")

    fun sameRow(other: Cell): Boolean = within(abs(y - other.y), SAME_ROW, min(height, other.height))

    private companion object {
        const val SAME_ROW = 6

        fun halfWidth(text: String): String = buildString {
            for (c in text) append(
                when (c) {
                    in '！'..'～' -> c - 0xFEE0
                    '　' -> ' '
                    else -> c
                },
            )
        }
    }
}

/** 两条中线的距离（[gap] 是 [Cell.y] 之差，即实际距离的两倍）不超过 [tenths] / 10 个行高 [height]。 */
internal fun within(gap: Int, tenths: Int, height: Int): Boolean = gap * 5 <= tenths * height

/** 一页上所有的字，按从上到下、从左到右排好（结果和识别引擎给出的顺序无关）。 */
internal class Page(lines: List<TextLine>) {
    val cells: List<Cell> = lines.map(::Cell).sortedWith(compareBy<Cell> { it.y }.thenBy { it.left }.thenBy { it.text })

    fun labelled(vararg labels: String): List<Cell> = cells.filter { it.label in labels }

    fun has(vararg labels: String): Boolean = cells.any { it.label in labels }

    /** 同一行里在它右边的框，从左到右。 */
    fun rightOf(cell: Cell): List<Cell> =
        cells.filter { it !== cell && it.sameRow(cell) && it.left >= cell.right - cell.height / 2 }.sortedBy { it.left }

    /** 左右排版：[labels] 里任一标签右边紧挨着的值。 */
    fun valueOf(vararg labels: String): Cell? = labelled(*labels).firstNotNullOfOrNull { rightOf(it).firstOrNull() }
}

internal fun medianHeight(cells: List<Cell>): Int =
    if (cells.isEmpty()) 0 else cells.map { it.height }.sorted()[cells.size / 2]

/** 这一笔用到的所有框合起来的范围。 */
internal fun rectOf(cells: List<Cell?>): ScanRect {
    val used = cells.filterNotNull()
    if (used.isEmpty()) return ScanRect(0, 0, 0, 0)
    return ScanRect(used.minOf { it.left }, used.minOf { it.top }, used.maxOf { it.right }, used.maxOf { it.bottom })
}
