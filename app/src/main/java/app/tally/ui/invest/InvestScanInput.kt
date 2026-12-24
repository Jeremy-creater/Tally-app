package app.tally.ui.invest

import android.content.res.AssetManager
import android.graphics.Bitmap
import app.tally.core.ocr.OcrEngine
import app.tally.core.ocr.OcrImage
import app.tally.core.ocr.TextLine

/**
 * 要识别的一张图。[load] 在后台线程调用；读不出来就抛异常（这一张算读取失败，不影响别的图）。
 * 给出的图要是正的（按 EXIF 转好）、尺寸已限制、能读像素（不能是硬件位图）。
 */
fun interface ScanImage {
    fun load(): Bitmap
}

/** 认一批图时用的识别器；认完这一批就关掉。都在后台线程上调用。 */
interface ScanRecognizer : AutoCloseable {
    fun recognize(image: OcrImage): List<TextLine>

    override fun close() {}
}

/** 打开一个识别器（加载模型）。测试里换成固定输出的假实现。 */
typealias ScanEngine = () -> ScanRecognizer

/** 用安装包里的模型（assets/ocr）。 */
fun assetScanEngine(assets: AssetManager): ScanEngine = {
    fun bytes(name: String) = assets.open("ocr/$name").use { it.readBytes() }
    val engine = OcrEngine.load(
        bytes(OcrEngine.DET_MODEL),
        bytes(OcrEngine.REC_MODEL),
        OcrEngine.parseDictionary(bytes(OcrEngine.DICTIONARY).decodeToString()),
    )
    object : ScanRecognizer {
        override fun recognize(image: OcrImage) = engine.recognize(image)

        override fun close() = engine.close()
    }
}
