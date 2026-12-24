package app.tally.core.invest

import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F12-12：价格按 8 位小数保存和计算。期望值手算或用独立的 BigDecimal 算，不引用生产里的上限常量。 */
class Price8Test {
    private val maxPrice = 10_000_000_000_000_000L // 1e8 元 × 1e8
    private val maxQty = 100_000_000_000_000_000L
    private val grossMax = BigDecimal("10000000000000")
    private val config = PropTestConfig(iterations = 1000)
    private val message = "价格最多 8 位小数"

    private fun halfUp(a: Long, b: Long, scale: Int): BigDecimal =
        BigDecimal.valueOf(a).multiply(BigDecimal.valueOf(b)).movePointLeft(scale).setScale(0, RoundingMode.HALF_UP)

    private fun oracleGross(q: Long, p: Long, scale: Int): Any {
        val g = halfUp(q, p, scale)
        return when {
            g.signum() == 0 -> TradeAmountError.GrossTooSmall
            g > grossMax -> TradeAmountError.GrossOverCap
            else -> g.toLong()
        }
    }

    private fun actualGross(q: Long, p: Long): Any = when (val r = TradeMath.gross(q, p)) {
        is MoneyResult.Ok -> r.value
        is MoneyResult.Err -> r.error
    }

    private fun parsed(text: String) = (PriceParser.parse(text) as? MoneyResult.Ok)?.value

    // P1
    @Test
    fun `P1 eight decimals and the unchanged cap are accepted`() {
        assertEquals(1L, parsed("0.00000001"))
        assertEquals(1_234_567L, parsed("0.01234567"))
        assertEquals(maxPrice, parsed("100000000"))
    }

    // P2
    @Test
    fun `P2 nine decimals, over the cap and zero are rejected`() {
        assertEquals(MoneyResult.Err(InvestInputError.TooManyDecimals), PriceParser.parse("0.000000001"))
        assertTrue(PriceParser.parse("100000000.00000001") is MoneyResult.Err)
        assertTrue(PriceParser.parse("0.00000000") is MoneyResult.Err)
        assertEquals(1L, parsed("0.00000001"))
    }

    // P3
    @Test
    fun `P3 both price fields say 8 decimals`() {
        fun priceError(draft: TradeDraft) =
            (TradeDraftValidator.validate(draft, 10) as TradeDraftResult.Invalid).errors[TradeDraftField.PRICE]?.message
        assertEquals(message, priceError(TradeDraft(TradeType.BUY, 1, "1", "0.000000001", "0", 0)))
        assertEquals(message, priceError(TradeDraft(TradeType.OPENING, 1, "1", "0.000000001", "0", 0, openingByUnitPrice = true)))
    }

    // P4
    @Test
    fun `P4 formatting then parsing gives the same price`(): Unit = runBlocking {
        for (p in listOf(1L, 99L, 100L, 99_999_999L, maxPrice)) assertEquals(p, parsed(PriceParser.formatPlain(p)))
        assertEquals("0.00000001", PriceParser.formatPlain(1))
        checkAll(config, Arb.long(1L..maxPrice)) { assertEquals(it, parsed(PriceParser.formatPlain(it))) }
    }

    // T1
    @Test
    fun `T1 a million units at 0,01234567 is 12345,67`() {
        val qty = 100_000_000_000_000L
        assertEquals(1_234_567L, actualGross(qty, 1_234_567))
        assertEquals(MoneyResult.Ok(1_234_667L), TradeMath.buyCost(qty, 1_234_567, 100) as Any)
        assertEquals(MoneyResult.Ok(1_234_467L), TradeMath.sellProceeds(qty, 1_234_567, 100) as Any)
    }

    // T2
    @Test
    fun `T2 half a cent rounds up and just below is too small`() {
        assertEquals(1L, actualGross(50_000_000, 1_000_000))
        assertEquals(TradeAmountError.GrossTooSmall, actualGross(49_999_999_999_999, 1))
        assertEquals(1L, actualGross(50_000_000_000_000, 1))
    }

    // T3
    @Test
    fun `T3 gross equals the exact 8 decimal value`(): Unit = runBlocking {
        checkAll(config, Arb.long(1L..maxQty), Arb.long(1L..maxPrice)) { q, p -> assertEquals(oracleGross(q, p, 14), actualGross(q, p)) }
        checkAll(config, Arb.long(1L..1_000_000_000_000_000L), Arb.long(1L..1_000_000_000L)) { q, p ->
            assertEquals(oracleGross(q, p, 14), actualGross(q, p))
        }
    }

    // T4
    @Test
    fun `T4 a price rescaled by 100 gives the old 6 decimal gross`(): Unit = runBlocking {
        checkAll(config, Arb.long(1L..1_000_000_000_000_000L), Arb.long(1L..1_000_000_000_000L)) { q, p6 ->
            assertEquals(oracleGross(q, p6, 12), actualGross(q, p6 * 100))
        }
    }

    // T5
    @Test
    fun `T5 gross never falls when the price rises`(): Unit = runBlocking {
        checkAll(config, Arb.long(1L..1_000_000_000_000_000L), Arb.long(1L..1_000_000_000L), Arb.long(0L..1_000_000_000L)) { q, p, more ->
            val a = actualGross(q, p)
            val b = actualGross(q, p + more)
            if (a is Long && b is Long) assertTrue("$q $p $more", a <= b)
        }
    }

