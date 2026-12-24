package app.tally.core.ocr

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 缩放、裁剪、转成模型输入。不用 OpenCV；插值方式和它一致。 */
internal object Pixels {
    /** 双线性缩放。 */
    fun resize(image: OcrImage, width: Int, height: Int): OcrImage {
        if (width == image.width && height == image.height) return image
        val out = IntArray(width * height)
        val scaleX = image.width.toFloat() / width
        val scaleY = image.height.toFloat() / height
        for (y in 0 until height) {
            val sy = ((y + 0.5f) * scaleY - 0.5f).coerceIn(0f, image.height - 1f)
            val y0 = sy.toInt()
            val y1 = min(y0 + 1, image.height - 1)
            val fy = sy - y0
            for (x in 0 until width) {
                val sx = ((x + 0.5f) * scaleX - 0.5f).coerceIn(0f, image.width - 1f)
                val x0 = sx.toInt()
                val x1 = min(x0 + 1, image.width - 1)
                val fx = sx - x0
                val a = image.argb[y0 * image.width + x0]
                val b = image.argb[y0 * image.width + x1]
                val c = image.argb[y1 * image.width + x0]
                val d = image.argb[y1 * image.width + x1]
                var pixel = 0
                for (shift in 0..16 step 8) {
                    val top = (a shr shift and 0xFF) * (1 - fx) + (b shr shift and 0xFF) * fx
                    val bottom = (c shr shift and 0xFF) * (1 - fx) + (d shr shift and 0xFF) * fx
                    pixel = pixel or ((top * (1 - fy) + bottom * fy).roundToInt() shl shift)
                }
                out[y * width + x] = pixel
            }
        }
        return OcrImage(width, height, out)
    }

    /** 把（可能略斜的）文字框拉正裁出来，双三次插值；竖着的框转成横的。 */
    fun crop(image: OcrImage, quad: Quad): OcrImage {
        fun length(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
        val width = max(1, max(length(quad.topLeft, quad.topRight), length(quad.bottomLeft, quad.bottomRight)).toInt())
        val height = max(1, max(length(quad.topLeft, quad.bottomLeft), length(quad.topRight, quad.bottomRight)).toInt())
        val ax = (quad.topRight.x - quad.topLeft.x) / width
        val ay = (quad.topRight.y - quad.topLeft.y) / width
        val bx = (quad.bottomLeft.x - quad.topLeft.x) / height
        val by = (quad.bottomLeft.y - quad.topLeft.y) / height
        val out = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            out[y * width + x] = bicubic(image, quad.topLeft.x + ax * x + bx * y, quad.topLeft.y + ay * x + by * y)
        }
        if (height.toFloat() / width < 1.5f) return OcrImage(width, height, out)
        // 逆时针转 90 度。
        val turned = IntArray(width * height)
        for (y in 0 until width) for (x in 0 until height) turned[y * height + x] = out[x * width + (width - 1 - y)]
        return OcrImage(height, width, turned)
    }

    private fun weight(distance: Float): Float {
        val a = -0.75f
        val d = abs(distance)
        return when {
            d <= 1 -> ((a + 2) * d - (a + 3)) * d * d + 1
            d < 2 -> ((a * d - 5 * a) * d + 8 * a) * d - 4 * a
            else -> 0f
        }
    }

    private fun bicubic(image: OcrImage, x: Float, y: Float): Int {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        var red = 0f
        var green = 0f
        var blue = 0f
        for (j in -1..2) {
            val wy = weight(y - (y0 + j))
            val row = (y0 + j).coerceIn(0, image.height - 1) * image.width
            for (i in -1..2) {
                val w = wy * weight(x - (x0 + i))
                val pixel = image.argb[row + (x0 + i).coerceIn(0, image.width - 1)]
                red += w * (pixel shr 16 and 0xFF)
                green += w * (pixel shr 8 and 0xFF)
                blue += w * (pixel and 0xFF)
            }
        }
        fun channel(value: Float) = value.roundToInt().coerceIn(0, 255)
        return (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }

    /**
     * 把图写进模型输入（通道在前，蓝、绿、红顺序，数值 -1..1）。
     * [planeWidth] 比图宽时右边留 0。
     */
    fun write(image: OcrImage, target: FloatArray, offset: Int, planeWidth: Int) {
        val plane = planeWidth * image.height
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val pixel = image.argb[y * image.width + x]
            val at = offset + y * planeWidth + x
            target[at] = (pixel and 0xFF) / 127.5f - 1
            target[at + plane] = (pixel shr 8 and 0xFF) / 127.5f - 1
            target[at + 2 * plane] = (pixel shr 16 and 0xFF) / 127.5f - 1
        }
    }

    /** 识别模型要求高 48；这张图按比例缩放后的宽。 */
    fun recognitionWidth(image: OcrImage, height: Int, maxWidth: Int): Int =
        min(maxWidth, ceil(height * image.width.toFloat() / image.height).toInt())
}
