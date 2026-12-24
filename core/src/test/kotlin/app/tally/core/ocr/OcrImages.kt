package app.tally.core.ocr

import java.io.File
import javax.imageio.ImageIO

fun readImage(file: File): OcrImage {
    val image = requireNotNull(ImageIO.read(file)) { "读不出图片：${file.name}" }
    val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
    return OcrImage(image.width, image.height, pixels)
}

/** 测试的工作目录是 core/。 */
val modelDirectory = File("../app/src/main/assets/ocr")

fun testImage(name: String): OcrImage =
    readImage(File(requireNotNull(OcrImage::class.java.getResource("/ocr/$name")) { "缺测试图 $name" }.toURI()))