    // T6
    @Test
    fun `T6 the display price edge and huge inputs do not wrap`() {
        assertEquals(9_223_300_000_000_000_000L, TradeMath.displayPriceE8(1, 92_233))
        assertNull(TradeMath.displayPriceE8(1, 92_234))
        assertEquals(TradeAmountError.GrossOverCap, actualGross(maxQty, maxPrice))
    }

    // T7
    @Test
    fun `T7 gross of the display price gives the cost back`(): Unit = runBlocking {
        assertEquals(3_333_333_333L, TradeMath.displayPriceE8(300_000_000, 10_000))
        checkAll(config, Arb.long(1L..99_999_999_999_999L), Arb.long(1L..10_000_000_000_000L)) { q, g ->
            val p = TradeMath.displayPriceE8(q, g) ?: return@checkAll
            assertEquals(g, actualGross(q, p))
        }
    }

    private fun position(qty: Long, net: Long) = Position(qty, net, net, 0, emptyList(), qty == 0L, null)

    // R1
    @Test
    fun `R1 market value and profit use all 8 decimals`() {
        val qty = 100_000_000_000_000L
        val replay = PositionReplay.of(listOf(Trade(1, 1, TradeType.BUY, 0, qty, 1_000_000, 0, 0))) as ReplayResult.Ok
        val m = HoldingMetrics.of(replay.position, CurrentPrice.Entered(1_234_567, 0))
        assertEquals(1_234_567L, m.marketValueMinor)
        assertEquals(234_567L, m.plMinor)
        assertEquals(1_000_000L, m.dilutedCostE8)
    }

    // R2
    @Test
    fun `R2 diluted cost keeps 8 decimals, also when negative`() {
        assertEquals(3_333_333_333L, HoldingMetrics.of(position(300_000_000, 10_000), CurrentPrice.None).dilutedCostE8)
        assertEquals(-3_333_333_333L, HoldingMetrics.of(position(300_000_000, -10_000), CurrentPrice.None).dilutedCostE8)
        assertNull(HoldingMetrics.of(position(0, 10_000), CurrentPrice.None).dilutedCostE8)
    }

    // R3
    @Test
    fun `R3 rescaled trades keep every cent figure and get an exact diluted cost`(): Unit = runBlocking {
        val buys = Arb.list(Arb.long(1L..1_000_000L), 1..5)
        checkAll(config, buys, Arb.long(100_000_000L..100_000_000_000L), Arb.long(1_000_000L..1_000_000_000L)) { units, q0, p6 ->
            val trades = units.mapIndexed { i, u ->
                Trade(i + 1L, 1, TradeType.BUY, i.toLong(), q0 + u * 1_000_000, p6 * 100 + u * 100, 0, 0)
            }
            val replay = PositionReplay.of(trades) as ReplayResult.Ok
            val qty = trades.sumOf { it.qtyE8 }
            val net = trades.sumOf { halfUp(it.qtyE8, it.priceE8 / 100, 12).toLong() }
            val now6 = p6 + 1
            val m = HoldingMetrics.of(replay.position, CurrentPrice.Entered(now6 * 100, 0))
            val mv = halfUp(qty, now6, 12).toLong()
            assertEquals(qty, m.position.qtyE8)
            assertEquals(net, m.position.netInvestedMinor)
            assertEquals(mv, m.marketValueMinor)
            assertEquals(mv - net, m.plMinor)
            assertEquals(
                BigDecimal.valueOf(mv - net).multiply(BigDecimal(10_000)).divide(BigDecimal.valueOf(net), 0, RoundingMode.HALF_UP).toLong(),
                m.returnBp,
            )
            assertEquals(
                BigDecimal.valueOf(net).movePointRight(14).divide(BigDecimal.valueOf(qty), 0, RoundingMode.HALF_UP).toLong(),
                m.dilutedCostE8,
            )
        }
    }

    // R4
    @Test
    fun `R4 market value equals the exact value or null outside a Long`(): Unit = runBlocking {
        val limit = BigDecimal.valueOf(Long.MAX_VALUE)
        checkAll(config, Arb.long(1L..maxQty), Arb.long(1L..maxPrice)) { q, p ->
            val v = halfUp(q, p, 14)
            val expected = if (v > limit) null else v.toLong()
            assertEquals(expected, HoldingMetrics.of(position(q, 0), CurrentPrice.Entered(p, 0)).marketValueMinor)
        }
    }

    // C1
    @Test
    fun `C1 the chart spans the smallest and largest price`() {
        val scale = PriceChartScale.of(listOf(PricePoint(0, 1), PricePoint(1, maxPrice)), null)!!
        assertEquals(listOf(0, 10_000), scale.points.map { it.y })
    }

    // C2
    @Test
    fun `C2 chart coordinates stay in range and keep price order`(): Unit = runBlocking {
        checkAll(config, Arb.list(Arb.long(1L..maxPrice), 1..6), Arb.long(1L..maxPrice)) { prices, cost ->
            val scale = PriceChartScale.of(prices.mapIndexed { i, p -> PricePoint(i.toLong(), p) }, cost)!!
            val ys = scale.points.map { it.y }
            assertTrue((ys + scale.costY!!).all { it in 0..10_000 })
            for (i in prices.indices) for (j in prices.indices) if (prices[i] <= prices[j]) assertTrue(ys[i] <= ys[j])
        }
    }
}
