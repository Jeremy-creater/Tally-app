package app.tally.core.money

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmountParserTest {

    private fun parse(text: String) = AmountParser.parseYuanToCents(text)
    private fun ok(cents: Long) = MoneyResult.Ok(cents)
    private fun err(e: AmountError) = MoneyResult.Err(e)

    // W2-01
    @Test
    fun `plain amounts become cents`() {
        assertEquals(ok(1230), parse("12.3"))
        assertEquals(ok(1230), parse("12.30"))
        assertEquals(ok(1200), parse("12"))
        assertEquals(ok(1), parse("0.01"))
        assertEquals(ok(1230), parse(" 12.3 "))
    }

    // W2-02
    @Test
    fun `cap is exactly ten million yuan and huge input does not throw`() {
        assertEquals(ok(1_000_000_000), parse("10000000"))
        assertEquals(ok(1_000_000_000), parse("10000000.00"))
        assertEquals(err(AmountError.OverCap), parse("10000000.01"))
        assertEquals(err(AmountError.OverCap), parse("99999999999999999999"))
    }

    // W2-03
    @Test
    fun `full-width digits and dot are accepted`() {
        assertEquals(ok(1230), parse("１２.３"))
        assertEquals(ok(1230), parse("１２．３"))
    }

    // W2-04
    @Test
    fun `invalid input gives the matching typed error`() {
        val cases = mapOf(
            "" to AmountError.Empty,
            "   " to AmountError.Empty,
            "0" to AmountError.NotPositive,
            "0.00" to AmountError.NotPositive,
            "-5" to AmountError.NotPositive,
            "0.001" to AmountError.TooManyDecimals,
            "1.234" to AmountError.TooManyDecimals,
            "abc" to AmountError.NotANumber,
            "1e3" to AmountError.NotANumber,
            "1.2.3" to AmountError.NotANumber,
            "1,000" to AmountError.NotANumber,
            "." to AmountError.NotANumber,
        )
        for ((input, expected) in cases) {
            assertEquals("input \"$input\"", err(expected), parse(input))
        }
    }

    // W2-05
    @Test
    fun `partial keypad text is accepted`() {
        assertEquals(ok(1200), parse("12."))
        assertEquals(ok(50), parse(".5"))
    }

    // W2-06
    @Test
    fun `format pads to two decimals and keeps the sign`() {
        assertEquals("12.30", AmountFormatter.formatCents(1230))
        assertEquals("0.01", AmountFormatter.formatCents(1))
        assertEquals("0.00", AmountFormatter.formatCents(0))
        assertEquals("1.00", AmountFormatter.formatCents(100))
        assertEquals("10000000.00", AmountFormatter.formatCents(1_000_000_000))
        assertEquals("-0.01", AmountFormatter.formatCents(-1))
        assertEquals("-1234.56", AmountFormatter.formatCents(-123456))
    }

    // W2-07
    @Test
    fun `parse of format round-trips every valid amount`(): Unit = runBlocking {
        checkAll(Arb.long(1L..1_000_000_000L)) { c ->
            assertEquals(ok(c), parse(AmountFormatter.formatCents(c)))
        }
    }

    // W2-07
    @Test
    fun `format always has canonical shape`(): Unit = runBlocking {
        val shape = Regex("""^-?(0|[1-9]\d*)\.\d{2}$""")
        checkAll(Arb.long(-1_000_000_000_000L..1_000_000_000_000L)) { c ->
            val s = AmountFormatter.formatCents(c)
            assertTrue("$c -> \"$s\"", shape.matches(s))
        }
    }

    // W2-08
    @Test
    fun `parse equals the value a decimal string denotes`(): Unit = runBlocking {
        checkAll(Arb.int(0..9_999_999), Arb.int(0..2), Arb.int(0..99)) { yuan, d, raw ->
            val f = when (d) { 0 -> 0; 1 -> raw % 10; else -> raw }
            val text = if (d == 0) "$yuan" else "$yuan." + f.toString().padStart(d, '0')
            val expected = yuan.toLong() * 100 + f.toLong() * (if (d == 1) 10 else 1)
            if (expected != 0L) {
                assertEquals(text, ok(expected), parse(text))
            }
        }
    }
}
