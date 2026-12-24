package app.tally.core.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PixelsTest {
    @Test
    fun `a tall text box is cropped and turned counterclockwise`() {
        val image = OcrImage(2, 4, IntArray(8) { it + 1 })
        val quad = Quad(Point(0f, 0f), Point(2f, 0f), Point(2f, 4f), Point(0f, 4f))
        val out = Pixels.crop(image, quad)
        assertEquals(4 to 2, out.width to out.height)
        // 原图按行是 12 / 34 / 56 / 78；逆时针转 90 度后，右边一列在上面。
        assertArrayEquals(intArrayOf(2, 4, 6, 8, 1, 3, 5, 7), out.argb)
    }
}
