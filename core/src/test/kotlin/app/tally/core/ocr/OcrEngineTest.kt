package app.tally.core.ocr

import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OcrEngineTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun List<TextLine>.line(text: String): TextLine {
        val found = singleOrNull { it.text == text }
        assertNotNull("没认出 $text，实际：${map { it.text }}", found)
        return found!!
    }

    private fun assertSameRow(label: TextLine, value: TextLine) {
        assertTrue("$label / $value", label.top < value.bottom && value.top < label.bottom)
        assertTrue("$label / $value", label.right < value.left)
    }

    @Test
    fun readsLabelsAndValuesOfASyntheticScreenshot() {
        val lines = engine.recognize(testImage("order.png"))
        val rows = listOf(
            "成交价格" to "2.5000", "成交数量" to "300", "成交日期" to "2026-03-03",
            "证券代码" to "159000", "成交金额" to "1,357.00",
        )
        for ((label, value) in rows) assertSameRow(lines.line(label), lines.line(value))
        val values = rows.map { lines.line(it.second) }
        for ((above, below) in values.zipWithNext()) assertTrue("$above / $below", above.bottom < below.top)
        // 图上成交价格在 y=80 一行、右边界在 x=1020：框要落在原图坐标里。
        val price = lines.line("2.5000")
        assertTrue("$price", price.top in 60..100 && price.bottom in 110..160 && price.right in 1000..1060)
    }

    @Test
    fun keepsEveryDigitOfSmallTextOnATallImage() {
        val lines = engine.recognize(testImage("tall.png"))
        assertSameRow(lines.line("买入数量"), lines.line("0.00012345"))
        assertSameRow(lines.line("持有数量"), lines.line("100000.00000001"))
        assertSameRow(lines.line("成交金额"), lines.line("47000.88000000"))
    }

    @Test
    fun blankImageGivesNoLines() {
        assertEquals(emptyList<TextLine>(), engine.recognize(testImage("blank.png")))
    }

    @Test
    fun sameImageGivesTheSameLinesAgain() {
        val first = engine.recognize(testImage("order.png"))
        assertTrue(first.isNotEmpty())
        assertEquals(first, engine.recognize(testImage("order.png")))
    }

    private fun failureMessage(directory: File): String {
        val failure = runCatching { OcrEngine.fromDirectory(directory).close() }.exceptionOrNull()
        assertNotNull("应该报错", failure)
        return failure!!.message.orEmpty()
    }

    private fun copyOfModels(vararg names: String): File {
        val directory = temp.newFolder()
        for (name in names) File(modelDirectory, name).copyTo(File(directory, name))
        return directory
    }

    @Test
    fun missingModelIsNamedInTheError() {
        val message = failureMessage(temp.newFolder())
        assertTrue(message, OcrEngine.DET_MODEL in message)
    }

    @Test
    fun missingDictionaryIsNamedInTheError() {
        val message = failureMessage(copyOfModels(OcrEngine.DET_MODEL, OcrEngine.REC_MODEL))
        assertTrue(message, OcrEngine.DICTIONARY in message)
    }

    @Test
    fun dictionaryMustMatchTheModelClasses() {
        // 识别模型的输出类别数是 18385 = 空白符 + 字典 + 空格。
        assertEquals(18385 - 2, File(modelDirectory, OcrEngine.DICTIONARY).readText().removeSuffix("\n").split('\n').size)
        val directory = copyOfModels(OcrEngine.DET_MODEL, OcrEngine.REC_MODEL)
        val lines = File(modelDirectory, OcrEngine.DICTIONARY).readText().removeSuffix("\n").split('\n')
        File(directory, OcrEngine.DICTIONARY).writeText(lines.dropLast(1).joinToString("\n", postfix = "\n"))
        val message = failureMessage(directory)
        assertTrue(message, "字典" in message && "18385" in message)
    }

    companion object {
        private val lazyEngine = lazy { OcrEngine.fromDirectory(modelDirectory) }
        private val engine: OcrEngine get() = lazyEngine.value

        @JvmStatic
        @AfterClass
        fun closeEngine() {
            if (lazyEngine.isInitialized()) engine.close()
        }
    }
}
