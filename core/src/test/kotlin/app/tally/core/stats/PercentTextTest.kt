package app.tally.core.stats

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 万分比 → 页面上显示的百分比文字，两位小数，不经过浮点数。 */
class PercentTextTest {
    @Test
    fun `basis points become a two-decimal percentage`() {
        assertEquals("97.27%", PercentText.ofBasisPoints(9727))
        assertEquals("1.46%", PercentText.ofBasisPoints(146))
        assertEquals("40.00%", PercentText.ofBasisPoints(4000))
    }

    @Test
    fun `edges zero one and whole`() {
        assertEquals("0.00%", PercentText.ofBasisPoints(0))
        assertEquals("0.01%", PercentText.ofBasisPoints(1))
        assertEquals("0.10%", PercentText.ofBasisPoints(10))
        assertEquals("100.00%", PercentText.ofBasisPoints(10_000))
    }

    @Test
    fun `outside 0 to 10000 is a programming error`() {
        assertThrows(IllegalArgumentException::class.java) { PercentText.ofBasisPoints(-1) }
        assertThrows(IllegalArgumentException::class.java) { PercentText.ofBasisPoints(10_001) }
    }

    // Round trip: the text always reads back as the same basis points and has the fixed shape.
    @Test
    fun `text reads back to the same basis points for every valid input`(): Unit = runBlocking {
        val shape = Regex("""^(0|[1-9]\d{0,2})\.\d{2}%$""")
        checkAll(Arb.int(0..10_000)) { bp ->
            val text = PercentText.ofBasisPoints(bp)
            assertTrue(text, shape.matches(text))
            assertEquals(bp, text.removeSuffix("%").replace(".", "").toInt())
        }
    }
}
