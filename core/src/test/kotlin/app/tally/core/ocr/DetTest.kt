package app.tally.core.ocr

import io.kotest.property.Arb
import io.kotest.property.arbitrary.numericFloat
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DetTest {
    private class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private fun map(size: Int, vararg rects: Rect): FloatArray {
        val map = FloatArray(size * size)
        for (r in rects) for (y in r.top..r.bottom) for (x in r.left..r.right) map[y * size + x] = 0.95f
        return map
    }

    private fun Quad.contains(r: Rect) = left <= r.left && top <= r.top && right >= r.right && bottom >= r.bottom
    private fun Quad.touches(r: Rect) = left <= r.right && right >= r.left && top <= r.bottom && bottom >= r.top

    @Test
    fun twoSeparateBlobsGiveTwoBoxesEachAroundItsOwnBlob() {
        val first = Rect(8, 6, 40, 13)
        val second = Rect(10, 40, 50, 47)
        val boxes = DetPostProcess.boxes(map(64, first, second), 64, 64).sortedBy { it.top }
        assertEquals(2, boxes.size)
        assertTrue(boxes[0].contains(first) && !boxes[0].touches(second))
        assertTrue(boxes[1].contains(second) && !boxes[1].touches(first))
    }

    @Test
    fun blobOnTheCornerIsClippedToTheImage() {
        val corner = Rect(0, 0, 20, 7)
        val boxes = DetPostProcess.boxes(map(64, corner), 64, 64)
        assertEquals(1, boxes.size)
        assertTrue(boxes[0].contains(corner))
        assertTrue(boxes[0].left >= 0f && boxes[0].top >= 0f)
    }

    @Test
    fun specksAndEmptyMapsGiveNoBoxes() {
        assertEquals(emptyList<Quad>(), DetPostProcess.boxes(map(64, Rect(30, 30, 31, 31)), 64, 64))
        assertEquals(emptyList<Quad>(), DetPostProcess.boxes(FloatArray(64 * 64), 64, 64))
    }

    @Test
    fun resizedSidesAreMultiplesOf32AndBoxesMapBackInsideTheSource() {
        runBlocking {
            checkAll(500, Arb.int(32..4000), Arb.int(32..4000), Arb.numericFloat(0f, 1f), Arb.numericFloat(0f, 1f)) { w, h, fx, fy ->
                check(DetResize.of(w, h), fx, fy)
            }
            // 手机长截图的比例（约 1:2.2）。
            check(DetResize.of(1080, 2400), 0.73f, 0.91f)
        }
    }

    private fun check(plan: DetResize, fx: Float, fy: Float) {
        val w = plan.sourceWidth
        val h = plan.sourceHeight
        assertEquals("$plan", 0, plan.width % 32)
        assertEquals("$plan", 0, plan.height % 32)
        assertTrue("$plan", plan.width in 32..2016 && plan.height in 32..2016)
        // 结果是整数像素：允许误差是一个缩放后像素换算到原图的长度，但不小于取整本身的 0.5。
        val x = fx * plan.width
        val y = fy * plan.height
        val sx = plan.toSourceX(x)
        val sy = plan.toSourceY(y)
        assertTrue("$plan x=$x -> $sx", sx in 0..w && abs(sx - x * w / plan.width) <= maxOf(0.5f, w.toFloat() / plan.width))
        assertTrue("$plan y=$y -> $sy", sy in 0..h && abs(sy - y * h / plan.height) <= maxOf(0.5f, h.toFloat() / plan.height))
        assertEquals(w, plan.toSourceX(plan.width.toFloat()))
        assertEquals(h, plan.toSourceY(plan.height.toFloat()))
    }
}
