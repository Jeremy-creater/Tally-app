package app.tally.core.ocr

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 把检测模型（DB）给出的“每个像素是不是文字”的概率图变成文字框。
 * 步骤和常用参数照 PaddleOCR：二值化、2×2 膨胀、连通块、最小外接矩形、按面积向外扩。
 */
object DetPostProcess {
    private const val THRESHOLD = 0.3f
    private const val MIN_SCORE = 0.5f
    private const val EXPAND_RATIO = 1.6f
    private const val MIN_SIDE = 3f

    /** 最小外接矩形：方向 (ux, uy) 和沿该方向、垂直方向的范围。 */
    private class Frame(val ux: Float, val uy: Float, val u0: Float, val u1: Float, val v0: Float, val v1: Float) {
        val width get() = u1 - u0
        val height get() = v1 - v0
        fun point(u: Float, v: Float) = Point(u * ux - v * uy, u * uy + v * ux)
        fun contains(x: Int, y: Int): Boolean {
            val u = x * ux + y * uy
            val v = y * ux - x * uy
            return u >= u0 - 0.5f && u <= u1 + 0.5f && v >= v0 - 0.5f && v <= v1 + 0.5f
        }
    }

    fun boxes(probability: FloatArray, width: Int, height: Int): List<Quad> {
        require(probability.size == width * height) { "概率图大小和宽高对不上" }
        val mask = BooleanArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            if (probability[y * width + x] <= THRESHOLD) continue
            for (dy in 0..1) for (dx in 0..1) {
                if (x + dx < width && y + dy < height) mask[(y + dy) * width + x + dx] = true
            }
        }
        val result = mutableListOf<Quad>()
        val stack = IntArray(width * height)
        for (start in mask.indices) {
            if (!mask[start]) continue
            mask[start] = false
            stack[0] = start
            var size = 1
            // 每一行最左和最右的像素就足够确定外轮廓。
            val rows = HashMap<Int, IntArray>()
            while (size > 0) {
                val index = stack[--size]
                val x = index % width
                val y = index / width
                val row = rows.getOrPut(y) { intArrayOf(x, x) }
                row[0] = min(row[0], x)
                row[1] = max(row[1], x)
                for (ny in max(0, y - 1)..min(height - 1, y + 1)) for (nx in max(0, x - 1)..min(width - 1, x + 1)) {
                    val next = ny * width + nx
                    if (mask[next]) {
                        mask[next] = false
                        stack[size++] = next
                    }
                }
            }
            val outline = rows.flatMap { (y, xs) -> listOf(Point(xs[0].toFloat(), y.toFloat()), Point(xs[1].toFloat(), y.toFloat())) }
            toBox(probability, width, height, outline)?.let(result::add)
        }
        return result
    }

    private fun toBox(probability: FloatArray, width: Int, height: Int, outline: List<Point>): Quad? {
        val frame = minAreaFrame(convexHull(outline)) ?: return null
        if (min(frame.width, frame.height) < MIN_SIDE) return null
        if (score(probability, width, height, frame) < MIN_SCORE) return null
        val grow = frame.width * frame.height * EXPAND_RATIO / (2 * (frame.width + frame.height))
        if (min(frame.width, frame.height) + 2 * grow < MIN_SIDE + 2) return null
        val corners = listOf(
            frame.point(frame.u0 - grow, frame.v0 - grow),
            frame.point(frame.u1 + grow, frame.v0 - grow),
            frame.point(frame.u1 + grow, frame.v1 + grow),
            frame.point(frame.u0 - grow, frame.v1 + grow),
        ).map {
            Point(
                it.x.roundToInt().coerceIn(0, width).toFloat(),
                it.y.roundToInt().coerceIn(0, height).toFloat(),
            )
        }
        val byX = corners.sortedBy { it.x }
        val (topLeft, bottomLeft) = byX.take(2).sortedBy { it.y }
        val (topRight, bottomRight) = byX.drop(2).sortedBy { it.y }
        if (distance(topLeft, topRight) <= MIN_SIDE || distance(topLeft, bottomLeft) <= MIN_SIDE) return null
        return Quad(topLeft, topRight, bottomRight, bottomLeft)
    }

    private fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)

    private fun score(probability: FloatArray, width: Int, height: Int, frame: Frame): Float {
        val corners = listOf(
            frame.point(frame.u0, frame.v0), frame.point(frame.u1, frame.v0),
            frame.point(frame.u1, frame.v1), frame.point(frame.u0, frame.v1),
        )
        var sum = 0.0
        var count = 0
        val top = max(0, floor(corners.minOf { it.y }).toInt())
        val bottom = min(height - 1, ceil(corners.maxOf { it.y }).toInt())
        val left = max(0, floor(corners.minOf { it.x }).toInt())
        val right = min(width - 1, ceil(corners.maxOf { it.x }).toInt())
        for (y in top..bottom) for (x in left..right) {
            if (frame.contains(x, y)) {
                sum += probability[y * width + x]
                count++
            }
        }
        return if (count == 0) 0f else (sum / count).toFloat()
    }

    private fun convexHull(points: List<Point>): List<Point> {
        val sorted = points.distinct().sortedWith(compareBy<Point> { it.x }.thenBy { it.y })
        if (sorted.size < 3) return sorted
        fun half(input: List<Point>): List<Point> {
            val hull = mutableListOf<Point>()
            for (p in input) {
                while (hull.size >= 2 && cross(hull[hull.size - 2], hull.last(), p) <= 0) hull.removeAt(hull.lastIndex)
                hull += p
            }
            return hull.dropLast(1)
        }
        return half(sorted) + half(sorted.asReversed())
    }

    private fun cross(o: Point, a: Point, b: Point) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    /** 最小外接矩形一定有一条边贴着凸包的边：逐条试。方向收到 ±45° 内，u 轴总是“横向”。 */
    private fun minAreaFrame(hull: List<Point>): Frame? {
        var best: Frame? = null
        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            val length = distance(a, b)
            if (length == 0f) continue
            var ux = (b.x - a.x) / length
            var uy = (b.y - a.y) / length
            if (abs(uy) > abs(ux)) ux = uy.also { uy = -ux }
            if (ux < 0) {
                ux = -ux
                uy = -uy
            }
            val us = hull.map { it.x * ux + it.y * uy }
            val vs = hull.map { it.y * ux - it.x * uy }
            val frame = Frame(ux, uy, us.min(), us.max(), vs.min(), vs.max())
            if (best == null || frame.width * frame.height < best.width * best.height) best = frame
        }
        return best
    }
}
