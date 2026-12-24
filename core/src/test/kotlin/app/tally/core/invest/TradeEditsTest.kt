package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestTradeGen.NOW
import app.tally.core.invest.InvestTradeGen.ONE
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeChange.Delete
import app.tally.core.invest.TradeChange.Insert
import app.tally.core.invest.TradeChange.Update
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TradeEditsTest {

    private fun trade(
        id: Long,
        type: TradeType,
        time: String,
        units: Long,
        priceE8: Long = 1_000_000,
        fee: Long = 0,
        security: Long = 1,
    ) = Trade(id, security, type, at(time), units * ONE, if (type == DIVIDEND) 0 else priceE8, fee)

    /** Any thrown exception becomes null, so the assertion (not the exception) fails the test. */
    private fun check(
        current: List<Trade>,
        change: TradeChange,
        securities: Map<Long, InvestCurrency>,
        now: Long = NOW,
    ): TradeEditResult? = runCatching { TradeEdits.check(current, change, now, securities) }.getOrNull()

    private fun oversell(id: Long, availableE8: Long, wantedE8: Long, time: String) =
        TradeEditResult.Oversell(SellExceedsHolding(id, availableE8, wantedE8), at(time))

    private val ok = TradeEditResult.Ok

    /** Independent application of a change to a list (the oracle side). */
    private fun apply(current: List<Trade>, change: TradeChange): List<Trade> = when (change) {
        is Insert -> current + change.trade
        is Update -> current.map { if (it.id == change.trade.id) change.trade else it }
        is Delete -> current.filter { it.id != change.tradeId }
    }

    private fun positionOf(trades: List<Trade>, security: Long): Position {
        val r = PositionReplay.of(trades.filter { it.securityId == security })
        assertTrue("security $security replays: $r", r is ReplayResult.Ok)
        return (r as ReplayResult.Ok).position
    }

    private val cny = mapOf(1L to CNY, 2L to CNY)

    // ---------- examples ----------

    @Test
    fun `M7-3_01 insert examples`() {
        val current = listOf(trade(1, BUY, "2026-12-01 10:00", 10), trade(2, SELL, "2026-12-05 10:00", 4))
        assertEquals("(a)", ok, check(current, Insert(trade(3, SELL, "2026-12-06 10:00", 6)), cny))
        assertEquals(
            "(b)",
            oversell(3, 600_000_000, 700_000_000, "2026-12-06 10:00"),
            check(current, Insert(trade(3, SELL, "2026-12-06 10:00", 7)), cny),
        )
        assertEquals(
            "(c) the existing later sell fails",
            oversell(2, 300_000_000, 400_000_000, "2026-12-05 10:00"),
            check(current, Insert(trade(3, SELL, "2026-12-03 10:00", 7)), cny),
        )
    }

    @Test
    fun `M7-3_02 backdating a sell before the buy it depends on is rejected`() {
        val current = listOf(trade(1, BUY, "2026-12-01 10:00", 10), trade(2, SELL, "2026-12-05 10:00", 5))
        assertEquals(
            oversell(2, 0, 500_000_000, "2026-11-30 10:00"),
            check(current, Update(trade(2, SELL, "2026-11-30 10:00", 5)), cny),
        )
    }

    @Test
    fun `M7-3_03 deleting a buy that a later sell needs`() {
        val b1 = trade(1, BUY, "2026-12-01 10:00", 10)
        val b3 = trade(3, BUY, "2026-12-02 10:00", 5)
        val s12 = trade(2, SELL, "2026-12-05 10:00", 12)
        assertEquals("(a)", oversell(2, 500_000_000, 1_200_000_000, "2026-12-05 10:00"), check(listOf(b1, b3, s12), Delete(1), cny))
        assertEquals("(b)", oversell(2, 1_000_000_000, 1_200_000_000, "2026-12-05 10:00"), check(listOf(b1, b3, s12), Delete(3), cny))
        val s5 = trade(2, SELL, "2026-12-05 10:00", 5)
        assertEquals("(c)", ok, check(listOf(b1, b3, s5), Delete(3), cny))
    }

    @Test
    fun `M7-3_04 moving a trade to another security re-checks both`() {
        val current = listOf(
            trade(1, BUY, "2026-12-01 10:00", 10, security = 1),
            trade(2, SELL, "2026-12-05 10:00", 4, security = 1),
            trade(5, BUY, "2026-12-01 10:00", 1, security = 2),
        )
        assertEquals(
            "(a) the old security fails",
            oversell(2, 0, 400_000_000, "2026-12-05 10:00"),
            check(current, Update(trade(1, BUY, "2026-12-01 10:00", 10, security = 2)), cny),
        )
        assertEquals(
            "(b) the new security fails",
            oversell(2, 100_000_000, 400_000_000, "2026-12-05 10:00"),
            check(current, Update(trade(2, SELL, "2026-12-05 10:00", 4, security = 2)), cny),
        )
        assertEquals("(c)", ok, check(current, Update(trade(5, BUY, "2026-12-01 10:00", 1, security = 1)), cny))
    }

    @Test
    fun `M7-3_05 lowering a buy's quantity below a later sell`() {
        val current = listOf(trade(1, BUY, "2026-12-01 10:00", 10), trade(2, SELL, "2026-12-05 10:00", 8))
        assertEquals(
            "qty 7",
            oversell(2, 700_000_000, 800_000_000, "2026-12-05 10:00"),
            check(current, Update(trade(1, BUY, "2026-12-01 10:00", 7)), cny),
        )
        assertEquals("qty 8", ok, check(current, Update(trade(1, BUY, "2026-12-01 10:00", 8)), cny))
    }

    @Test
    fun `M7-3_06 when two securities fail, the earliest failing trade is named`() {
        // A = 1, B = 2 (both CNY). Moving A's buy id 2 to B as a SELL makes both fail.
        fun scenario(aSellId: Long, aSellTime: String, bSellId: Long, bSellTime: String): List<Trade> = listOf(
            trade(1, BUY, "2026-12-01 10:00", 5, security = 1),
            trade(2, BUY, "2026-12-02 10:00", 5, security = 1),
            trade(aSellId, SELL, aSellTime, 8, security = 1),
            trade(3, BUY, "2026-12-01 10:00", 10, security = 2),
            trade(bSellId, SELL, bSellTime, 6, security = 2),
        )
        val move = Update(trade(2, SELL, "2026-12-02 10:00", 5, security = 2))
        // (a) the matrix case: A fails at id 9 (12-07), B fails at id 4 (12-03) → id 4
        assertEquals(
            "(a)",
            oversell(4, 500_000_000, 600_000_000, "2026-12-03 10:00"),
            check(scenario(9, "2026-12-07 10:00", 4, "2026-12-03 10:00"), move, cny),
        )
        // (b) added: ids swapped, so "smallest id" would be wrong: A fails at id 4 (12-07), B at id 9 (12-03) → id 9
        assertEquals(
            "(b)",
            oversell(9, 500_000_000, 600_000_000, "2026-12-03 10:00"),
            check(scenario(4, "2026-12-07 10:00", 9, "2026-12-03 10:00"), move, cny),
        )
        // (c) added: both fail at the same minute → the smaller id (4, in A) wins
        assertEquals(
            "(c)",
            oversell(4, 500_000_000, 800_000_000, "2026-12-07 10:00"),
            check(scenario(4, "2026-12-07 10:00", 9, "2026-12-07 10:00"), move, cny),
        )
    }

    @Test
    fun `M7-3_07 a future time is rejected, now itself is allowed`() {
        val now = at("2026-12-11 10:00") + 30_000
        val current = listOf(
            trade(1, BUY, "2026-12-01 10:00", 10),
            trade(2, BUY, "2026-12-12 09:00", 1), // legacy row stored in the future
        )
        assertEquals("insert at 10:00", ok, check(current, Insert(trade(3, BUY, "2026-12-11 10:00", 1)), cny, now))
        assertEquals("insert at 10:01", TradeEditResult.FutureTime, check(current, Insert(trade(3, BUY, "2026-12-11 10:01", 1)), cny, now))
        assertEquals("update to 10:01", TradeEditResult.FutureTime, check(current, Update(trade(1, BUY, "2026-12-11 10:01", 10)), cny, now))
        assertEquals("delete has no time check", ok, check(current, Delete(2), cny, now))
    }

    @Test
    fun `M7-3_14 changing a trade's type is checked with the new type`() {
        val current = listOf(
            trade(1, BUY, "2026-12-01 10:00", 10, priceE8 = 500_000_000),
            trade(2, SELL, "2026-12-05 10:00", 8, priceE8 = 600_000_000),
        )
        // (a)
        assertEquals(
            "(a)",
            oversell(1, 0, 1_000_000_000, "2026-12-01 10:00"),
            check(current, Update(trade(1, SELL, "2026-12-01 10:00", 10, priceE8 = 500_000_000)), cny),
        )
        // (b)
        val b = Update(trade(2, BUY, "2026-12-05 10:00", 8, priceE8 = 600_000_000))
        assertEquals("(b)", ok, check(current, b, cny))
        assertEquals(
            "(b) replay",
            Position(1_800_000_000, 9_800, 9_800, 0, emptyList(), false, 600_000_000),
            positionOf(apply(current, b), 1),
        )
        // (c) a change to DIVIDEND clears price and fee (L1)
        val c = Update(trade(2, DIVIDEND, "2026-12-05 10:00", 8))
        assertEquals("(c)", ok, check(current, c, cny))
        assertEquals(
            "(c) replay",
            Position(1_800_000_000, 5_000, 5_000, 0, emptyList(), false, 500_000_000),
            positionOf(apply(current, c), 1),
        )
        // (d)
        val d = Update(trade(1, DIVIDEND, "2026-12-01 10:00", 10))
        assertEquals("(d)", ok, check(current, d, cny))
        assertEquals(
            "(d) replay",
            Position(200_000_000, -4_800, 0, 4_800, listOf(SellRealized(2, 4_800)), false, 600_000_000),
            positionOf(apply(current, d), 1),
        )
    }

    @Test
    fun `M7-3_15 a trade cannot move to a security of another currency`() {
        // S = 1 (CNY), U = 2 (USD), U2 = 3 (USD), V = 4 (CNY), W = 5 (USDT)
        val secs = mapOf(1L to CNY, 2L to USD, 3L to USD, 4L to CNY, 5L to USDT)
        val current = listOf(
            trade(1, BUY, "2026-12-01 10:00", 10, security = 1),
            trade(2, SELL, "2026-12-05 10:00", 4, security = 1),
            trade(7, BUY, "2026-12-02 10:00", 1, security = 3),
            trade(5, BUY, "2026-12-01 10:00", 10, security = 4),
        )
        assertEquals(
            "(a) currency checked before the replay",
            TradeEditResult.CurrencyMismatch(1, CNY, USD),
            check(current, Update(trade(1, BUY, "2026-12-01 10:00", 10, security = 2)), secs),
        )
        assertEquals(
            "(b)",
            TradeEditResult.CurrencyMismatch(2, CNY, USD),
            check(current, Update(trade(2, SELL, "2026-12-05 10:00", 4, security = 2)), secs),
        )
        assertEquals(
            "(c) USDT is not USD",
            TradeEditResult.CurrencyMismatch(7, USD, USDT),
            check(current, Update(trade(7, BUY, "2026-12-02 10:00", 1, security = 5)), secs),
        )
        val d = Update(trade(2, SELL, "2026-12-05 10:00", 4, security = 4))
        assertEquals("(d)", ok, check(current, d, secs))
        assertEquals("(d) S keeps 10", 1_000_000_000L, positionOf(apply(current, d), 1).qtyE8)
        assertEquals("(d) V goes to 6", 600_000_000L, positionOf(apply(current, d), 4).qtyE8)
        assertEquals(
            "(e) same currency, the replay decides",
            oversell(2, 0, 400_000_000, "2026-12-05 10:00"),
            check(current, Update(trade(1, BUY, "2026-12-01 10:00", 10, security = 4)), secs),
        )
    }

    @Test
    fun `M7-3_17 (added) changes that name a missing trade or security are programmer errors`() {
        val current = listOf(trade(1, BUY, "2026-12-01 10:00", 10))
        val bad = listOf(
            "update unknown id" to Update(trade(9, BUY, "2026-12-01 10:00", 1)),
            "delete unknown id" to Delete(9),
            "insert duplicate id" to Insert(trade(1, BUY, "2026-12-02 10:00", 1)),
            "security without a currency" to Update(trade(1, BUY, "2026-12-01 10:00", 10, security = 99)),
        )
        for ((name, change) in bad) {
            try {
                TradeEdits.check(current, change, NOW, cny)
                fail("$name: expected IllegalArgumentException")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    // ---------- properties ----------

    private val threeSecs = listOf(1L, 2L, 3L)

    @Test
    fun `M7-3_08 inserting a buy or dividend anywhere keeps a valid sequence valid`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val large = rnd.nextBoolean()
            val secs = threeSecs.take(rnd.nextInt(1, 4))
            val current = InvestTradeGen.accepted(rnd, secs, large)
            val type = if (rnd.nextBoolean()) BUY else DIVIDEND
            val sec = secs[rnd.nextInt(secs.size)]
            val freshId = (current.maxOfOrNull { it.id } ?: 0) + rnd.nextLong(1, 5)
            var t: Trade? = null
            while (t == null) {
                val q = InvestTradeGen.qty(rnd, large)
                val p = if (type == DIVIDEND) 0 else InvestTradeGen.price(rnd, large)
                val f = if (type == DIVIDEND) 0 else rnd.nextLong(0, 501)
                if (InvestTradeGen.amountsOk(type, q, p, f)) {
                    t = Trade(freshId, sec, type, InvestTradeGen.minutes[rnd.nextInt(8)], q, p, f)
                }
            }
            assertEquals("insert $t into $current", ok, check(current, Insert(t), cny + (3L to CNY)))
        }
    }

    @Test
    fun `M7-3_09 deleting a sell never invalidates a valid sequence`(): Unit = runBlocking {
        var tried = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val current = InvestTradeGen.accepted(rnd, threeSecs.take(rnd.nextInt(1, 4)), rnd.nextBoolean())
            val sells = current.filter { it.type == SELL }
            if (sells.isEmpty()) return@checkAll
            tried++
            val victim = sells[rnd.nextInt(sells.size)]
            assertEquals("delete ${victim.id} from $current", ok, check(current, Delete(victim.id), cny + (3L to CNY)))
        }
        assertTrue("enough sequences had a sell ($tried)", tried >= 500)
    }

    @Test
    fun `M7-3_10 an update followed by its inverse restores every Position`(): Unit = runBlocking {
        val secs = mapOf(1L to CNY, 2L to CNY, 3L to USD)
        var generated = 0
        var kept = 0
        var keptTypeChange = 0
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val rnd = Random(seed)
            val large = rnd.nextBoolean()
            val current = InvestTradeGen.accepted(rnd, secs.keys.toList(), large, maxPerSecurity = 8)
            if (current.isEmpty()) return@checkAll // the generator may skip every draw
            val original = current[rnd.nextInt(current.size)]
            val changed = InvestTradeGen.mutate(rnd, original, secs.keys.toList(), large) ?: return@checkAll
            generated++
            val r = check(current, Update(changed), secs)
            assertTrue("check never throws", r != null)
            if (r != ok) return@checkAll
            kept++
            if (changed.type != original.type) keptTypeChange++
            val edited = apply(current, Update(changed))
            assertEquals("the inverse is Ok", ok, check(edited, Update(original), secs))
            val restored = apply(edited, Update(original))
            for (s in secs.keys) {
                assertEquals("security $s restored", positionOf(current, s), positionOf(restored, s))
            }
        }
        assertTrue("≥ 30% of updates Ok ($kept / $generated)", kept * 10 >= generated * 3)
        assertTrue("≥ 10% of kept updates change the type ($keptTypeChange / $kept)", keptTypeChange * 10 >= kept)
    }

    /** Independent oracle for M7-3.11: currency rule first, then replay of every affected security. */
    private fun expected(current: List<Trade>, change: TradeChange, secs: Map<Long, InvestCurrency>): TradeEditResult {
        val affected = mutableSetOf<Long>()
        when (change) {
            is Insert -> affected += change.trade.securityId
            is Update -> {
                val old = current.first { it.id == change.trade.id }
                val from = secs.getValue(old.securityId)
                val to = secs.getValue(change.trade.securityId)
                if (from != to) return TradeEditResult.CurrencyMismatch(old.id, from, to)
                affected += old.securityId
                affected += change.trade.securityId
            }
            is Delete -> affected += current.first { it.id == change.tradeId }.securityId
        }
        val edited = apply(current, change)
        val failures = affected.mapNotNull { s -> PositionReplay.of(edited.filter { it.securityId == s }) as? SellExceedsHolding }
        val first = failures.minWithOrNull(compareBy({ f -> edited.first { it.id == f.tradeId }.occurredAt }, { it.tradeId }))
            ?: return ok
        return TradeEditResult.Oversell(first, edited.first { it.id == first.tradeId }.occurredAt)
    }

    @Test
    fun `M7-3_11 the check agrees with replay and the currency rule`(): Unit = runBlocking {
        val secs = mapOf(1L to CNY, 2L to CNY, 3L to USD, 4L to USDT)
        val ids = secs.keys.toList()
        var updates = 0
        var crossCurrency = 0
        var rejectedByReplay = 0
        var total = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val large = rnd.nextBoolean()
            val current = InvestTradeGen.accepted(rnd, ids, large, maxPerSecurity = 8)
            if (current.isEmpty()) return@checkAll // the generator may skip every draw
            val change: TradeChange = when (rnd.nextInt(3)) {
                0 -> {
                    val type = TradeType.entries[rnd.nextInt(3)]
                    val base = Trade(
                        (current.maxOf { it.id }) + 1, ids[rnd.nextInt(ids.size)], type,
                        InvestTradeGen.minutes[rnd.nextInt(8)], 1, 100, 0,
                    )
                    val t = InvestTradeGen.mutate(rnd, base, ids, large)?.copy(id = base.id) ?: return@checkAll
                    Insert(t)
                }
                1 -> {
                    val original = current[rnd.nextInt(current.size)]
                    val t = InvestTradeGen.mutate(rnd, original, ids, large) ?: return@checkAll
                    updates++
                    if (secs[t.securityId] != secs[original.securityId]) crossCurrency++
                    Update(t)
                }
                else -> Delete(current[rnd.nextInt(current.size)].id)
            }
            total++
            val want = expected(current, change, secs)
            if (want is TradeEditResult.Oversell) rejectedByReplay++
            assertEquals("$change on $current", want, check(current, change, secs))
        }
        assertTrue("≥ 10% of updates cross currencies ($crossCurrency / $updates)", crossCurrency * 10 >= updates)
        assertTrue("some changes rejected by replay ($rejectedByReplay / $total)", rejectedByReplay * 20 >= total)
    }
}
