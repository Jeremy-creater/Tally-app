package app.tally.core.invest

import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import java.math.BigInteger
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** WI-3 M01-M04, P1: TradeMath for OPENING (cost = gross + fee, display price = gross / qty). */
class OpeningTradeMathTest {

    private fun open(qtyE8: Long, gross: Long, fee: Long, price: Long = 0): TradeAmountsResult =
        TradeMath.amounts(OPENING, qtyE8, price, fee, gross = gross)

    private fun ok(gross: Long, cost: Long) = TradeAmountsResult.Ok(TradeAmounts(gross, cost, 0))

    @Test
    fun `WI-3-M01 cost is gross plus fee and the price is ignored`() {
        for (price in listOf(0L, 99_999_999L)) {
            assertEquals(ok(100_000, 100_500), open(10_000_000_000, 100_000, 500, price))
        }
    }

    @Test
    fun `WI-3-M02 a cost that does not divide loses no cents`() {
        assertEquals(ok(100_000, 100_000), open(3_000_000_000_000, 100_000, 0))
        assertEquals(3_333_333L, TradeMath.displayPriceE8(3_000_000_000_000, 100_000))
        assertEquals(ok(100, 100), open(300_000_000, 100, 0))
        assertEquals(33_333_333L, TradeMath.displayPriceE8(300_000_000, 100))
    }

    @Test
    fun `WI-3-M03 display price rounds half away from zero`() {
        assertEquals(500_000L, TradeMath.displayPriceE8(200_000_000, 1))
        assertEquals(125_000L, TradeMath.displayPriceE8(800_000_000, 1))
        assertEquals(62_500L, TradeMath.displayPriceE8(1_600_000_000, 1))
        assertEquals(7_500L, TradeMath.displayPriceE8(40_000_000_000, 3))
        assertEquals(63L, TradeMath.displayPriceE8(1_600_000_000_000, 1))
    }

    @Test
    fun `WI-3-M04 limits`() {
        val max = TradeMath.GROSS_MAX
        assertEquals(ok(max, max), open(10_000_000_000, max, 0))
        assertEquals(TradeAmountsResult.Err(TradeAmountError.GrossOverCap), open(10_000_000_000, max + 1, 0))
        assertEquals(TradeAmountsResult.Err(TradeAmountError.GrossTooSmall), open(10_000_000_000, 0, 0))
        assertEquals(TradeAmountsResult.Err(TradeAmountError.GrossTooSmall), open(10_000_000_000, -5, 0))
        assertEquals(ok(100, 100 + FeeParser.MAX_MINOR), open(10_000_000_000, 100, FeeParser.MAX_MINOR))
        assertThrows(IllegalArgumentException::class.java) { open(10_000_000_000, 100, FeeParser.MAX_MINOR + 1) }
        assertThrows(IllegalArgumentException::class.java) { open(10_000_000_000, 100, -1) }
        assertEquals(100_000_000_000_000L, TradeMath.displayPriceE8(1, 1))
        assertNull(TradeMath.displayPriceE8(1, max)) // 1e25 does not fit a Long: never a wrapped value
        assertEquals(9_223_300_000_000_000_000L, TradeMath.displayPriceE8(1, 92_233))
        assertNull(TradeMath.displayPriceE8(1, 92_234))
    }

    @Test
    fun `BUY SELL and DIVIDEND amounts ignore the gross argument`() {
        assertEquals(TradeMath.amounts(BUY, 100_000_000, 200_000_000, 5), TradeMath.amounts(BUY, 100_000_000, 200_000_000, 5, gross = 777))
        assertEquals(TradeMath.amounts(SELL, 100_000_000, 200_000_000, 5), TradeMath.amounts(SELL, 100_000_000, 200_000_000, 5, gross = 777))
    }

    @Test
    fun `WI-3-P1 cost equals gross plus fee and price times quantity is within one rounding`() {
        val rnd = Random(20261216)
        var checked = 0
        repeat(2_000) {
            val q = rnd.nextLong(1, 100_000_000_000_000_001L)
            val g = rnd.nextLong(1, TradeMath.GROSS_MAX + 1)
            val fee = rnd.nextLong(0, FeeParser.MAX_MINOR + 1)
            val p = TradeMath.displayPriceE8(q, g) ?: return@repeat
            checked++
            assertEquals(ok(g, g + fee), open(q, g, fee))
            val diff = BigInteger.valueOf(p).multiply(BigInteger.valueOf(q)).subtract(BigInteger.valueOf(g).multiply(BigInteger.TEN.pow(14))).abs()
            assert(diff <= BigInteger.valueOf(q).shiftRight(1).add(BigInteger.ONE)) { "q=$q g=$g p=$p" }
        }
        assert(checked > 100)
    }
}
