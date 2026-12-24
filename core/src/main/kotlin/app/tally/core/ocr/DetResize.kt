package app.tally.core.ocr

import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/** 检测模型的输入尺寸，以及从这个尺寸换算回原图坐标。 */
data class DetResize(val sourceWidth: Int, val sourceHeight: Int, val width: Int, val height: Int) {
    fun toSourceX(x: Float): Int = (x * sourceWidth / width).roundToInt().coerceIn(0, sourceWidth)

    fun toSourceY(y: Float): Int = (y * sourceHeight / height).roundToInt().coerceIn(0, sourceHeight)

    companion object {
        private const val MAX_SIDE = 2000.0
        private const val MIN_SIDE = 736.0
        private const val STEP = 32

        /** 长边不超过 2000；短边不到 736 的放大（长边仍受限）；两边取 32 的整数倍。 */
        fun of(sourceWidth: Int, sourceHeight: Int): DetResize {
            val long = max(sourceWidth, sourceHeight)
            val short = min(sourceWidth, sourceHeight)
            var scale = min(1.0, MAX_SIDE / long)
            if (short * scale < MIN_SIDE) scale = min(MIN_SIDE / short, MAX_SIDE / long)
            fun side(value: Int) = max(1, round(value * scale / STEP).toInt()) * STEP
            return DetResize(sourceWidth, sourceHeight, side(sourceWidth), side(sourceHeight))
        }
    }
}
