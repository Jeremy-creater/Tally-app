package app.tally.core.invest

import app.tally.core.invest.InvestInputError.Negative
import app.tally.core.invest.InvestInputError.NotANumber
import app.tally.core.invest.InvestInputError.OverCap
import app.tally.core.invest.InvestInputError.TooManyDecimals
import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.withEdgecases
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FeeParserTest {

    private fun ok(v: Long) = MoneyResult.Ok(v)
    private fun err(e: InvestInputError) = MoneyResult.Err(e)
    private fun parse(s: String): MoneyResult<InvestInputError>? = runCatching { FeeParser.parse(s) }.getOrNull()

    private fun check(cases: List<Pair<String, MoneyResult<InvestInputError>>>) {
        for ((input, expected) in cases) assertEquals("input \"$input\"", expected, parse(input))
    }

    @Test
    fun `M7-1_11 empty and zero mean no fee`() = check(
        listOf(
            "" to ok(0),
            "  " to ok(0),
            "0" to ok(0),
            "0.00" to ok(0),
            "0.20" to ok(20),
            "1.2" to ok(120),
            "０．２" to ok(20),
            "100000000000" to ok(10_000_000_000_000),
            "100000000000.01" to err(OverCap),
        ),
    )

    @Test
    fun `M7-1_12 negative fees are errors, not zero`() = check(
        listOf(
            "-5" to err(Negative),
            "-0.01" to err(Negative),
            "-0" to err(Negative),
            "0.001" to err(TooManyDecimals),
            "x" to err(NotANumber),
        ),
    )

    @Test
    fun `M7-1_13 fee round-trip over generated values`(): Unit = runBlocking {
        val edges = listOf(0L, 1L, 99L, 100L, 10_000_000_000_000L)
        for (f in edges) assertEquals("edge $f", ok(f), parse(FeeParser.formatPlain(f)))
        checkAll(PropTestConfig(iterations = 1000), Arb.long(0L..10_000_000_000_000L).withEdgecases(edges)) { f ->
            val text = FeeParser.formatPlain(f)
            assertEquals("f=$f text=\"$text\"", ok(f), parse(text))
        }
    }
}
