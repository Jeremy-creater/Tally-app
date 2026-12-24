package app.tally.core.invest

import app.tally.core.invest.InvestTradeGen.ONE
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WI-3 R01-R10, P1-P3: PositionReplay with OPENING. */
class OpeningReplayTest {
    private fun op(id: Long, time: String, qtyE8: Long, gross: Long, fee: Long, price: Long = 0, sec: Long = 1) =
        Trade(id, sec, OPENING, at(time), qtyE8, price, fee, gross)

    private fun sell(id: Long, time: String, qtyE8: Long, price: Long, fee: Long = 0) =
        Trade(id, 1, SELL, at(time), qtyE8, price, fee)

    private fun buy(id: Long, time: String, qtyE8: Long, price: Long, fee: Long = 0) =
        Trade(id, 1, BUY, at(time), qtyE8, price, fee)

    private fun pos(trades: List<Trade>): Position = (PositionReplay.of(trades) as ReplayResult.Ok).position

    private val o1 = op(1, "2026-01-01 00:00", 100 * ONE, 100_000, 500)

    @Test
    fun `WI-3-R01 only an opening`() {
        assertEquals(Position(100 * ONE, 100_500, 100_500, 0, emptyList(), false, 1_000_000_000), pos(listOf(o1)))
    }

    @Test
    fun `WI-3-R02 partial sell after opening averages 10_05`() {
        val p = pos(listOf(o1, sell(2, "2026-03-01 10:00", 40 * ONE, 1_200_000_000)))
        assertEquals(Position(60 * ONE, 52_500, 60_300, 7_800, listOf(SellRealized(2, 7_800)), false, 1_200_000_000), p)
    }

    @Test
    fun `WI-3-R03 sell everything`() {
        val p = pos(listOf(o1, sell(2, "2026-03-01 10:00", 100 * ONE, 900_000_000, 100)))
        assertEquals(Position(0, 0, 0, -10_600, listOf(SellRealized(2, -10_600)), true, 900_000_000), p)
    }

    @Test
    fun `WI-3-R04 two openings accumulate`() {
        val p = pos(listOf(o1, op(2, "2026-01-01 00:00", 50 * ONE, 80_000, 200)))
        assertEquals(Position(150 * ONE, 180_700, 180_700, 0, emptyList(), false, 1_600_000_000), p)
    }

    @Test
    fun `WI-3-R05 opening then buy then sell`() {
        val p = pos(listOf(o1, buy(2, "2026-02-01 10:00", 50 * ONE, 1_200_000_000, 100), sell(3, "2026-04-01 10:00", 30 * ONE, 1_100_000_000)))
        assertEquals(Position(120 * ONE, 127_600, 128_480, 880, listOf(SellRealized(3, 880)), false, 1_100_000_000), p)
    }

    @Test
    fun `WI-3-R06 indivisible cost has no per-unit rounding error`() {
        val p = pos(listOf(op(1, "2026-01-01 00:00", 30_000 * ONE, 100_000, 0)))
        assertEquals(100_000L, p.netInvestedMinor)
        assertEquals(100_000L, p.basisMinor)
        assertEquals(100L, pos(listOf(op(1, "2026-01-01 00:00", 3 * ONE, 100, 0))).netInvestedMinor)
    }

    @Test
    fun `WI-3-R07 the opening price column is irrelevant`() {
        val results = listOf(0L, 1_000_000_000L, 7_777_777_700L).map { price ->
            val o = o1.copy(priceE8 = price)
            Pair(pos(listOf(o, sell(2, "2026-03-01 10:00", 40 * ONE, 1_200_000_000))), pos(listOf(o)))
        }
        assertEquals(results[0], results[1])
        assertEquals(results[0], results[2])
        assertEquals(1_000_000_000L, results[2].second.lastTradePriceE8)
    }

    @Test
    fun `WI-3-R08 sells before the opening or beyond it are reported`() {
        assertEquals(
            SellExceedsHolding(2, 0, ONE),
            PositionReplay.of(listOf(sell(2, "2025-12-31 23:59", ONE, 100_000_000), o1)),
        )
        assertEquals(
            SellExceedsHolding(2, 100 * ONE, 100 * ONE + 1),
            PositionReplay.of(listOf(o1, sell(2, "2026-03-01 10:00", 100 * ONE + 1, 100_000_000))),
        )
        assertTrue(pos(listOf(o1, sell(2, "2026-03-01 10:00", 100 * ONE, 100_000_000))).closed)
    }

    @Test
    fun `WI-3-R09 same minute ties follow id and input order does not matter`() {
        val a = listOf(op(5, "2026-03-01 10:00", 10 * ONE, 1_000, 0), sell(9, "2026-03-01 10:00", ONE, 10_000_000))
        assertTrue(PositionReplay.of(a) is ReplayResult.Ok)
        assertEquals(PositionReplay.of(a), PositionReplay.of(a.reversed()))
        val b = listOf(sell(5, "2026-03-01 10:00", ONE, 10_000_000), op(9, "2026-03-01 10:00", 10 * ONE, 1_000, 0))
        assertEquals(SellExceedsHolding(5, 0, ONE), PositionReplay.of(b))
        assertEquals(PositionReplay.of(b), PositionReplay.of(b.reversed()))
    }

