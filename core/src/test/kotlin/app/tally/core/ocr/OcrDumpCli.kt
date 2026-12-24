package app.tally.core.ocr

import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** 手动核对用：见 core/build.gradle.kts 的 ocrDump 任务。参数：模型目录、图片目录、[输出文件]。 */
object OcrDumpCli {
    @JvmStatic
    fun main(args: Array<String>) {
        val (models, images) = args
        val files = File(images).listFiles { f -> f.extension.lowercase() in setOf("png", "jpg", "jpeg") }
            ?.sortedBy { it.name }.orEmpty()
        require(files.isNotEmpty()) { "目录里没有图片：$images" }
        val report = StringBuilder()
        OcrEngine.fromDirectory(File(models)).use { engine ->
            for (file in files) {
                val image = upright(file)
                val start = System.nanoTime()
                val lines = engine.recognize(image)
                println("${file.name}: ${lines.size} 行，${(System.nanoTime() - start) / 1_000_000} ms")
                report.appendLine("== ${file.name}")
                for (l in lines) report.appendLine("${l.left},${l.top},${l.right},${l.bottom}\t${l.text}")
            }
        }
        val out = args.getOrNull(2)
        if (out == null) print(report) else File(out).writeText(report.toString())
    }

    /** ImageIO 不看 EXIF 方向，拍的照片要自己转正。 */
    private fun upright(file: File): OcrImage {
        val source = requireNotNull(ImageIO.read(file)) { "读不出图片：${file.name}" }
        val w = source.width.toDouble()
        val h = source.height.toDouble()
        val turn = when (orientation(file.readBytes())) {
            3 -> AffineTransform(-1.0, 0.0, 0.0, -1.0, w, h)
            6 -> AffineTransform(0.0, 1.0, -1.0, 0.0, h, 0.0)
            8 -> AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, w)
            else -> AffineTransform()
        }
        val sideways = turn.shearX != 0.0
        val target = BufferedImage(
            if (sideways) source.height else source.width,
            if (sideways) source.width else source.height,
            BufferedImage.TYPE_INT_RGB,
        )
        target.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            drawImage(source, turn, null)
            dispose()
        }
        val pixels = target.getRGB(0, 0, target.width, target.height, null, 0, target.width)
        return OcrImage(target.width, target.height, pixels)
    }

    /** 从 JPEG 的 EXIF 段里取方向标记（0x0112）；没有就是 1。 */
    private fun orientation(bytes: ByteArray): Int {
        fun at(i: Int) = bytes[i].toInt() and 0xFF
        val exif = (0 until minOf(bytes.size - 12, 70_000)).firstOrNull {
            at(it) == 'E'.code && at(it + 1) == 'x'.code && at(it + 2) == 'i'.code && at(it + 3) == 'f'.code && at(it + 4) == 0
        } ?: return 1
        val tiff = exif + 6
        val little = at(tiff) == 'I'.code
        fun short(i: Int) = if (little) at(i) or (at(i + 1) shl 8) else (at(i) shl 8) or at(i + 1)
        fun int(i: Int) = if (little) short(i) or (short(i + 2) shl 16) else (short(i) shl 16) or short(i + 2)
        val directory = tiff + int(tiff + 4)
        for (n in 0 until short(directory)) {
            val entry = directory + 2 + n * 12
            if (short(entry) == 0x0112) return short(entry + 8)
        }
        return 1
    }
}
