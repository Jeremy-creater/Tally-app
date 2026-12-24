package app.tally.core.invest

import app.tally.core.invest.InvestInputError.Empty
import app.tally.core.invest.InvestInputError.NotANumber
import app.tally.core.invest.InvestInputError.NotPositive
import app.tally.core.invest.InvestInputError.OverCap
import app.tally.core.invest.InvestInputError.TooManyDecimals
import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.withEdgecases
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class QuantityParserTest {

    private fun ok(v: Long) = MoneyResult.Ok(v)
    private fun err(e: InvestInputError) = MoneyResult.Err(e)

    /** Any thrown exception becomes a null result, so the assertion (not the exception) fails the test. */
    private fun parse(s: String): MoneyResult<InvestInputError>? = runCatching { QuantityParser.parse(s) }.getOrNull()

    private fun check(cases: List<Pair<String, MoneyResult<InvestInputError>>>) {
        for ((input, expected) in cases) assertEquals("input \"$input\"", expected, parse(input))
    }

    @Test
    fun `M7-1_04 quantity boundaries`() = check(
        listOf(
            "0.00000001" to ok(1),
            "1" to ok(100_000_000),
            "5000" to ok(500_000_000_000),
            "0.085" to ok(8_500_000),
            "1000000000" to ok(100_000_000_000_000_000),
            "1000000000.00000001" to err(OverCap),
            "9999999999" to err(OverCap),
            "0" to err(NotPositive),
            "0.00000000" to err(NotPositive),
            "000000000001" to ok(100_000_000),
        ),
    )

    @Test
    fun `M7-1_05 long integer text gives OverCap, not a crash`() = check(
        listOf(
            "999999999999" to err(OverCap),
            "123456789012345" to err(OverCap),
            "9".repeat(40) to err(OverCap),
            "92233720368.54775808" to err(OverCap),
        ),
    )

    @Test
    fun `M7-1_06 shape and precision errors`() = check(
        listOf(
            "" to err(Empty),
            "   " to err(Empty),
            "0.000000001" to err(TooManyDecimals),
            "-1" to err(NotPositive),
            "1e3" to err(NotANumber),
            "1,000" to err(NotANumber),
            "." to err(NotANumber),
            "1.2.3" to err(NotANumber),
            "abc" to err(NotANumber),
        ),
    )

    @Test
    fun `M7-1_07 keypad and IME forms`() = check(
        listOf(
            "１２．５" to ok(1_250_000_000),
            "1." to ok(100_000_000),
            ".5" to ok(50_000_000),
            " 30000 " to ok(3_000_000_000_000),
        ),
    )

    @Test
    fun `M7-1_08 round-trip over generated quantities`(): Unit = runBlocking {
        val gen = Arb.choice(Arb.long(1L..100_000_000L), Arb.long(1L..100_000_000_000_000_000L))
            .withEdgecases(listOf(1L, 99_999_999L, 100_000_001L, 100_000_000_000_000_000L))
        for (x in listOf(1L, 99_999_999L, 100_000_001L, 100_000_000_000_000_000L)) {
            assertEquals("edge $x", ok(x), parse(QuantityParser.formatPlain(x)))
        }
        checkAll(PropTestConfig(iterations = 1000), gen) { x ->
            val text = QuantityParser.formatPlain(x)
            assertFalse("no grouping in \"$text\"", text.contains(','))
            assertEquals("x=$x text=\"$text\"", ok(x), parse(text))
        }
    }
}
