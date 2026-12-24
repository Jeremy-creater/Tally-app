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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PortfolioSummaryTest {

    private fun t(id: Long, sec: Long, type: TradeType, time: String, qty: Long, priceE8: Long, fee: Long = 0) =
        Trade(id, sec, type, at(time), qty, priceE8, fee)

    /** Any thrown exception becomes null, so the assertion (not the exception) fails the test. */
    private fun summary(securities: List<SecurityHistory>): PortfolioSummary? =
        runCatching { PortfolioSummary.of(securities) }.getOrNull()

    private fun replay(trades: List<Trade>): Position = (PositionReplay.of(trades) as ReplayResult.Ok).position

    @Test
    fun `M7-4_09 worked portfolio 组合B (USD)`() {
        val msftPriceAt = at("2026-12-09 21:00")
        val msft = SecurityHistory(
            1, 0,
            listOf(
                t(1, 1, BUY, "2026-02-10 10:00", 30 * ONE, 40_000_000_000, 100),
                t(2, 1, SELL, "2026-11-20 10:00", 10 * ONE, 45_000_000_000, 100),
            ),
            listOf(PriceEntry(1, 44_680_000_000, msftPriceAt)),
        )
        val aapl = SecurityHistory(
            2, 1,
            listOf(
                t(3, 2, BUY, "2025-06-01 10:00", 20 * ONE, 20_000_000_000),
                t(4, 2, SELL, "2025-12-31 23:59", 10 * ONE, 21_000_000_000),
                t(5, 2, SELL, "2026-01-01 00:30", 10 * ONE, 22_000_000_000),
            ),
            emptyList(),
        )
        val googl = SecurityHistory(3, 2, emptyList(), emptyList())

        val msftPos = Position(20 * ONE, 750_200, 800_067, 49_867, listOf(SellRealized(2, 49_867)), false, 45_000_000_000)
        val msftPrice = CurrentPrice.Entered(44_680_000_000, msftPriceAt)
        val expected = PortfolioSummary(
            marketValueMinor = 893_600,
            netInvestedMinor = 750_200,
            plMinor = 143_400,
            returnBp = 1_911,
            realizedAllMinor = 79_867,
            holdings = listOf(HoldingRow(1, HoldingMetrics(msftPos, msftPrice, 37_510_000_000, 893_600, 143_400, 1_911))),
            closed = listOf(ClosedRow(2, 30_000, at("2026-01-01 00:30"))),
            noTrade = listOf(3L),
            hasUnpriced = false,
        )
        assertEquals(expected, summary(listOf(googl, aapl, msft)))
    }

    @Test
    fun `M7-4_10 holdings sorted by MV, ties by sortOrder then id, unpriced last and flagged`() {
        val etf = SecurityHistory(
            1, 4,
            listOf(t(1, 1, BUY, "2026-03-02 10:00", 30_000 * ONE, 391_200_000)),
            listOf(PriceEntry(1, 408_600_000, at("2026-12-10 20:00"))),
        )
        val fallback = SecurityHistory(2, 3, listOf(t(2, 2, BUY, "2026-03-02 10:00", 10_000 * ONE, 200_000_000)), emptyList())
        val divOnly = SecurityHistory(3, 0, listOf(t(3, 3, DIVIDEND, "2026-03-02 10:00", 5 * ONE, 0)), emptyList())
        val s7 = SecurityHistory(7, 1, listOf(t(4, 7, BUY, "2026-03-02 10:00", 1_000 * ONE, 100_000_000)), emptyList())
        val s5 = SecurityHistory(5, 1, listOf(t(5, 5, BUY, "2026-03-02 10:00", 1_000 * ONE, 100_000_000)), emptyList())

        val s = summary(listOf(divOnly, s7, fallback, s5, etf))
        assertEquals(listOf(1L, 2L, 5L, 7L, 3L), s?.holdings?.map { it.securityId })
        assertEquals(listOf(12_258_000L, 2_000_000L, 100_000L, 100_000L, null), s?.holdings?.map { it.metrics.marketValueMinor })
        assertEquals(CurrentPrice.TradeFallback(200_000_000), s?.holdings?.get(1)?.metrics?.price)
        assertEquals(CurrentPrice.None, s?.holdings?.get(4)?.metrics?.price)
        assertEquals(true, s?.hasUnpriced)
        assertEquals(14_458_000L, s?.marketValueMinor) // the unpriced holding is left out
        assertEquals(13_936_000L, s?.netInvestedMinor)
        assertEquals(522_000L, s?.plMinor)
    }

    @Test
    fun `M7-4_17 (added) MV ties go by sortOrder before id, closed newest sale first, noTrade by sortOrder then id`() {
        val s5 = SecurityHistory(5, 2, listOf(t(1, 5, BUY, "2026-03-02 10:00", 1_000 * ONE, 100_000_000)), emptyList())
        val s7 = SecurityHistory(7, 1, listOf(t(2, 7, BUY, "2026-03-02 10:00", 1_000 * ONE, 100_000_000)), emptyList())
        fun closed(sec: Long, firstId: Long, sellAt: String) = SecurityHistory(
            sec, 0,
            listOf(t(firstId, sec, BUY, "2026-01-02 10:00", ONE, 100_000_000), t(firstId + 1, sec, SELL, sellAt, ONE, 110_000_000)),
            emptyList(),
        )
        val c10 = closed(10, 10, "2026-05-01 10:00")
        val c11 = closed(11, 20, "2026-07-01 10:00")
        val c12 = closed(12, 30, "2026-05-01 10:00")
        val n20 = SecurityHistory(20, 3, emptyList(), emptyList())
        val n21 = SecurityHistory(21, 1, emptyList(), emptyList())
        val n19 = SecurityHistory(19, 3, emptyList(), emptyList())

        val s = summary(listOf(s5, c12, n20, c10, s7, n21, c11, n19))
        assertEquals(listOf(7L, 5L), s?.holdings?.map { it.securityId })
        assertEquals(
            listOf(
                ClosedRow(11, 10, at("2026-07-01 10:00")),
                ClosedRow(10, 10, at("2026-05-01 10:00")),
                ClosedRow(12, 10, at("2026-05-01 10:00")),
            ),
            s?.closed,
        )
        assertEquals(listOf(21L, 19L, 20L), s?.noTrade)
        assertEquals(30L, s?.realizedAllMinor) // each round: 110 − 100
        assertEquals(false, s?.hasUnpriced)
    }

    @Test
    fun `M7-4_11 empty portfolio`() {
        assertEquals(PortfolioSummary(0, 0, 0, null, 0, emptyList(), emptyList(), emptyList(), false), summary(emptyList()))
    }

    @Test
    fun `M7-4_14 a dividend after a closed round reopens the position, priced by the last trade`() {
        val sec = SecurityHistory(
            1, 0,
            listOf(
                t(1, 1, BUY, "2026-02-01 10:00", ONE, 500_000_000),
                t(2, 1, SELL, "2026-03-01 10:00", ONE, 600_000_000),
                t(3, 1, DIVIDEND, "2026-04-01 10:00", ONE, 0),
            ),
            emptyList(),
        )
        val s = summary(listOf(sec))
        assertEquals(listOf(1L), s?.holdings?.map { it.securityId })
        assertEquals(emptyList<ClosedRow>(), s?.closed)
        val m = s?.holdings?.single()?.metrics
        assertEquals(ONE, m?.position?.qtyE8)
        assertEquals(0L, m?.position?.netInvestedMinor)
        assertEquals(CurrentPrice.TradeFallback(600_000_000), m?.price)
        assertEquals(600L, m?.marketValueMinor)
        assertEquals(100L, s?.realizedAllMinor)
        assertEquals(600L, s?.marketValueMinor)
        assertEquals(600L, s?.plMinor)
        assertNull(s?.returnBp)
    }

    @Test
    fun `M7-4_18 (added) a history that does not replay, or holds another security's trade, is a programmer error`() {
        val oversold = SecurityHistory(
            1, 0,
            listOf(t(1, 1, BUY, "2026-02-01 10:00", ONE, 500_000_000), t(2, 1, SELL, "2026-03-01 10:00", 2 * ONE, 600_000_000)),
            emptyList(),
        )
        assertThrows(IllegalArgumentException::class.java) { PortfolioSummary.of(listOf(oversold)) }
        val foreign = SecurityHistory(1, 0, listOf(t(1, 2, BUY, "2026-02-01 10:00", ONE, 500_000_000)), emptyList())
        assertThrows(IllegalArgumentException::class.java) { PortfolioSummary.of(listOf(foreign)) }
    }

    // ---- M7-4.12 / M7-4.13 properties ----

    private val pickTimes = InvestTradeGen.minutes

    private fun generate(rnd: Random): List<SecurityHistory> {
        val n = rnd.nextInt(0, 7)
        val ids = (1L..30L).shuffled(rnd).take(n)
        val large = rnd.nextBoolean()
        val kinds = ids.associateWith { rnd.nextInt(100) }
        val traded = ids.filter { kinds.getValue(it) >= 25 }
        val gen = if (traded.isEmpty()) emptyList() else InvestTradeGen.accepted(rnd, traded, large, 20)
        var nextId = 100_000L
        return ids.map { sec ->
            val kind = kinds.getValue(sec)
            val trades = when {
                kind < 12 -> emptyList()
                kind < 25 -> List(rnd.nextInt(1, 4)) {
                    Trade(nextId++, sec, DIVIDEND, pickTimes[rnd.nextInt(pickTimes.size)], InvestTradeGen.qty(rnd, large), 0, 0)
                }
                else -> gen.filter { it.securityId == sec }
            }
            val prices = List(if (rnd.nextInt(100) < 50) 0 else rnd.nextInt(1, 4)) {
                PriceEntry(nextId++, rnd.nextLong(1, 10_000_000_001L), pickTimes[rnd.nextInt(pickTimes.size)])
            }
            SecurityHistory(sec, rnd.nextInt(0, 3), trades, prices)
        }
    }

    private fun metricsOf(h: SecurityHistory): HoldingMetrics {
        val p = replay(h.trades)
        return HoldingMetrics.of(p, PriceSource.latest(h.prices, p))
    }

    @Test
    fun `M7-4_12 totals equal sums of per-security metrics`(): Unit = runBlocking {
        var withReturn = 0
        var withUnpriced = 0
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val secs = generate(Random(seed))
            val s = summary(secs)
            assertTrue("summary computed", s != null)
            s!!
            val per = secs.associate { it.securityId to metricsOf(it) }
            val open = per.filterValues { it.position.qtyE8 > 0 }
            val mv = open.values.mapNotNull { it.marketValueMinor }.sumOf { it }
            val n = per.values.sumOf { it.position.netInvestedMinor }
            assertEquals("ΣMV", mv, s.marketValueMinor)
            assertEquals("ΣN", n, s.netInvestedMinor)
            assertEquals("P/L == ΣMV − ΣN", mv - n, s.plMinor)
            assertEquals("realizedAll", per.values.sumOf { it.position.realizedTotalMinor }, s.realizedAllMinor)
            assertEquals("each holding row carries its own metrics", open, s.holdings.associate { it.securityId to it.metrics })
            if (open.values.any { it.marketValueMinor == null }) withUnpriced++
            if (n <= 0) {
                assertNull("return null when ΣN ≤ 0", s.returnBp)
            } else {
                withReturn++
                val ret = s.returnBp
                assertTrue("return known", ret != null)
                val pl = BigInteger.valueOf(mv - n)
                val diff = BigInteger.valueOf(ret!!).multiply(BigInteger.valueOf(n)).subtract(pl.multiply(BigInteger.valueOf(10_000)))
                val twice = diff.abs().shiftLeft(1)
                assertTrue("return bound", twice <= BigInteger.valueOf(n))
                if (twice == BigInteger.valueOf(n)) {
                    assertTrue("tie away from zero", BigInteger.valueOf(ret).abs().multiply(BigInteger.valueOf(n)) > pl.abs().multiply(BigInteger.valueOf(10_000)))
                }
            }
        }
        assertTrue("some portfolios have a return ($withReturn)", withReturn >= 50)
        assertTrue("some portfolios have an unpriced holding ($withUnpriced)", withUnpriced >= 25)
    }

    @Test
    fun `M7-4_13 the open, closed, no-trade partition, and MV ordering`(): Unit = runBlocking {
        var closedSeen = 0
        var noTradeSeen = 0
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val secs = generate(Random(seed))
            val s = summary(secs)
            assertTrue("summary computed", s != null)
            s!!
            val positions = secs.associate { it.securityId to replay(it.trades) }
            val open = s.holdings.map { it.securityId }.toSet()
            val closed = s.closed.map { it.securityId }.toSet()
            val noTrade = s.noTrade.toSet()
            assertEquals("no duplicates", s.holdings.size + s.closed.size + s.noTrade.size, (open + closed + noTrade).size)
            assertEquals("union is every security", secs.map { it.securityId }.toSet(), open + closed + noTrade)
            assertEquals("open = {Q > 0}", secs.filter { positions.getValue(it.securityId).qtyE8 > 0 }.map { it.securityId }.toSet(), open)
            assertEquals(
                "closed = {Q = 0, ≥ 1 trade}",
                secs.filter { it.trades.isNotEmpty() && positions.getValue(it.securityId).qtyE8 == 0L }.map { it.securityId }.toSet(),
                closed,
            )
            assertEquals("noTrade = {0 trades}", secs.filter { it.trades.isEmpty() }.map { it.securityId }.toSet(), noTrade)
            for (row in s.closed) {
                val h = secs.single { it.securityId == row.securityId }
                assertEquals("lastSellAt", h.trades.filter { it.type == SELL }.maxOf { it.occurredAt }, row.lastSellAt)
                assertEquals("closed realized", positions.getValue(row.securityId).realizedTotalMinor, row.realizedTotalMinor)
            }
            val sortOrder = secs.associate { it.securityId to it.sortOrder }
            val firstUnpriced = s.holdings.indexOfFirst { it.metrics.marketValueMinor == null }
            if (firstUnpriced >= 0) {
                assertTrue("unpriced last", s.holdings.drop(firstUnpriced).all { it.metrics.marketValueMinor == null })
            }
            assertEquals("hasUnpriced", firstUnpriced >= 0, s.hasUnpriced)
            s.holdings.zipWithNext().forEach { (a, b) ->
                val ma = a.metrics.marketValueMinor
                val mb = b.metrics.marketValueMinor
                if (ma != null && mb != null) {
                    assertTrue("MV non-increasing", ma >= mb)
                    if (ma == mb) {
                        val ka = sortOrder.getValue(a.securityId) to a.securityId
                        val kb = sortOrder.getValue(b.securityId) to b.securityId
                        assertTrue("tie by (sortOrder, id)", compareValuesBy(ka, kb, { it.first }, { it.second }) < 0)
                    }
                }
            }
            if (closed.isNotEmpty()) closedSeen++
            if (noTrade.isNotEmpty()) noTradeSeen++
            assertFalse("no security both open and closed", open.any { it in closed })
        }
        assertTrue("closed securities generated ($closedSeen)", closedSeen >= 25)
        assertTrue("no-trade securities generated ($noTradeSeen)", noTradeSeen >= 25)
    }
}
