package app.tally.ui.invest

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.File
import kotlin.math.roundToInt

/** 拍的照片放在缓存目录下的这个子目录里（FileProvider 只开放这一个，见 res/xml/scan_paths.xml）。 */
const val SCAN_CACHE_DIR = "scan"

/** 解码后长边的上限。 */
const val SCAN_MAX_SIDE = 4096

fun scanCacheDir(context: Context): File = File(context.cacheDir, SCAN_CACHE_DIR)

/** 删掉拍照缓存里除 [keep] 以外的文件（上次没删完的）。 */
fun clearScanCache(dir: File, keep: Set<String>) {
    dir.listFiles().orEmpty().filter { it.name !in keep }.forEach { it.delete() }
}

/** 长边超过 [SCAN_MAX_SIDE] 时等比缩小。 */
fun scanSize(width: Int, height: Int): Pair<Int, Int> {
    val long = maxOf(width, height)
    if (long <= SCAN_MAX_SIDE) return width to height
    val scale = SCAN_MAX_SIDE.toDouble() / long
    fun scaled(side: Int) = (side * scale).roundToInt().coerceAtLeast(1)
    return scaled(width) to scaled(height)
}

/** 读一张图：按照片里记的方向转正，限制尺寸，像素可读。读不出来就抛异常。 */
fun decodeScanImage(resolver: ContentResolver, uri: Uri): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (width, height) = scanSize(info.size.width, info.size.height)
        decoder.setTargetSize(width, height)
    }
