package app.tally.core.money

import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.orNull
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RateTableTest {

    private fun ok(v: Long) = MoneyResult.Ok(v)
    private fun missing(c: Currency) = MoneyResult.Err(MissingRate(c))

    // W2-19
    @Test
    fun `unset stablecoin follows USD, set one overrides`() {
        val t = RateTable(usd = 7_100_000, usdt = null, usdc = 7_200_000)
        assertEquals(ok(1_000_000), t.rate(Currency.CNY))
        assertEquals(ok(7_100_000), t.rate(Currency.USD))
        assertEquals(ok(7_100_000), t.rate(Currency.USDT))
        assertEquals(ok(7_200_000), t.rate(Currency.USDC))
    }

    // W2-20
    @Test
    fun `missing USD is a typed error naming the asked currency`() {
        val t = RateTable(usd = null, usdt = null, usdc = null)
        assertEquals(missing(Currency.USD), t.rate(Currency.USD))
        assertEquals(missing(Currency.USDT), t.rate(Currency.USDT))
        assertEquals(missing(Currency.USDC), t.rate(Currency.USDC))
        assertEquals(ok(1_000_000), t.rate(Currency.CNY))
        assertEquals(ok(7_200_000), RateTable(usd = null, usdt = 7_200_000).rate(Currency.USDT))
    }

    // W2-21 — "equals rate(USD) result": same value when USD is set; when USD is
    // missing the error names the asked stablecoin (consistent with W2-20).
    @Test
    fun `every combination resolves by follow-USD-unless-set`(): Unit = runBlocking {
        val rate = Arb.long(1L..1_000_000_000L).orNull()
        checkAll(rate, rate, rate) { usd, usdt, usdc ->
            val t = RateTable(usd, usdt, usdc)
            assertEquals(ok(1_000_000), t.rate(Currency.CNY))
            assertEquals(if (usd == null) missing(Currency.USD) else ok(usd), t.rate(Currency.USD))
            for ((cur, own) in listOf(Currency.USDT to usdt, Currency.USDC to usdc)) {
                val expected = when {
                    own != null -> ok(own)
                    usd != null -> ok(usd)
                    else -> missing(cur)
                }
                assertEquals("$cur usd=$usd own=$own", expected, t.rate(cur))
            }
        }
    }
}
