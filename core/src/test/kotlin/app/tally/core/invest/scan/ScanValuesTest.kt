package app.tally.core.invest.scan

import org.junit.Assert.assertEquals
import org.junit.Test

class ScanValuesTest {
    private fun qty(text: String) = ScanValues.qtyE8(ScanValues.number(text))

    @Test
    fun `a number with a magnitude word or a split group stays blank`() {
        for (text in listOf("1万", "1.5万份", "2亿", "1 234")) {
            assertEquals(text, null, qty(text))
            assertEquals(text, null, ScanValues.amountMinor(ScanValues.number(text)))
            assertEquals(text, null, ScanValues.priceE8(ScanValues.number(text)))
        }
    }

    @Test
    fun `ordinary units are still read`() {
        for (text in listOf("300", "300股", "300份", "300 元", "300 USDT", "300 BBBB", "3O0", "30O")) {
            assertEquals(text, 30_000_000_000L, qty(text))
        }
    }

    @Test
    fun `a letter O glued to a coin symbol is never taken for a zero`() {
        for (text in listOf("100OP", "100OKB", "100ONDO", "10OUSDT")) assertEquals(text, null, ScanValues.number(text))
        assertEquals("OP" to 100, ScanValues.number("100 OP")!!.let { it.unit to it.value.toInt() })
        assertEquals("USDT" to 0, ScanValues.number("OUSDT")!!.let { it.unit to it.value.toInt() })
    }
}
