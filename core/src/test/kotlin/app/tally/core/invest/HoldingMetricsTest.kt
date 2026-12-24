package app.tally.core.invest

import app.tally.core.invest.InvestTradeGen.ONE
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldingMetricsTest {

    private val t0 = at("2026-12-10 20:00")

    private fun replay(vararg trades: Trade): Position {
        val r = PositionReplay.of(trades.toList())
        assertTrue("fixture must replay: $r", r is ReplayResult.Ok)
        return (r as ReplayResult.Ok).position
    }

    private fun buy(id: Long, qty: Long, priceE8: Long, fee: Long = 0, time: String = "2026-03-01 10:00") =
        Trade(id, 1, BUY, at(time), qty, priceE8, fee)

    private fun sell(id: Long, qty: Long, priceE8: Long, fee: Long = 0, time: String = "2026-04-01 10:00") =
        Trade(id, 1, SELL, at(time), qty, priceE8, fee)

    /** Any thrown exception becomes null, so the assertion (not the exception) fails the test. */
    private fun metrics(p: Position, price: CurrentPrice): HoldingMetrics? =
        runCatching { HoldingMetrics.of(p, price) }.getOrNull()

    private fun entered(priceE8: Long) = CurrentPrice.Entered(priceE8, t0)

    @Test
    fun `M7-4_01 the +2_09 percent example`() {
        val p = replay(buy(1, 48_000 * ONE, 416_000_000))
        assertEquals(19_968_000L, p.netInvestedMinor)
        val price = entered(424_675_000)
        assertEquals(
            HoldingMetrics(p, price, dilutedCostE8 = 416_000_000, marketValueMinor = 20_384_400, plMinor = 416_400, returnBp = 209),
            metrics(p, price),
        )
    }

    @Test
    fun `M7-4_02 mockup-style ETF rows, recomputed`() {
        val etf = replay(buy(1, 30_000 * ONE, 391_200_000))
        assertEquals(11_736_000L, etf.netInvestedMinor)
        val dividend = replay(buy(1, 1_000 * ONE, 200_000_000), Trade(2, 1, DIVIDEND, at("2026-05-01 10:00"), 100 * ONE, 0, 0))
        assertEquals(200_000L, dividend.netInvestedMinor)
        val rows = listOf(
            Triple(etf, 408_600_000L, HoldingMetrics(etf, entered(408_600_000), 391_200_000, 12_258_000, 522_000, 445)),
            Triple(etf, 380_000_000L, HoldingMetrics(etf, entered(380_000_000), 391_200_000, 11_400_000, -336_000, -286)),
            Triple(dividend, 200_000_000L, HoldingMetrics(dividend, entered(200_000_000), 181_818_182, 220_000, 20_000, 1_000)),
        )
        for ((p, price, expected) in rows) assertEquals(expected, metrics(p, entered(price)))
    }

    @Test
    fun `M7-4_03 N = 0 and N below 0`() {
        val a = replay(buy(1, 100 * ONE, 1_000_000_000), sell(2, 50 * ONE, 2_000_000_000))
        assertEquals(0L, a.netInvestedMinor)
        assertEquals(
            HoldingMetrics(a, entered(2_000_000_000), dilutedCostE8 = 0, marketValueMinor = 100_000, plMinor = 100_000, returnBp = null),
            metrics(a, entered(2_000_000_000)),
        )
        val b = replay(buy(1, 100 * ONE, 1_000_000_000), sell(2, 60 * ONE, 2_000_000_000))
        assertEquals(-20_000L, b.netInvestedMinor)
        assertEquals(
            HoldingMetrics(b, entered(2_000_000_000), dilutedCostE8 = -500_000_000, marketValueMinor = 80_000, plMinor = 100_000, returnBp = null),
            metrics(b, entered(2_000_000_000)),
        )
    }

    @Test
    fun `M7-4_04 a negative diluted cost rounds away from zero`() {
        val p = Position(200_000_000_000_000, -1, 0, 0, emptyList(), false, 1_000_000)
        val m = metrics(p, entered(1_000_000))
        assertEquals(-1L, m?.dilutedCostE8)
        assertEquals(2_000_000L, m?.marketValueMinor)
        assertEquals(2_000_001L, m?.plMinor)
        assertNull(m?.returnBp)
    }

    @Test
    fun `M7-4_05 Q = 0, and no price at all`() {
        // (a) the closed Position from M7-2.04, after t2; its price is the trade fallback
        val closed = replay(buy(1, 100 * ONE, 1_000_000_000, 500), sell(2, 100 * ONE, 1_200_000_000, 600))
        val fallback = CurrentPrice.TradeFallback(1_200_000_000)
        assertEquals(HoldingMetrics(closed, fallback, null, 0, 0, null), metrics(closed, fallback))
        // (b) dividend-only, Q 5, N 0, no price
        val divOnly = replay(Trade(1, 1, DIVIDEND, at("2026-05-01 10:00"), 5 * ONE, 0, 0))
        assertEquals(
            HoldingMetrics(divOnly, CurrentPrice.None, dilutedCostE8 = 0, marketValueMinor = null, plMinor = null, returnBp = null),
            metrics(divOnly, CurrentPrice.None),
        )
    }

    @Test
    fun `M7-4_15 MV and return rounding anchors`() {
        data class Row(val name: String, val qty: Long, val buyE6: Long, val n: Long, val priceE8: Long, val mv: Long, val pl: Long, val ret: Long)
        val rows = listOf(
            Row("a", ONE, 1_000_000, 1, 500_000, 1, 0, 0),
            Row("a'", ONE, 1_000_000, 1, 499_900, 0, -1, -10_000),
            Row("b", 100 * ONE, 200_000_000, 20_000, 200_050_000, 20_005, 5, 3),
            Row("c", 100 * ONE, 200_000_000, 20_000, 199_950_000, 19_995, -5, -3),
            Row("d", 3 * ONE, 100_000_000, 300, 100_500_000, 302, 2, 67),
            Row("e", ONE, 100_000_000, 100, 302_500_000, 303, 203, 20_300),
        )
        for (r in rows) {
            val p = replay(buy(1, r.qty, r.buyE6))
            assertEquals("(${r.name}) N", r.n, p.netInvestedMinor)
            val m = metrics(p, entered(r.priceE8))
            assertEquals("(${r.name}) MV", r.mv, m?.marketValueMinor)
            assertEquals("(${r.name}) P/L", r.pl, m?.plMinor)
            assertEquals("(${r.name}) return", r.ret, m?.returnBp)
        }
    }

    @Test
    fun `M7-4_15f a portfolio return ties away from zero in both signs`() {
        fun summary(priceE8: Long) = runCatching {
            PortfolioSummary.of(
                listOf(SecurityHistory(1, 0, listOf(buy(1, 100 * ONE, 200_000_000)), listOf(PriceEntry(1, priceE8, t0)))),
            )
        }.getOrNull()
        val up = summary(200_050_000)
        assertEquals(20_005L, up?.marketValueMinor)
        assertEquals(20_000L, up?.netInvestedMinor)
        assertEquals(5L, up?.plMinor)
        assertEquals(3L, up?.returnBp)
        val down = summary(199_950_000)
        assertEquals(19_995L, down?.marketValueMinor)
        assertEquals(-5L, down?.plMinor)
        assertEquals(-3L, down?.returnBp)
    }

    @Test
    fun `M7-4_16 (added) diluted cost too large for a Long is null, not a crash`() {
        // N 1e13 on 0.00000001 units: 1e13 × 1e14 / 1 = 1e25 > Long.MAX (same rule as TradePreview)
        val p = Position(1, 10_000_000_000_000, 0, 0, emptyList(), false, 100_000_000)
        val m = metrics(p, entered(100_000_000))
        assertTrue("computed: $m", m != null)
        assertNull(m?.dilutedCostE8)
        assertEquals(0L, m?.marketValueMinor) // 1 × 1e6 / 1e14 → 0
        assertEquals(-10_000_000_000_000L, m?.plMinor)
        assertEquals(-10_000L, m?.returnBp)
    }

    @Test
    fun `M7-4_19 (added) values that do not fit a Long are null, not a crash`() {
        // MV = Long.MAX × 1e13 / 1e14 ≈ 9.2e19 does not fit → MV, P/L, return unknown
        val huge = Position(Long.MAX_VALUE, 1, 1, 0, emptyList(), false, 100)
        val a = metrics(huge, entered(1_000_000_000_000_000))
        assertTrue("computed: $a", a != null)
        assertNull(a?.marketValueMinor)
        assertNull(a?.plMinor)
        assertNull(a?.returnBp)
        // MV = Long.MAX exactly (p = 1e14), N = −1 → MV − N overflows → P/L and return unknown
        val b = metrics(huge.copy(netInvestedMinor = -1), entered(100_000_000_000_000))
        assertEquals(Long.MAX_VALUE, b?.marketValueMinor)
        assertNull(b?.plMinor)
        assertNull(b?.returnBp)
        // N = 1, P/L ≈ 9.2e18 → P/L × 10000 does not fit → return unknown, P/L still shown
        val c = metrics(huge, entered(100_000_000_000_000))
        assertEquals(Long.MAX_VALUE - 1, c?.plMinor)
        assertNull(c?.returnBp)
    }

    // ---- M7-4.06 property ----

    private val e14: BigInteger = BigInteger.TEN.pow(14)
    private fun big(v: Long) = BigInteger.valueOf(v)

    @Test
    fun `M7-4_06 metric laws over generated positions`(): Unit = runBlocking {
        var total = 0
        var mvTies = 0
        var retTiesUp = 0
        var retTiesDown = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val kind = rnd.nextInt(100)
            val (pos, price) = when {
                kind < 50 -> {
                    val trades = InvestTradeGen.accepted(rnd, listOf(1L), rnd.nextBoolean(), 20)
                    val p = (PositionReplay.of(trades) as ReplayResult.Ok).position
                    val price: CurrentPrice = when (rnd.nextInt(10)) {
                        0 -> CurrentPrice.None
                        1 -> p.lastTradePriceE8?.let { CurrentPrice.TradeFallback(it) } ?: CurrentPrice.None
                        else -> entered(rnd.nextLong(1, 1_000_000_000_001L))
                    }
                    p to price
                }
                kind < 70 -> {
                    // MV tie: q = 1e8, p = 5,000·(2j+1) → q·p ≡ 0.5e14 (mod 1e14)
                    val n = rnd.nextLong(-1_000_000, 1_000_000_001)
                    Position(ONE, n, maxOf(n, 0), 0, emptyList(), false, 100_000_000) to
                        entered(500_000L * (2 * rnd.nextLong(0, 1_000_001) + 1))
                }
                else -> {
                    // Return tie: BUY 100 @ 2.00 (N 20,000) priced 2.0000 ± 0.0005·(2j+1) → return lands on .5
                    val p = replay(buy(1, 100 * ONE, 200_000_000))
                    val delta = 50_000L * (2 * rnd.nextLong(0, 1_001) + 1)
                    p to entered(if (kind < 85) 200_000_000 + delta else 200_000_000 - delta)
                }
            }
            total++
            val m = metrics(pos, price)
            assertTrue("metrics computed for $pos / $price", m != null)
            m!!
            val q = pos.qtyE8
            val n = pos.netInvestedMinor
            assertEquals("position carried", pos, m.position)
            assertEquals("price carried", price, m.price)
            // diluted: null iff Q = 0 (or overflow), bound with ties away from zero
            assertEquals("diluted oracle", InvestTradeGen.diluted(n, q), m.dilutedCostE8)
            if (q > 0 && m.dilutedCostE8 != null) {
                val diff = big(m.dilutedCostE8!!).multiply(big(q)).subtract(big(n).multiply(e14))
                val twice = diff.abs().shiftLeft(1)
                assertTrue("diluted bound", twice <= big(q))
                if (twice == big(q)) assertTrue("diluted tie away from zero", diff.signum() == big(n).signum())
            }
            val pPrice = when (price) {
                is CurrentPrice.Entered -> price.priceE8
                is CurrentPrice.TradeFallback -> price.priceE8
                CurrentPrice.None -> null
            }
            if (pPrice == null) {
                if (q > 0) {
                    assertNull("MV unknown", m.marketValueMinor)
                    assertNull("P/L unknown", m.plMinor)
                    assertNull("return unknown", m.returnBp)
                }
                return@checkAll
            }
            val mv = m.marketValueMinor
            assertTrue("MV known when priced", mv != null)
            mv!!
            assertTrue("MV ≥ 0", mv >= 0)
            val qp = big(q).multiply(big(pPrice))
            val mvDiff = big(mv).multiply(e14).subtract(qp)
            val mvTwice = mvDiff.abs().shiftLeft(1)
            assertTrue("MV bound: mv $mv, q $q, p $pPrice", mvTwice <= e14)
            if (mvTwice == e14) {
                mvTies++
                assertTrue("MV tie rounds up", mvDiff.signum() > 0)
            }
            assertEquals("P/L == MV − N", big(mv).subtract(big(n)), m.plMinor?.let { big(it) })
            val pl = mv - n
            if (n <= 0) {
                assertNull("return null when N ≤ 0", m.returnBp)
            } else {
                val ret = m.returnBp
                assertTrue("return known", ret != null)
                val rDiff = big(ret!!).multiply(big(n)).subtract(big(pl).multiply(big(10_000)))
                val rTwice = rDiff.abs().shiftLeft(1)
                assertTrue("return bound: ret $ret, pl $pl, n $n", rTwice <= big(n))
                if (rTwice == big(n)) {
                    if (pl > 0) retTiesUp++ else retTiesDown++
                    assertTrue(
                        "return tie away from zero: ret $ret, pl $pl, n $n",
                        big(ret).abs().multiply(big(n)) > big(pl).abs().multiply(big(10_000)),
                    )
                }
            }
        }
        assertTrue("≥ 5% MV ties ($mvTies / $total)", mvTies * 20 >= total)
        assertTrue("≥ 5% positive return ties ($retTiesUp / $total)", retTiesUp * 20 >= total)
        assertTrue("≥ 5% negative return ties ($retTiesDown / $total)", retTiesDown * 20 >= total)
    }
}
