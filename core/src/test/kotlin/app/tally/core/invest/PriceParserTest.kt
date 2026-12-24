package app.tally.core.invest

import app.tally.core.invest.InvestInputError.Empty
import app.tally.core.invest.InvestInputError.NotPositive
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

class PriceParserTest {

    private fun ok(v: Long) = MoneyResult.Ok(v)
    private fun err(e: InvestInputError) = MoneyResult.Err(e)
    private fun parse(s: String): MoneyResult<InvestInputError>? = runCatching { PriceParser.parse(s) }.getOrNull()

    @Test
    fun `M7-1_09 price boundaries and errors`() {
        val cases = listOf(
            "0.00000001" to ok(1),
            "4.080" to ok(408_000_000),
            "76900" to ok(7_690_000_000_000),
            "100000000" to ok(10_000_000_000_000_000),
            "100000000.00000001" to err(OverCap),
            "1234567890123" to err(OverCap),
            "0.000000001" to err(TooManyDecimals),
            "0" to err(NotPositive),
            "" to err(Empty),
            "４．０８" to ok(408_000_000),
            ".5" to ok(50_000_000),
            "-3" to err(NotPositive),
        )
        for ((input, expected) in cases) assertEquals("input \"$input\"", expected, parse(input))
    }

    @Test
    fun `M7-1_10 round-trip over generated prices`(): Unit = runBlocking {
        val edges = listOf(1L, 99_999_999L, 100_000_000L, 10_000_000_000_000_000L)
        for (p in edges) assertEquals("edge $p", ok(p), parse(PriceParser.formatPlain(p)))
        checkAll(PropTestConfig(iterations = 1000), Arb.long(1L..10_000_000_000_000_000L).withEdgecases(edges)) { p ->
            val text = PriceParser.formatPlain(p)
            assertEquals("p=$p text=\"$text\"", ok(p), parse(text))
        }
    }
}
