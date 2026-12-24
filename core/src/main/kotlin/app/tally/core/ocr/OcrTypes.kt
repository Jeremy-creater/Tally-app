package app.tally.core.ocr

/** 一张图片：ARGB 像素按行排列。 */
class OcrImage(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width > 0 && height > 0 && argb.size == width * height) { "图片尺寸和像素数对不上" }
    }
}

/** 认出的一行字和它在原图上的外框。 */
data class TextLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val score: Float)

data class Point(val x: Float, val y: Float)

/** 一个文字框的四角：左上、右上、右下、左下（文字略有倾斜时不是正矩形）。 */
data class Quad(val topLeft: Point, val topRight: Point, val bottomRight: Point, val bottomLeft: Point) {
    val points: List<Point> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)
    val left: Float get() = points.minOf { it.x }
    val top: Float get() = points.minOf { it.y }
    val right: Float get() = points.maxOf { it.x }
    val bottom: Float get() = points.maxOf { it.y }
}
