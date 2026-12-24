package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDC
import app.tally.core.invest.InvestCurrency.USDT
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InvestRatesTest {

    private val cny = InvestRates(CNY, mapOf(USD to 7_200_000L, USDT to 7_100_000L, HKD to 1_500_000L))

    @Test
    fun `M7-5_01 the USD example and the rounding direction`() {
        assertEquals(Converted.Ok(9_713_412), cny.convert(1_349_085, USD))
        assertEquals(Converted.Ok(2), cny.convert(1, HKD))
        assertEquals(Converted.Ok(-2), cny.convert(-1, HKD))
        val small = InvestRates(CNY, mapOf(USDC to 100_000L))
        assertEquals(Converted.Ok(3), small.convert(25, USDC))
        assertEquals(Converted.Ok(-3), small.convert(-25, USDC))
        assertEquals(Converted.Ok(0), cny.convert(0, USD))
    }

    @Test
    fun `M7-5_02 base is identity even with a stored base rate, a missing rate is Missing, no USD fallback`() {
        val withBaseRate = InvestRates(CNY, mapOf(CNY to 7_000_000L, USD to 7_200_000L))
        assertEquals(Converted.Ok(12_345), withBaseRate.convert(12_345, CNY))
        val usdt = InvestRates(USDT, emptyMap())
        assertEquals(Converted.Ok(100), usdt.convert(100, USDT))
        assertEquals(Converted.Missing(USD), usdt.convert(100, USD))
        val onlyUsd = InvestRates(CNY, mapOf(USD to 7_200_000L))
        assertEquals(Converted.Missing(USDT), onlyUsd.convert(100, USDT))
    }

    @Test
    fun `M7-5_20 (added) rate shown per currency, non-positive rates and overflow are refused`() {
        val r = InvestRates(CNY, mapOf(CNY to 7_000_000L, USD to 7_200_000L))
        assertEquals(1_000_000L, r.rateE6(CNY))
        assertEquals(7_200_000L, r.rateE6(USD))
        assertNull(r.rateE6(USDT))
        assertThrows(IllegalArgumentException::class.java) { InvestRates(CNY, mapOf(USD to 0L)) }
        assertThrows(IllegalArgumentException::class.java) { InvestRates(CNY, mapOf(USD to -1L)) }
        // A stored base rate is ignored, whatever it is.
        assertEquals(Converted.Ok(5), InvestRates(CNY, mapOf(CNY to 0L)).convert(5, CNY))
        // Long.MAX × 7.2 does not fit a Long: refused loudly, never wrapped.
        assertThrows(ArithmeticException::class.java) { r.convert(Long.MAX_VALUE, USD) }
    }

    private fun oracle(a: Long, rate: Long): Long =
        InvestTradeGen.roundHalfAway(BigInteger.valueOf(a).multiply(BigInteger.valueOf(rate)), BigInteger.valueOf(1_000_000)).toLong()

    private fun ok(c: Converted): Long {
        assertTrue("converted: $c", c is Converted.Ok)
        return (c as Converted.Ok).minor
    }

    @Test
    fun `M7-5_03 conversion laws`(): Unit = runBlocking {
        val range = -10_000_000_000_000L..10_000_000_000_000L
        checkAll(PropTestConfig(iterations = 2000), Arb.long(range), Arb.long(range), Arb.long(1L..1_000_000_000L)) { a, b, rate ->
            val r = InvestRates(CNY, mapOf(USD to rate))
            fun c(x: Long) = ok(r.convert(x, USD))
            assertEquals("c(−a) == −c(a)", -c(a), c(-a))
            assertTrue("near-additive", kotlin.math.abs(c(a) + c(b) - c(a + b)) <= 1)
            val (lo, hi) = if (a <= b) a to b else b to a
            assertTrue("monotonic", c(lo) <= c(hi))
            val err = BigInteger.valueOf(c(a)).multiply(BigInteger.valueOf(1_000_000))
                .subtract(BigInteger.valueOf(a).multiply(BigInteger.valueOf(rate)))
            assertTrue("rounding bound", err.abs().shiftLeft(1) <= BigInteger.valueOf(1_000_000))
            assertEquals("oracle", oracle(a, rate), c(a))
            assertEquals("base identity", Converted.Ok(a), r.convert(a, CNY))
        }
    }
}
