package app.tally.core.invest

import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PositionReplayTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    /** "2026-01-15 10:00" in Asia/Shanghai → epoch millis. */
    private fun at(text: String): Long =
        LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli()

    private fun trade(
        id: Long,
        type: TradeType,
        time: String,
        qtyE8: Long,
        priceE8: Long = 0,
        fee: Long = 0,
        security: Long = 1,
    ) = Trade(id, security, type, at(time), qtyE8, priceE8, fee)

    /** Any thrown exception becomes null, so the assertion (not the exception) fails the test. */
    private fun replay(trades: List<Trade>): ReplayResult? = runCatching { PositionReplay.of(trades) }.getOrNull()

    private fun ok(p: Position) = ReplayResult.Ok(p)

    private val one = 100_000_000L // 1 unit in qtyE8

    // ---------- worked examples ----------

    @Test
    fun `M7-2_01 the fake BTC example`() {
        val t1 = trade(1, BUY, "2026-01-15 10:00", 3_000_000, 7_690_000_000_000, 120)
        val t2 = trade(2, BUY, "2026-04-01 10:00", 4_000_000, 8_050_000_000_000, 120)
        val t3 = trade(3, SELL, "2026-10-08 10:00", 1_500_000, 9_120_000_000_000, 120)
        assertEquals(
            ok(Position(3_000_000, 230_820, 230_820, 0, emptyList(), false, 7_690_000_000_000)),
            replay(listOf(t1)),
        )
        assertEquals(
            ok(Position(7_000_000, 552_940, 552_940, 0, emptyList(), false, 8_050_000_000_000)),
            replay(listOf(t1, t2)),
        )
        assertEquals(
            ok(Position(5_500_000, 416_260, 434_453, 18_193, listOf(SellRealized(3, 18_193)), false, 9_120_000_000_000)),
            replay(listOf(t1, t2, t3)),
        )
    }

    private val divBuy = trade(1, BUY, "2026-03-01 10:00", 1_000 * one, 200_000_000, 0)

    @Test
    fun `M7-2_02 a dividend raises Q only`() {
        val div = trade(2, DIVIDEND, "2026-06-01 10:00", 100 * one)
        assertEquals(
            ok(Position(110_000_000_000, 200_000, 200_000, 0, emptyList(), false, 200_000_000)),
            replay(listOf(divBuy, div)),
        )
    }

    @Test
    fun `M7-2_03 a dividend's price and fee are ignored even if present`() {
        val plain = trade(2, DIVIDEND, "2026-06-01 10:00", 100 * one)
        val priced = trade(2, DIVIDEND, "2026-06-01 10:00", 100 * one, 500_000_000, 300)
        val expected = replay(listOf(divBuy, plain))
        assertTrue("plain dividend replay must succeed", expected is ReplayResult.Ok)
        assertEquals(expected, replay(listOf(divBuy, priced)))
    }

    @Test
    fun `M7-2_04 full close, then a new round`() {
        val t1 = trade(1, BUY, "2026-02-01 10:00", 100 * one, 1_000_000_000, 500)
        val t2 = trade(2, SELL, "2026-03-01 10:00", 100 * one, 1_200_000_000, 600)
        val t3 = trade(3, BUY, "2026-04-01 10:00", 50 * one, 1_100_000_000, 300)
        assertEquals(
            ok(Position(0, 0, 0, 18_900, listOf(SellRealized(2, 18_900)), true, 1_200_000_000)),
            replay(listOf(t1, t2)),
        )
        assertEquals(
            ok(Position(5_000_000_000, 55_300, 55_300, 18_900, listOf(SellRealized(2, 18_900)), false, 1_100_000_000)),
            replay(listOf(t1, t2, t3)),
        )
    }

    @Test
    fun `M7-2_05 oversell names the failing trade and the quantity available`() {
        val trades = listOf(
            trade(1, BUY, "2026-12-01 10:00", 10 * one, 100_000_000),
            trade(2, SELL, "2026-12-02 10:00", 6 * one, 100_000_000),
            trade(3, SELL, "2026-12-03 10:00", 5 * one, 100_000_000),
            trade(4, SELL, "2026-12-04 10:00", 1 * one, 100_000_000),
        )
        assertEquals(SellExceedsHolding(3, 400_000_000, 500_000_000), replay(trades))
    }

    @Test
    fun `M7-2_06 boundaries`() {
        // (a) empty
        assertEquals(ok(Position(0, 0, 0, 0, emptyList(), false, null)), replay(emptyList()))
        // (b) sell exactly Q
        val buy10 = trade(1, BUY, "2026-12-01 10:00", 10 * one, 100_000_000)
        val sell10 = trade(2, SELL, "2026-12-02 10:00", 10 * one, 100_000_000)
        val b = replay(listOf(buy10, sell10))
        assertTrue("(b) accepted", b is ReplayResult.Ok)
        assertEquals("(b) closed", true, (b as ReplayResult.Ok).position.closed)
        assertEquals("(b) qty", 0L, b.position.qtyE8)
        // (c) sell Q + 1e-8
        val sellOver = trade(2, SELL, "2026-12-02 10:00", 10 * one + 1, 100_000_000)
        assertEquals(SellExceedsHolding(2, 1_000_000_000, 1_000_000_001), replay(listOf(buy10, sellOver)))
        // (d) dividend at Q = 0, no earlier trades
        val div5 = trade(1, DIVIDEND, "2026-12-01 10:00", 5 * one)
        assertEquals(ok(Position(500_000_000, 0, 0, 0, emptyList(), false, null)), replay(listOf(div5)))
        // (e) then sell all 5 @ 3, fee 0: proceeds 1,500, cost-out 0, realized 1,500, closed
        val sell5 = trade(2, SELL, "2026-12-02 10:00", 5 * one, 300_000_000)
        assertEquals(
            ok(Position(0, 0, 0, 1_500, listOf(SellRealized(2, 1_500)), true, 300_000_000)),
            replay(listOf(div5, sell5)),
        )
    }

    @Test
    fun `M7-2_07 same timestamp, ties broken by id`() {
        val t = "2026-12-01 10:00"
        // (a) id 4 BUY, id 5 SELL at the same minute, given as [5, 4]
        val a = replay(listOf(trade(5, SELL, t, 10 * one, 100_000_000), trade(4, BUY, t, 10 * one, 100_000_000)))
        assertTrue("(a) accepted: $a", a is ReplayResult.Ok)
        assertEquals("(a) closed", true, (a as ReplayResult.Ok).position.closed)
        // (b) id 5 BUY, id 4 SELL: the sell comes first
        val b = replay(listOf(trade(5, BUY, t, 10 * one, 100_000_000), trade(4, SELL, t, 10 * one, 100_000_000)))
        assertEquals(SellExceedsHolding(4, 0, 1_000_000_000), b)
    }

    @Test
    fun `M7-2_08 a backdated buy changes the basis of a later sell`() {
        val trades = listOf(
            trade(1, BUY, "2026-12-01 10:00", 10 * one, 1_000_000_000),
            trade(2, SELL, "2026-12-05 10:00", 5 * one, 1_200_000_000),
            trade(3, BUY, "2026-11-20 10:00", 10 * one, 2_000_000_000),
        )
        assertEquals(
            ok(Position(1_500_000_000, 24_000, 22_500, -1_500, listOf(SellRealized(2, -1_500)), false, 1_200_000_000)),
            replay(trades),
        )
    }

    @Test
    fun `M7-2_09 cost-out rounds half away from zero`() {
        val b1 = trade(1, BUY, "2026-12-01 10:00", 2 * one, 1_000_000)
        val b2 = trade(2, BUY, "2026-12-02 10:00", 2 * one, 500_000)
        val s1 = trade(3, SELL, "2026-12-03 10:00", 2 * one, 1_000_000)
        val s2 = trade(4, SELL, "2026-12-04 10:00", 2 * one, 1_000_000)
        // First sell: cost-out round(3·2/4) = 2 → realized 0, B 1, N 1
        assertEquals(
            ok(Position(2 * one, 1, 1, 0, listOf(SellRealized(3, 0)), false, 1_000_000)),
            replay(listOf(b1, b2, s1)),
        )
        // Second sell closes: cost-out = B = 1 → realized 1; total 1 = 4 − 3
        assertEquals(
            ok(Position(0, 0, 0, 1, listOf(SellRealized(3, 0), SellRealized(4, 1)), true, 1_000_000)),
            replay(listOf(b1, b2, s1, s2)),
        )
    }

    @Test
    fun `M7-2_14 trades of more than one security are refused`() {
        val trades = listOf(
            trade(1, BUY, "2026-12-01 10:00", one, 100_000_000, security = 7),
            trade(2, BUY, "2026-12-02 10:00", one, 100_000_000, security = 8),
        )
        try {
            PositionReplay.of(trades)
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `M7-2_15 lastTradePrice is the latest buy or sell in replay order, ignoring dividends and ids`() {
        val trades = listOf(
            trade(4, DIVIDEND, "2026-12-03 10:00", one),
            trade(2, BUY, "2026-12-01 10:00", one, 1_000_000_000),
            trade(3, SELL, "2026-12-02 10:00", one, 1_200_000_000),
            trade(1, BUY, "2026-11-01 10:00", one, 900_000_000),
        )
        val r = replay(trades)
        assertTrue("accepted: $r", r is ReplayResult.Ok)
        val p = (r as ReplayResult.Ok).position
        assertEquals("lastTradePrice", 1_200_000_000L, p.lastTradePriceE8)
        assertEquals("qty", 200_000_000L, p.qtyE8)
        assertEquals("closed", false, p.closed)
    }

    @Test
    fun `M7-2_16 a mockup-sized partial sell whose B·q overflows Long`() {
        val buyQ = 30_000 * one
        fun buy(fee: Long) = trade(1, BUY, "2026-03-02 10:00", buyQ, 391_200_000, fee)
        fun sell(units: Long) = trade(2, SELL, "2026-12-05 10:00", units * one, 408_600_000, 0)
        // (a) B 11,736,000; sell 10,000 → cost-out 3,912,000, realized 174,000
        assertEquals(
            ok(Position(20_000 * one, 7_650_000, 7_824_000, 174_000, listOf(SellRealized(2, 174_000)), false, 408_600_000)),
            replay(listOf(buy(0), sell(10_000))),
        )
        // (b) B 11,736,001; same sell → cost-out round(3,912,000.33) = 3,912,000
        assertEquals(
            ok(Position(20_000 * one, 7_650_001, 7_824_001, 174_000, listOf(SellRealized(2, 174_000)), false, 408_600_000)),
            replay(listOf(buy(1), sell(10_000))),
        )
        // (c) B 11,736,001; sell 15,000 → cost-out round(5,868,000.5) = 5,868,001 (away from zero)
        assertEquals(
            ok(Position(15_000 * one, 5_607_001, 5_868_000, 260_999, listOf(SellRealized(2, 260_999)), false, 408_600_000)),
            replay(listOf(buy(1), sell(15_000))),
        )
    }

    // ---------- generator (M7-2.10, r2 + r3) ----------

    private data class Gen(val trades: List<Trade>, val large: Boolean)

    private val minutes = (0 until 8).map { at("2026-06-01 10:00") + it * 60_000L }

    private fun amountsOk(type: TradeType, q: Long, p: Long, fee: Long): Boolean =
        TradeMath.amounts(type, q, p, fee) is TradeAmountsResult.Ok

    /**
     * Generates one security's trades in intended replay order, then gives them non-decreasing times from
     * 8 minutes and shuffled ids, with ids ascending inside a same-minute group so the intended order is
     * the (occurredAt, id) order. Every BUY/SELL is accepted by TradeMath; draws that cannot reach a valid
     * gross are redrawn (quantity too), at most 100 attempts, then the trade is skipped.
     */
    private fun generate(rnd: Random): Gen {
        val large = rnd.nextBoolean()
        fun qty(): Long = if (large) rnd.nextLong(1_000_000_000_000L, 100_000_000_000_001L) else rnd.nextLong(1L, 10_000_000_001L)
        fun price(): Long = if (large) rnd.nextLong(100_000_000_000L, 10_000_000_000_001L) else rnd.nextLong(1_000_000L, 100_000_000_001L)
        val n = rnd.nextInt(0, 61)
        val drafts = mutableListOf<Triple<TradeType, Long, Pair<Long, Long>>>()
        var holding = 0L
        repeat(n) {
            val roll = rnd.nextInt(100)
            val type = when {
                roll < 45 -> BUY
                roll < 85 -> SELL
                else -> DIVIDEND
            }
            var chosen: Triple<TradeType, Long, Pair<Long, Long>>? = null
            for (attempt in 0 until 100) {
                val q = if (holding > 0 && type != BUY && rnd.nextInt(100) < 35) holding else qty()
                if (type == DIVIDEND) {
                    chosen = Triple(type, q, 0L to 0L)
                    break
                }
                val p = price()
                val g = TradeMath.gross(q, p)
                if (g !is app.tally.core.money.MoneyResult.Ok) continue
                var fee = rnd.nextLong(0, 501)
                if (type == SELL) fee = minOf(fee, g.value)
                if (!amountsOk(type, q, p, fee)) continue
                chosen = Triple(type, q, p to fee)
                break
            }
            val c = chosen ?: return@repeat
            drafts += c
            holding = when (c.first) {
                SELL -> holding - c.second
                else -> holding + c.second
            }.coerceAtLeast(0) // generator heuristic only; the oracle decides acceptance
        }
        val times = drafts.map { minutes[rnd.nextInt(minutes.size)] }.sorted()
        val ids = (1L..drafts.size.toLong()).shuffled(rnd)
        // Within each same-minute group, hand out that group's ids in ascending order.
        val assigned = LongArray(drafts.size)
        var i = 0
        while (i < drafts.size) {
            var j = i
            while (j < drafts.size && times[j] == times[i]) j++
            val groupIds = ids.subList(i, j).sorted()
            for (k in i until j) assigned[k] = groupIds[k - i]
            i = j
        }
        val trades = drafts.mapIndexed { k, (type, q, pf) ->
            Trade(assigned[k], 1, type, times[k], q, pf.first, pf.second)
        }.shuffled(rnd)
        return Gen(trades, large)
    }

    private val order = compareBy<Trade>({ it.occurredAt }, { it.id })
    private val longMax: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)

    private fun proceeds(t: Trade): Long =
        (TradeMath.amounts(t.type, t.qtyE8, t.priceE8, t.feeMinor) as TradeAmountsResult.Ok).amounts.proceeds

    private fun cost(t: Trade): Long =
        (TradeMath.amounts(t.type, t.qtyE8, t.priceE8, t.feeMinor) as TradeAmountsResult.Ok).amounts.cost

    private sealed interface Oracle {
        data class Accepted(val qty: Long, val closes: Int, val bigPartialSell: Boolean) : Oracle
        data class Rejected(val expected: SellExceedsHolding, val closesBefore: Int, val bigPartialSell: Boolean) : Oracle
    }

    /** Independent oracle: running Q in Long; B tracked in BigInteger only to classify B·q > Long.MAX. */
    private fun oracle(trades: List<Trade>): Oracle {
        var q = 0L
        var b = BigInteger.ZERO
        var closes = 0
        var big = false
        for (t in trades.sortedWith(order)) {
            when (t.type) {
                BUY -> { q += t.qtyE8; b += BigInteger.valueOf(cost(t)) }
                DIVIDEND -> q += t.qtyE8
                TradeType.OPENING -> error("oracle never sees OPENING")
                TradeType.CASH_DIVIDEND -> error("oracle never sees CASH_DIVIDEND")
                SELL -> {
                    if (t.qtyE8 > q) return Oracle.Rejected(SellExceedsHolding(t.id, q, t.qtyE8), closes, big)
                    if (t.qtyE8 < q) {
                        val bq = b * BigInteger.valueOf(t.qtyE8)
                        if (bq > longMax) big = true
                        val num = bq.shiftLeft(1) + BigInteger.valueOf(q)
                        b -= num.divide(BigInteger.valueOf(q).shiftLeft(1))
                        q -= t.qtyE8
                    } else {
                        q = 0; b = BigInteger.ZERO; closes++
                    }
                }
            }
        }
        return Oracle.Accepted(q, closes, big)
    }

    private fun realizedOf(byId: Map<Long, Long>, id: Long): Long {
        val v = byId[id]
        assertTrue("sell $id has a realized entry", v != null)
        return v!!
    }

    private fun prefixPosition(sorted: List<Trade>, k: Int): Position {
        val r = replay(sorted.take(k))
        assertTrue("prefix of an accepted sequence is accepted: $r", r is ReplayResult.Ok)
        return (r as ReplayResult.Ok).position
    }

    @Test
    fun `M7-2_10 quantity conservation, and accept iff every prefix is non-negative`(): Unit = runBlocking {
        var total = 0
        var rejected = 0
        var withClose = 0
        var withBigPartial = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val g = generate(Random(seed))
            val result = replay(g.trades)
            total++
            when (val o = oracle(g.trades)) {
                is Oracle.Accepted -> {
                    assertTrue("accepted expected, got $result for ${g.trades}", result is ReplayResult.Ok)
                    val sum = g.trades.sumOf { if (it.type == SELL) -it.qtyE8 else it.qtyE8 }
                    assertEquals("Q == Σbuy + Σdiv − Σsell", sum, (result as ReplayResult.Ok).position.qtyE8)
                    assertEquals("oracle agrees", o.qty, result.position.qtyE8)
                    if (o.closes > 0) withClose++
                    if (o.bigPartialSell) withBigPartial++
                }
                is Oracle.Rejected -> {
                    rejected++
                    assertEquals("first failing sell", o.expected, result)
                    if (o.closesBefore > 0) withClose++
                    if (o.bigPartialSell) withBigPartial++
                }
            }
        }
        assertTrue("≥ 30% rejected ($rejected / $total)", rejected * 10 >= total * 3)
        assertTrue("≥ 10% with a close ($withClose / $total)", withClose * 10 >= total)
        assertTrue("≥ 10% with a partial sell where B·q > Long.MAX ($withBigPartial / $total)", withBigPartial * 10 >= total)
    }

    @Test
    fun `M7-2_11 round closure, basis conservation and the N identity`(): Unit = runBlocking {
        var accepted = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val g = generate(Random(seed))
            val r = replay(g.trades)
            if (r !is ReplayResult.Ok) {
                assertTrue("replay never throws", r != null)
                return@checkAll
            }
            accepted++
            val p = r.position
            val sorted = g.trades.sortedWith(order)
            val realizedById = p.sells.associate { it.tradeId to it.realizedMinor }
            assertEquals("one realized entry per sell", sorted.count { it.type == SELL }, p.sells.size)
            assertEquals("sells listed in replay order", sorted.filter { it.type == SELL }.map { it.id }, p.sells.map { it.tradeId })
            // (a)
            assertEquals("(a) realizedTotal == Σ per-sell", p.sells.sumOf { BigInteger.valueOf(it.realizedMinor) }, BigInteger.valueOf(p.realizedTotalMinor))

            var q = 0L
            var buyCost = BigInteger.ZERO
            var proceedsSum = BigInteger.ZERO
            var realizedSum = BigInteger.ZERO
            var costOutSum = BigInteger.ZERO
            var lastClosed = false
            for ((k, t) in sorted.withIndex()) {
                // (e) every prefix: B ≥ 0, qty ≥ 0; cost-out within [0, B before]
                val before = prefixPosition(sorted, k)
                val after = prefixPosition(sorted, k + 1)
                assertTrue("(e) B ≥ 0", after.basisMinor >= 0)
                assertTrue("(e) qty ≥ 0", after.qtyE8 >= 0)
                lastClosed = false
                when (t.type) {
                    BUY -> { q += t.qtyE8; buyCost += BigInteger.valueOf(cost(t)) }
                    DIVIDEND -> q += t.qtyE8
                    TradeType.OPENING -> error("property never sees OPENING")
                    TradeType.CASH_DIVIDEND -> error("property never sees CASH_DIVIDEND")
                    SELL -> {
                        val pr = BigInteger.valueOf(proceeds(t))
                        val re = BigInteger.valueOf(realizedOf(realizedById, t.id))
                        val costOut = pr - re
                        assertTrue("(e) cost-out ≥ 0", costOut.signum() >= 0)
                        assertTrue("(e) cost-out ≤ B before", costOut <= BigInteger.valueOf(before.basisMinor))
                        proceedsSum += pr
                        realizedSum += re
                        costOutSum += costOut
                        q -= t.qtyE8
                        if (q == 0L) {
                            // (b) closed round
                            assertEquals("(b) Σrealized(round) == Σproceeds − Σbuycost", proceedsSum - buyCost, realizedSum)
                            buyCost = BigInteger.ZERO; proceedsSum = BigInteger.ZERO
                            realizedSum = BigInteger.ZERO; costOutSum = BigInteger.ZERO
                            lastClosed = true
                        }
                    }
                }
            }
            // (c) open round basis conservation: B + Σcost-out == Σbuy cost
            assertEquals("(c) B + Σcost-out == Σbuycost", buyCost, BigInteger.valueOf(p.basisMinor) + costOutSum)
            // (d) N identity
            assertEquals("(d) N == Σbuycost − Σproceeds", buyCost - proceedsSum, BigInteger.valueOf(p.netInvestedMinor))
            // (f) a final close resets everything
            if (lastClosed) {
                assertTrue("(f) closed", p.closed)
                assertEquals("(f) N 0", 0L, p.netInvestedMinor)
                assertEquals("(f) B 0", 0L, p.basisMinor)
            }
        }
        assertTrue("some sequences must be accepted ($accepted)", accepted >= 100)
    }

    @Test
    fun `M7-2_12 WAC cost-out rounding bound`(): Unit = runBlocking {
        var partialSells = 0
        var bigPartialSells = 0
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val g = generate(Random(seed))
            val r = replay(g.trades)
            if (r !is ReplayResult.Ok) return@checkAll
            val sorted = g.trades.sortedWith(order)
            val realizedById = r.position.sells.associate { it.tradeId to it.realizedMinor }
            for ((k, t) in sorted.withIndex()) {
                if (t.type != SELL) continue
                val before = prefixPosition(sorted, k)
                if (t.qtyE8 == before.qtyE8) continue // a close takes all of B; not a partial sell
                partialSells++
                val bigQ = BigInteger.valueOf(before.qtyE8)
                val bq = BigInteger.valueOf(before.basisMinor) * BigInteger.valueOf(t.qtyE8)
                if (bq > longMax) bigPartialSells++
                val costOut = BigInteger.valueOf(proceeds(t)) - BigInteger.valueOf(realizedOf(realizedById, t.id))
                val diff2 = (costOut * bigQ - bq).abs().shiftLeft(1)
                assertTrue("2·|costOut·Q − B·q| ≤ Q (costOut $costOut, B ${before.basisMinor}, q ${t.qtyE8}, Q $bigQ)", diff2 <= bigQ)
                if (diff2 == bigQ) {
                    assertTrue("a tie rounds away from zero", costOut * bigQ > bq)
                }
            }
        }
        assertTrue("partial sells were checked ($partialSells)", partialSells >= 100)
        assertTrue("some partial sells had B·q > Long.MAX ($bigPartialSells)", bigPartialSells >= 10)
    }

    @Test
    fun `M7-2_13 any permutation of the input gives the same result`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val g = generate(rnd)
            val original = replay(g.trades)
            assertTrue("replay never throws", original != null)
            assertEquals(original, replay(g.trades.shuffled(rnd)))
            assertEquals(original, replay(g.trades.reversed()))
        }
    }

    // ---------- added cases (not in the matrix): precondition guards ----------

    @Test
    fun `M7-2_17 (added) a trade TradeMath would reject is a programmer error`() {
        val badBuy = trade(1, BUY, "2026-12-01 10:00", 1, 500_000) // gross rounds to 0
        val badSellFee = listOf(
            trade(1, BUY, "2026-12-01 10:00", one, 100_000_000),
            trade(2, SELL, "2026-12-02 10:00", one, 100_000_000, fee = 101), // fee > gross 100
        )
        val zeroDividend = trade(1, DIVIDEND, "2026-12-01 10:00", 0)
        for ((name, input) in listOf("gross 0" to listOf(badBuy), "fee > gross" to badSellFee, "dividend qty 0" to listOf(zeroDividend))) {
            try {
                PositionReplay.of(input)
                fail("$name: expected IllegalArgumentException")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }
}
