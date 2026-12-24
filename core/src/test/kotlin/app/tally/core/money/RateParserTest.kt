package app.tally.core.money

import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RateParserTest {

    private fun ok(micros: Long) = MoneyResult.Ok(micros)
    private fun err(e: RateError) = MoneyResult.Err(e)

    // W2-09
    @Test
    fun `rates scale to micros`() {
        assertEquals(ok(7_123_400), RateParser.parseRate("7.1234"))
        assertEquals(ok(7_123_456), RateParser.parseRate("7.123456"))
        assertEquals(ok(1), RateParser.parseRate("0.000001"))
        assertEquals(ok(1_000_000_000), RateParser.parseRate("1000"))
        assertEquals(ok(1_000_000_000), RateParser.parseRate("1000.000000"))
        assertEquals(ok(7_000_000), RateParser.parseRate("7"))
    }

    // W2-10
    @Test
    fun `invalid rates give the matching typed error`() {
        val cases = mapOf(
            "0" to RateError.NotPositive,
            "-7" to RateError.NotPositive,
            "0.0000001" to RateError.TooManyDecimals,
            "1000.000001" to RateError.OverCap,
            "" to RateError.Empty,
            "abc" to RateError.NotANumber,
        )
        for ((input, expected) in cases) {
            assertEquals("input \"$input\"", err(expected), RateParser.parseRate(input))
        }
    }

    // W2-11
    @Test
    fun `format always prints six decimals`() {
        assertEquals("7.123400", RateParser.formatRate(7_123_400))
        assertEquals("0.000001", RateParser.formatRate(1))
        assertEquals("1000.000000", RateParser.formatRate(1_000_000_000))
    }

    // W2-12
    @Test
    fun `parse of format round-trips every valid rate`(): Unit = runBlocking {
        checkAll(Arb.long(1L..1_000_000_000L)) { r ->
            assertEquals(ok(r), RateParser.parseRate(RateParser.formatRate(r)))
        }
    }
}