    @Test
    fun `WI-3-R10 an opening counts toward a later dividend quantity`() {
        val p = pos(listOf(o1, Trade(2, 1, DIVIDEND, at("2026-02-01 10:00"), 10 * ONE, 0, 0)))
        assertEquals(110 * ONE, p.qtyE8)
        assertEquals(100_500L, p.netInvestedMinor)
        assertEquals(100_500L, p.basisMinor)
    }

    /** A valid sequence: 0-2 openings, then random buys / dividends / sells that never oversell. */
    private fun sequence(rnd: Random): List<Trade> {
        val out = mutableListOf<Trade>()
        var held = 0L
        var id = 1L
        var minute = 0
        fun time() = at("2026-06-01 10:00") + (minute++) * 60_000L
        repeat(rnd.nextInt(0, 3)) {
            val q = rnd.nextLong(1, 1_000_000_000_000L)
            out += Trade(id++, 1, OPENING, time(), q, rnd.nextLong(0, 1000), rnd.nextLong(0, 501), rnd.nextLong(1, 1_000_000_000L))
            held += q
        }
        repeat(rnd.nextInt(0, 8)) {
            when (rnd.nextInt(3)) {
                0 -> {
                    val q = rnd.nextLong(1, 10_000_000_000L)
                    out += Trade(id++, 1, BUY, time(), q, rnd.nextLong(10_000, 1_000_000_000L), rnd.nextLong(0, 501))
                    held += q
                }
                1 -> {
                    val q = rnd.nextLong(1, 10_000_000_000L)
                    out += Trade(id++, 1, DIVIDEND, time(), q, 0, 0)
                    held += q
                }
                else -> if (held > 0) {
                    val q = if (rnd.nextInt(3) == 0) held else rnd.nextLong(1, held + 1)
                    val price = rnd.nextLong(10_000, 1_000_000_000L)
                    val g = TradeMath.gross(q, price)
                    if (g is app.tally.core.money.MoneyResult.Ok && g.value > 0) {
                        out += Trade(id++, 1, SELL, time(), q, price, rnd.nextLong(0, minOf(500L, g.value) + 1))
                        held -= q
                    }
                }
            }
        }
        return out
    }

    @Test
    fun `WI-3-P1 cost conservation and quantity conservation`() {
        val rnd = Random(1216)
        repeat(500) {
            val trades = sequence(rnd)
            val p = pos(trades)
            var costIn = 0L
            var back = 0L
            var qty = 0L
            for (t in trades) {
                val a = (TradeMath.amounts(t.type, t.qtyE8, t.priceE8, t.feeMinor, gross = t.gross) as TradeAmountsResult.Ok).amounts
                costIn += a.cost
                if (t.type == SELL) {
                    qty -= t.qtyE8
                    back += a.proceeds - p.sells.first { s -> s.tradeId == t.id }.realizedMinor
                } else qty += t.qtyE8
            }
            assertEquals(costIn, p.basisMinor + back)
            assertEquals(qty, p.qtyE8)
            if (p.closed) assertTrue(p.netInvestedMinor == 0L && p.basisMinor == 0L)
        }
    }

    @Test
    fun `WI-3-P2 input order and double replay`() {
        val rnd = Random(77)
        repeat(300) {
            val trades = sequence(rnd)
            val r = PositionReplay.of(trades)
            assertEquals(r, PositionReplay.of(trades.shuffled(Random(it))))
            assertEquals(r, PositionReplay.of(trades))
        }
    }

    @Test
    fun `WI-3-P3 splitting an opening changes nothing`() {
        val rnd = Random(5)
        repeat(300) {
            val trades = sequence(rnd)
            val first = trades.firstOrNull { it.type == OPENING } ?: return@repeat
            // (b) split one opening in two
            val q1 = if (first.qtyE8 > 1) first.qtyE8 / 2 else return@repeat
            val g1 = first.gross / 2
            if (g1 == 0L) return@repeat
            val f1 = first.feeMinor / 2
            val a = first.copy(qtyE8 = q1, gross = g1, feeMinor = f1)
            val b = first.copy(id = 10_000, qtyE8 = first.qtyE8 - q1, gross = first.gross - g1, feeMinor = first.feeMinor - f1)
            val split = trades.filter { it.id != first.id } + a + b
            val whole = pos(trades)
            val sp = (PositionReplay.of(split) as ReplayResult.Ok).position
            assertEquals(whole.copy(lastTradePriceE8 = null), sp.copy(lastTradePriceE8 = null))
        }
    }

    @Test
    fun `WI-3-P3a opening equals a buy when quantity times price equals the gross`() {
        // 100 sh at 10.00 -> gross exactly 100_000
        val asOpening = listOf(op(1, "2026-01-01 00:00", 100 * ONE, 100_000, 500), sell(2, "2026-03-01 10:00", 40 * ONE, 1_200_000_000))
        val asBuy = listOf(buy(1, "2026-01-01 00:00", 100 * ONE, 1_000_000_000, 500), sell(2, "2026-03-01 10:00", 40 * ONE, 1_200_000_000))
        assertEquals(pos(asBuy), pos(asOpening))
    }
}
