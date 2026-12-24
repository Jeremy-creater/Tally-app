package app.tally.core.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * 本地识别引擎：PP-OCRv5 移动版的检测和识别两个模型，用 ONNX Runtime 跑。
 * 图片和结果都只在内存里。图要是正的（方向由调用方按 EXIF 处理好）。
 */
class OcrEngine private constructor(
    private val environment: OrtEnvironment,
    private val detector: OrtSession,
    private val recognizer: OrtSession,
    private val decoder: CtcDecoder,
) : AutoCloseable {

    /** 认出图里的所有文字行，从上到下、同一行从左到右。 */
    fun recognize(image: OcrImage): List<TextLine> {
        val plan = DetResize.of(image.width, image.height)
        val resized = Pixels.resize(image, plan.width, plan.height)
        val boxes = readingOrder(detect(resized))
        val texts = read(boxes.map { Pixels.crop(resized, it) })
        return boxes.zip(texts).mapNotNull { (box, read) ->
            val (text, score) = read
            if (text.isBlank() || score < MIN_TEXT_SCORE) return@mapNotNull null
            TextLine(
                text,
                plan.toSourceX(box.left), plan.toSourceY(box.top),
                plan.toSourceX(box.right), plan.toSourceY(box.bottom),
                score,
            )
        }
    }

    private fun detect(image: OcrImage): List<Quad> {
        val input = FloatArray(3 * image.width * image.height)
        Pixels.write(image, input, 0, image.width)
        val shape = longArrayOf(1, 3, image.height.toLong(), image.width.toLong())
        val output = run(detector, input, shape) { buffer, _ -> FloatArray(buffer.remaining()).also { buffer.get(it) } }
        return DetPostProcess.boxes(output, image.width, image.height)
    }

    private fun readingOrder(boxes: List<Quad>): List<Quad> {
        var line = 0
        var previous: Float? = null
        return boxes.sortedBy { it.topLeft.y }
            .map { box ->
                if (previous?.let { box.topLeft.y - it >= SAME_LINE } == true) line++
                previous = box.topLeft.y
                line to box
            }
            .sortedWith(compareBy<Pair<Int, Quad>> { it.first }.thenBy { it.second.topLeft.x })
            .map { it.second }
    }

    /** 每张裁图认出的文字和平均把握。宽度相近的放一批，省时间。 */
    private fun read(crops: List<OcrImage>): List<Pair<String, Float>> {
        val results = MutableList(crops.size) { "" to 0f }
        val order = crops.indices.sortedBy { crops[it].width.toFloat() / crops[it].height }
        for (batch in order.chunked(BATCH)) {
            val ratio = batch.maxOf { crops[it].width.toFloat() / crops[it].height }
            val width = (REC_HEIGHT * max(REC_MIN_RATIO, ratio)).toInt()
            val stride = 3 * REC_HEIGHT * width
            val input = FloatArray(batch.size * stride)
            batch.forEachIndexed { i, crop ->
                val resizedWidth = Pixels.recognitionWidth(crops[crop], REC_HEIGHT, width)
                val image = Pixels.resize(crops[crop], resizedWidth, REC_HEIGHT)
                Pixels.write(image, input, i * stride, width)
            }
            val shape = longArrayOf(batch.size.toLong(), 3, REC_HEIGHT.toLong(), width.toLong())
            run(recognizer, input, shape) { buffer, outputShape ->
                val steps = outputShape[1].toInt()
                val classes = outputShape[2].toInt()
                val row = FloatArray(classes)
                batch.forEachIndexed { i, crop ->
                    val indices = IntArray(steps)
                    val best = FloatArray(steps)
                    for (step in 0 until steps) {
                        buffer.position((i * steps + step) * classes)
                        buffer.get(row)
                        var arg = 0
                        for (c in 1 until classes) if (row[c] > row[arg]) arg = c
                        indices[step] = arg
                        best[step] = row[arg]
                    }
                    val kept = decoder.keptSteps(indices)
                    val score = if (kept.isEmpty()) 0f else kept.map { best[it] }.average().toFloat()
                    results[crop] = decoder.decode(indices) to score
                }
            }
        }
        return results
    }

    private fun <T> run(session: OrtSession, input: FloatArray, shape: LongArray, use: (FloatBuffer, LongArray) -> T): T =
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val output = result.get(0) as OnnxTensor
                use(output.floatBuffer, output.info.shape)
            }
        }

    override fun close() {
        detector.close()
        recognizer.close()
    }

    companion object {
        const val DET_MODEL = "det.onnx"
        const val REC_MODEL = "rec.onnx"
        const val DICTIONARY = "dict.txt"

        private const val MIN_TEXT_SCORE = 0.5f
        private const val SAME_LINE = 10f
        private const val REC_HEIGHT = 48
        private const val REC_MIN_RATIO = 320f / REC_HEIGHT
        private const val BATCH = 6

        /** 字典文件：一行一个字。有的字本身是特殊空白字符，所以只按换行符切。 */
        fun parseDictionary(text: String): List<String> = text.removeSuffix("\n").split('\n')

        fun load(detModel: ByteArray, recModel: ByteArray, dictionary: List<String>): OcrEngine {
            val environment = OrtEnvironment.getEnvironment()
            fun session(model: ByteArray) = OrtSession.SessionOptions().use { options ->
                options.setCPUArenaAllocator(false)
                environment.createSession(model, options)
            }
            val detector = session(detModel)
            val recognizer = session(recModel)
            val classes = (recognizer.outputInfo.values.first().info as TensorInfo).shape.last()
            if (classes != dictionary.size + 2L) {
                detector.close()
                recognizer.close()
                error("字典和识别模型对不上：字典有 ${dictionary.size} 行，模型输出类别数是 $classes，应为字典行数加 2")
            }
            return OcrEngine(environment, detector, recognizer, CtcDecoder(dictionary))
        }

        fun fromDirectory(directory: File): OcrEngine {
            fun file(name: String) = File(directory, name).also {
                require(it.isFile) { "缺识别模型文件：$name（目录 ${directory.path}）" }
            }
            val det = file(DET_MODEL)
            val rec = file(REC_MODEL)
            val dictionary = file(DICTIONARY)
            return load(det.readBytes(), rec.readBytes(), parseDictionary(dictionary.readText()))
        }
    }
}
