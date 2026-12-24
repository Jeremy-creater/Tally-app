package app.tally.core.invest

import app.tally.core.invest.TradeAmountError.FeeExceedsGross
import app.tally.core.invest.TradeAmountError.GrossOverCap
import app.tally.core.invest.TradeAmountError.GrossTooSmall
import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TradeMathTest {

    private fun ok(v: Long) = MoneyResult.Ok(v)
    private fun err(e: TradeAmountError) = MoneyResult.Err(e)

    private fun gross(q: Long, p: Long) = runCatching { TradeMath.gross(q, p) }.getOrNull()
    private fun buyCost(q: Long, p: Long, f: Long) = runCatching { TradeMath.buyCost(q, p, f) }.getOrNull()
    private fun sellProceeds(q: Long, p: Long, f: Long) = runCatching { TradeMath.sellProceeds(q, p, f) }.getOrNull()

    private val e14: BigInteger = BigInteger.TEN.pow(14)

    @Test
    fun `M7-1_16 mockup buy, computed from the rules`() {
        // 5,000 × 4.080 = 20,400.00; + fee 0.20 = 20,400.20
        assertEquals(ok(2_040_000), gross(500_000_000_000, 408_000_000))
        assertEquals(ok(2_040_020), buyCost(500_000_000_000, 408_000_000, 20))
    }

    @Test
    fun `M7-1_17 more worked examples`() {
        // Buy 0.03 @ 76,900 fee 1.20
        assertEquals(ok(230_700), gross(3_000_000, 7_690_000_000_000))
        assertEquals(ok(230_820), buyCost(3_000_000, 7_690_000_000_000, 120))
        // Buy 0.04 @ 80,500 fee 1.20
        assertEquals(ok(322_000), gross(4_000_000, 8_050_000_000_000))
        assertEquals(ok(322_120), buyCost(4_000_000, 8_050_000_000_000, 120))
        // Sell 0.015 @ 91,200 fee 1.20
        assertEquals(ok(136_800), gross(1_500_000, 9_120_000_000_000))
        assertEquals(ok(136_680), sellProceeds(1_500_000, 9_120_000_000_000, 120))
        // Sell 100 @ 12 fee 6
        assertEquals(ok(120_000), gross(10_000_000_000, 1_200_000_000))
        assertEquals(ok(119_400), sellProceeds(10_000_000_000, 1_200_000_000, 600))
    }

    @Test
    fun `M7-1_18 half-cent boundary, ties away from zero`() {
        assertEquals("1 × 0.005", ok(1), gross(100_000_000, 500_000))
        assertEquals("1 × 0.025 (half-even would give 2)", ok(3), gross(100_000_000, 2_500_000))
        assertEquals("1 × 0.004999", err(GrossTooSmall), gross(100_000_000, 499_900))
        assertEquals("0.00000001 × 0.005", err(GrossTooSmall), gross(1, 500_000))
        assertEquals("1 × 0.014999", ok(1), gross(100_000_000, 1_499_900))
    }

    @Test
    fun `M7-1_19 gross cap and Long overflow`() {
        assertEquals(ok(10_000_000_000_000), gross(1_000_000_000_000, 1_000_000_000_000_000))
        assertEquals(err(GrossOverCap), gross(1_000_000_000_000, 1_000_000_000_000_100))
        assertEquals(err(GrossOverCap), gross(100_000_000_000_000_000, 10_000_000_000_000_000))
    }

    @Test
    fun `M7-1_20 sell fee against gross`() {
        // Sell 1 @ 0.01: gross 1
        assertEquals(ok(1), gross(100_000_000, 1_000_000))
        assertEquals("fee equal to gross", ok(0), sellProceeds(100_000_000, 1_000_000, 1))
        assertEquals("fee above gross", err(FeeExceedsGross), sellProceeds(100_000_000, 1_000_000, 2))
        assertEquals("buys have no fee rule", ok(3), buyCost(100_000_000, 1_000_000, 2))
        assertEquals("fee 0 sell", gross(1_500_000, 9_120_000_000_000), sellProceeds(1_500_000, 9_120_000_000_000, 0))
        assertEquals("fee 0 sell", gross(100_000_000, 1_000_000), sellProceeds(100_000_000, 1_000_000, 0))
    }

    /** Half away from zero, the BigInteger oracle: floor((|a| + b/2) / b) with sign; a ≥ 0 here. */
    private fun oracle(q: Long, p: Long): BigInteger {
        val prod = BigInteger.valueOf(q).multiply(BigInteger.valueOf(p))
        return prod.add(e14.shiftRight(1)).divide(e14)
    }

    private fun checkBound(q: Long, p: Long) {
        val prod = BigInteger.valueOf(q).multiply(BigInteger.valueOf(p))
        when (val r = gross(q, p)) {
            is MoneyResult.Ok -> {
                val d = BigInteger.valueOf(r.value).multiply(e14).subtract(prod)
                val twice = d.abs().shiftLeft(1)
                assertTrue("q=$q p=$p g=${r.value}: 2|d| ≤ 1e14", twice <= e14)
                if (twice == e14) assertTrue("q=$q p=$p tie must round up", d.signum() > 0)
                assertTrue("q=$q p=$p g in 1..1e13", r.value in 1..TradeMath.GROSS_MAX)
            }
            MoneyResult.Err(GrossTooSmall) ->
                assertTrue("q=$q p=$p too small needs 2qp < 1e14", prod.shiftLeft(1) < e14)
            MoneyResult.Err(GrossOverCap) ->
                assertTrue("q=$q p=$p over cap", oracle(q, p) > BigInteger.valueOf(TradeMath.GROSS_MAX))
            else -> fail("q=$q p=$p unexpected $r")
        }
    }

    @Test
    fun `M7-1_21 rounding bound and tie direction over generated q, p`(): Unit = runBlocking {
        val qs = Arb.choice(Arb.long(1L..10_000_000_000L), Arb.long(1L..100_000_000_000_000_000L))
        val ps = Arb.choice(Arb.long(1L..100_000_000L), Arb.long(1L..10_000_000_000_000_000L))
        checkAll(PropTestConfig(iterations = 2000), qs, ps) { q, p -> checkBound(q, p) }
        // Ties: q = 1e8, p = 500,000·(2k+1), so q·p ends in exactly 0.5e14.
        checkAll(PropTestConfig(iterations = 2000), Arb.long(0L..9_999_999_999L)) { k ->
            val p = 500_000L * (2 * k + 1)
            checkBound(100_000_000L, p)
            val r = gross(100_000_000L, p)
            assertEquals("tie k=$k", ok(k + 1), r)
        }
    }

    @Test
    fun `M7-1_22 gross is monotonic in quantity and in price`(): Unit = runBlocking {
        val small = Arb.long(1L..10_000_000_000L)
        val any = Arb.choice(small, Arb.long(1L..10_000_000_000_000_000L))
        checkAll(PropTestConfig(iterations = 1000), any, any, any, small) { q, p, other, delta ->
            val qa = gross(q, p)
            val qb = gross(q + delta, p)
            if (qa is MoneyResult.Ok && qb is MoneyResult.Ok) {
                assertTrue("q=$q Δ=$delta p=$p", qa.value <= qb.value)
            }
            val pa = gross(other, p)
            val pb = gross(other, p + delta)
            if (pa is MoneyResult.Ok && pb is MoneyResult.Ok) {
                assertTrue("q=$other p=$p Δ=$delta", pa.value <= pb.value)
            }
        }
    }

    @Test
    fun `M7-1_23 cost and proceeds are exact sums`(): Unit = runBlocking {
        val qs = Arb.long(1_000_000L..1_000_000_000_000L)
        val ps = Arb.long(100_000_000L..1_000_000_000_000L)
        val fees = Arb.choice(Arb.long(0L..1_000_000L), Arb.long(0L..10_000_000_000_000L))
        var seen = 0
        checkAll(PropTestConfig(iterations = 1000), qs, ps, fees) { q, p, fee ->
            val g = gross(q, p) as? MoneyResult.Ok ?: return@checkAll
            seen++
            assertEquals("buy q=$q p=$p fee=$fee", ok(g.value + fee), buyCost(q, p, fee))
            val expected = if (fee <= g.value) ok(g.value - fee) else err(FeeExceedsGross)
            assertEquals("sell q=$q p=$p fee=$fee", expected, sellProceeds(q, p, fee))
        }
        assertTrue("generator must reach Ok gross (saw $seen)", seen >= 900)
    }

    @Test
    fun `M7-1_24 a dividend has no amount`() {
        val r = runCatching { TradeMath.amounts(TradeType.DIVIDEND, 10_000_000_000, 500_000_000, 100) }.getOrNull()
        assertEquals(TradeAmountsResult.Ok(TradeAmounts(gross = 0, cost = 0, proceeds = 0)), r)
    }

    @Test
    fun `M7-1_19b zero or negative quantity or price never yields an amount`() {
        for ((q, p) in listOf(0L to 4_080_000L, 100_000_000L to 0L, -100_000_000L to 4_080_000L, -100_000_000L to -4_080_000L)) {
            assertEquals("q=$q p=$p", err(GrossTooSmall), gross(q, p))
        }
    }

    @Test
    fun `M7-1_20b a fee outside 0 to 1e13 is a caller error, not a silent amount`() {
        for (fee in listOf(-1L, FeeParser.MAX_MINOR + 1)) {
            for (type in listOf(TradeType.BUY, TradeType.SELL)) {
                val thrown = runCatching { TradeMath.amounts(type, 500_000_000_000, 408_000_000, fee) }.exceptionOrNull()
                assertTrue("$type fee=$fee threw $thrown", thrown is IllegalArgumentException)
            }
        }
        assertEquals(
            "fee at the cap is accepted",
            ok(2_040_000 + FeeParser.MAX_MINOR),
            buyCost(500_000_000_000, 408_000_000, FeeParser.MAX_MINOR),
        )
    }

    @Test
    fun `M7-1_24b buy and sell amounts carry the same numbers as gross, buyCost and sellProceeds`() {
        assertEquals(
            TradeAmountsResult.Ok(TradeAmounts(gross = 2_040_000, cost = 2_040_020, proceeds = 0)),
            runCatching { TradeMath.amounts(TradeType.BUY, 500_000_000_000, 408_000_000, 20) }.getOrNull(),
        )
        assertEquals(
            TradeAmountsResult.Ok(TradeAmounts(gross = 136_800, cost = 0, proceeds = 136_680)),
            runCatching { TradeMath.amounts(TradeType.SELL, 1_500_000, 9_120_000_000_000, 120) }.getOrNull(),
        )
        assertEquals(
            TradeAmountsResult.Err(FeeExceedsGross),
            runCatching { TradeMath.amounts(TradeType.SELL, 100_000_000, 1_000_000, 2) }.getOrNull(),
        )
        assertEquals(
            TradeAmountsResult.Err(GrossTooSmall),
            runCatching { TradeMath.amounts(TradeType.BUY, 1, 500_000, 0) }.getOrNull(),
        )
    }
}
