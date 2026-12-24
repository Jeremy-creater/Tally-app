package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.PositionReplay
import app.tally.core.invest.ReplayResult
import app.tally.core.invest.SellExceedsHolding
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeDraftError
import app.tally.core.invest.TradeDraftField
import app.tally.core.invest.TradeEditResult
import app.tally.core.invest.TradeAmountError
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 投资仓库：期初持仓的存、改、删和提醒查询（F14-2、F14-3，WI-4）。内存库，全部假数据。
 * 时钟固定在 2026-12-11 10:00（上海）。
 */
@RunWith(AndroidJUnit4::class)
class InvestOpeningRepositoryTest {
    private var now = at("2026-12-11 10:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private suspend fun newSecurity(portfolio: String = "A股", name: String = "某基金"): Long {
        val p = okId(repo.createPortfolio(portfolio, CNY))
        return okId(repo.createSecurity(p, name))
    }

    private fun opening(s: Long?, qty: String, gross: String, fee: String = "0", time: String = "2026-01-01 00:00") =
        draft(OPENING, s, qty, "", fee, time, gross)

    private fun oversell(tradeId: Long, availableE8: Long, wantedE8: Long, time: String) =
        TradeResult.Refused(TradeEditResult.Oversell(SellExceedsHolding(tradeId, availableE8, wantedE8), at(time)))

    /** 100 份 成本 1000 手续费 5 的期初，再卖 40 份 @12。 */
    private suspend fun openingThenSell(s: Long): Pair<Long, Long> {
        val o = savedId(repo.saveTrade(opening(s, "100", "1000", "5")))
        val sell = savedId(repo.saveTrade(draft(SELL, s, "40", "12", "0", "2026-03-01 10:00")))
        return o to sell
    }

    @Test
    fun `WI-4-01 schema premise - type is TEXT, no CHECK, version 10`() {
        val dir = File(System.getProperty("user.dir"), "schemas/app.tally.data.TallyDatabase")
        val json = File(dir, "8.json").readText()
        val table = json.substringAfter("\"tableName\": \"invest_trade\"").substringBefore("\"indices\"")
        val create = table.substringAfter("\"createSql\": \"").substringBefore("\",\n")
        assertTrue(create, "`type` TEXT NOT NULL" in create)
        assertFalse(create, "CHECK" in create.uppercase())
        val typeField = table.substringAfter("\"fieldPath\": \"type\"").substringBefore("}")
        assertTrue(typeField, "\"affinity\": \"TEXT\"" in typeField)
        assertEquals(11, db.openHelper.readableDatabase.version)
    }

    @Test
    fun `WI-4-02 save opening stores the name text, display price and cost without fee`() = runBlocking {
        val s = newSecurity()
        val id = savedId(repo.saveTrade(opening(s, "100", "1000", "5")))
        assertEquals(listOf("$id|$s|OPENING|${at("2026-01-01 00:00")}|10000000000|1000000000|500|100000|"), tradeRows(db))
    }

    @Test
    fun `WI-4-03 indivisible cost is kept exactly`() = runBlocking {
        val s = newSecurity()
        val id = savedId(repo.saveTrade(opening(s, "30000", "1000.00")))
        assertEquals(listOf("$id|$s|OPENING|${at("2026-01-01 00:00")}|3000000000000|3333333|0|100000|"), tradeRows(db))
        val p = repo.snapshot().security(s).metrics.position
        assertEquals(3_000_000_000_000, p.qtyE8)
        assertEquals(100_000, p.netInvestedMinor)
        assertEquals(100_000, p.basisMinor)
    }

    @Test
    fun `WI-4-04 opening then sell matches the core example`() = runBlocking {
        val s = newSecurity()
        openingThenSell(s)
        val p = repo.snapshot().security(s).metrics.position
        assertEquals(6_000_000_000, p.qtyE8)
        assertEquals(52_500, p.netInvestedMinor)
        assertEquals(60_300, p.basisMinor)
        assertEquals(7_800, p.realizedTotalMinor)
        assertStoredReplays(db, s, "opening+sell")
    }

    @Test
    fun `WI-4-05 deleting the opening under a later sell is refused, db unchanged`() = runBlocking {
        val s = newSecurity()
        val (o, sell) = openingThenSell(s)
        assertRefusedUnchanged(db, oversell(sell, 0, 4_000_000_000, "2026-03-01 10:00")) { repo.deleteTrade(o) }
    }

    @Test
    fun `WI-4-06 shrinking the opening below the sold quantity is refused, exactly the sold quantity is fine`() = runBlocking {
        val s = newSecurity()
        val (o, sell) = openingThenSell(s)
        assertRefusedUnchanged(db, oversell(sell, 3_999_999_999, 4_000_000_000, "2026-03-01 10:00")) {
            repo.updateTrade(o, opening(s, "39.99999999", "1000", "5"))
        }
        assertEquals(TradeResult.Saved(o), repo.updateTrade(o, opening(s, "40", "1000", "5")))
        assertEquals("OPENING|${at("2026-01-01 00:00")}|4000000000|2500000000|500|100000", tradeRow(db, o))
    }

    @Test
    fun `WI-4-07 editing the opening cost changes realized profit`() = runBlocking {
        val s = newSecurity()
        val (o, _) = openingThenSell(s)
        assertEquals(TradeResult.Saved(o), repo.updateTrade(o, opening(s, "100", "2000", "5")))
        assertEquals("OPENING|${at("2026-01-01 00:00")}|10000000000|2000000000|500|200000", tradeRow(db, o))
        assertEquals(-32_200, repo.snapshot().security(s).metrics.position.realizedTotalMinor)
    }

    @Test
    fun `WI-4-08 invalid opening drafts write nothing`() = runBlocking {
        val s = newSecurity()
        val before = investDump(db)
        val r = repo.saveTrade(opening(s, "0", "0", "-1"))
        assertTrue(r is TradeResult.Invalid)
        assertEquals(setOf(TradeDraftField.QUANTITY, TradeDraftField.GROSS, TradeDraftField.FEE), (r as TradeResult.Invalid).errors.keys)
        val future = repo.saveTrade(opening(s, "1", "10", "0", "2026-12-11 10:01"))
        // time is checked against the ledger clock inside the transaction
        assertTrue(future.toString(), future is TradeResult.Refused || (future is TradeResult.Invalid && TradeDraftField.TIME in future.errors))
        assertEquals(before, investDump(db))
        assertEquals(0L, db.rawLong("SELECT COUNT(*) FROM invest_trade"))
    }

    @Test
    fun `WI-4-09 legacy rows written by 0_8_2 replay like core`() = runBlocking {
        val s = newSecurity()
        fun raw(type: String, t: String, qty: Long, price: Long, fee: Long, gross: Long) = db.openHelper.writableDatabase.execSQL(
            "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) VALUES (?, ?, ?, ?, ?, ?, ?, '')",
            arrayOf<Any?>(s, type, at(t), qty, price, fee, gross),
        )
        raw("BUY", "2026-01-15 10:00", 3_000_000, 7_690_000_000_000, 120, 230_700)
        raw("BUY", "2026-04-01 10:00", 4_000_000, 8_050_000_000_000, 120, 322_000)
        raw("SELL", "2026-10-08 10:00", 1_500_000, 9_120_000_000_000, 120, 136_800)
        raw("DIVIDEND", "2026-10-09 10:00", 100_000, 0, 0, 0)
        val p = repo.snapshot().security(s).metrics.position
        val core = (PositionReplay.of(storedTrades(db, s)) as ReplayResult.Ok).position
        assertEquals(core, p)
        assertEquals(5_600_000, p.qtyE8)
    }

    @Test
    fun `WI-4-09b legacy BUY and SELL cost comes from qty x price, never from gross`() = runBlocking {
        val s = newSecurity()
        fun raw(type: String, t: String, qty: Long, price: Long, fee: Long, gross: Long) = db.openHelper.writableDatabase.execSQL(
            "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) VALUES (?, ?, ?, ?, ?, ?, ?, '')",
            arrayOf<Any?>(s, type, at(t), qty, price, fee, gross),
        )
        raw("BUY", "2026-01-02 10:00", 10_000_000_000, 1_000_000_000, 500, 0)
        raw("BUY", "2026-01-03 10:00", 1_000_000_000, 1_234_000_000, 0, 12_341)
        raw("SELL", "2026-02-01 10:00", 4_000_000_000, 1_200_000_000, 0, 0)
        val p = repo.snapshot().security(s).metrics.position
        assertEquals(7_000_000_000, p.qtyE8)
        assertEquals(64_840, p.netInvestedMinor)
        assertEquals(71_807, p.basisMinor)
        assertEquals(6_967, p.realizedTotalMinor)
        val t = storedTrades(db, s)
        assertEquals(listOf(0L, 12_341L, 0L), t.map(Trade::gross))
        assertEquals((PositionReplay.of(t) as ReplayResult.Ok).position, p)
    }

    @Test
    fun `WI-3-V10-R an overflowing display price stores nothing`() = runBlocking {
        val s = newSecurity()
        val before = investDump(db)
        val r = repo.saveTrade(opening(s, "0.00000001", "100000000000.00"))
        assertTrue(r.toString(), r is TradeResult.Invalid)
        val problem = (r as TradeResult.Invalid).errors.getValue(TradeDraftField.GROSS)
        assertEquals(TradeDraftError.Amount(TradeAmountError.DisplayPriceOverflow), problem.error)
        assertEquals(before, investDump(db))
        val id = savedId(repo.saveTrade(opening(s, "0.00000001", "922.33")))
        assertEquals("OPENING|${at("2026-01-01 00:00")}|1|9223300000000000000|0|92233", tradeRow(db, id))
        assertEquals(0L, db.rawLong("SELECT COUNT(*) FROM invest_trade WHERE priceE8 <= 0 AND type = 'OPENING'"))
    }

    @Test
    fun `WI-4-10 concurrent opening and sell always leave a replayable ledger`() = runBlocking {
        repeat(5) {
            val s = newSecurity("组合$it", "标的$it")
            val results = listOf(
                async(Dispatchers.Default) { repo.saveTrade(opening(s, "10", "100")) },
                async(Dispatchers.Default) { repo.saveTrade(draft(SELL, s, "5", "11", "0", "2026-02-01 10:00")) },
            ).awaitAll()
            val rows = db.rawLong("SELECT COUNT(*) FROM invest_trade WHERE securityId = ?", s)
            assertEquals(results.count { it is TradeResult.Saved }.toLong(), rows)
            assertStoredReplays(db, s, "concurrent")
            repo.snapshot()
        }
    }

    @Test
    fun `WI-4-P1 opening round trip is lossless`() = runBlocking {
        val s = newSecurity()
        val rnd = Random(20261216)
        var n = 0
        repeat(40) { i ->
            val qtyText = BigDecimal(1L + (rnd.nextLong() and Long.MAX_VALUE) % 100_000_000_000_000L).movePointLeft(8).toPlainString()
            val grossCents = 1L + (rnd.nextLong() and Long.MAX_VALUE) % 100_000_000L
            val feeCents = (rnd.nextLong() and Long.MAX_VALUE) % 50_001L
            val grossText = BigDecimal(grossCents).movePointLeft(2).toPlainString()
            val feeText = BigDecimal(feeCents).movePointLeft(2).toPlainString()
            val r = repo.saveTrade(opening(s, qtyText, grossText, feeText, time = "2026-01-01 00:${"%02d".format(i)}"))
            if (r !is TradeResult.Saved) return@repeat // overflow of the display price: refused by design
            n++
            val qtyE8 = BigDecimal(qtyText).movePointRight(8).setScale(0, RoundingMode.UNNECESSARY).longValueExact()
            val row = tradeRow(db, r.id).split('|')
            assertEquals(listOf("OPENING", qtyE8, feeCents, grossCents), listOf(row[0], row[2].toLong(), row[4].toLong(), row[5].toLong()))
        }
        assertTrue("too few saved: $n", n >= 10)
        val dump = investDump(db)
        val p = repo.snapshot().security(s).metrics.position
        val rows = storedTrades(db, s)
        assertEquals(rows.sumOf { it.qtyE8 }, p.qtyE8)
        assertEquals(rows.sumOf { it.gross + it.feeMinor }, p.netInvestedMinor)
        val again = InvestRepository(db, { now }, Dispatchers.Default)
        assertEquals(p, again.snapshot().security(s).metrics.position)
        assertEquals(dump, investDump(db))
    }

    @Test
    fun `WI-4-R01 later-opening query is strict and per security`() = runBlocking {
        val s1 = newSecurity()
        val s2 = newSecurity("B组合", "别的")
        savedId(repo.saveTrade(opening(s1, "100", "1000")))
        assertTrue(repo.hasLaterOpening(s1, at("2025-12-31 23:59")))
        assertFalse(repo.hasLaterOpening(s1, at("2026-01-01 00:00")))
        assertFalse(repo.hasLaterOpening(s1, at("2026-01-02 10:00")))
        assertFalse(repo.hasLaterOpening(s2, at("2025-12-31 23:59")))
    }

    @Test
    fun `WI-4-R02 the reminder does not block saving`() = runBlocking {
        val s = newSecurity()
        savedId(repo.saveTrade(opening(s, "100", "1000")))
        savedId(repo.saveTrade(draft(BUY, s, "1", "10", "0", "2025-12-31 23:59")))
        assertEquals(2L, db.rawLong("SELECT COUNT(*) FROM invest_trade"))
        assertTrue(repo.hasLaterOpening(s, at("2025-12-31 23:59")))
    }

    @Test
    fun `WI-4-R03 the reminder can exclude the opening being edited`() = runBlocking {
        val s = newSecurity()
        val o = savedId(repo.saveTrade(opening(s, "100", "1000")))
        assertTrue(repo.hasLaterOpening(s, at("2025-12-31 23:59")))
        assertFalse(repo.hasLaterOpening(s, at("2025-12-31 23:59"), excludeId = o))
    }

    @Test
    fun `WI-4-R04 opening is not a buy and leaves other securities and types alone`() = runBlocking {
        val s1 = newSecurity()
        val s2 = newSecurity("B组合", "别的")
        savedId(repo.saveTrade(opening(s1, "100", "1000")))
        val b = savedId(repo.saveTrade(draft(BUY, s1, "10", "12", "0", "2026-02-01 10:00")))
        savedId(repo.saveTrade(draft(BUY, s2, "10", "12", "0", "2026-02-01 10:00")))
        val snap = repo.snapshot()
        assertEquals(1, snap.security(s1).trades.count { it.type == BUY })
        assertEquals(2, snap.security(s1).trades.size)
        val s2Before = snap.security(s2).metrics.position
        assertEquals(10 * ONE_E8, s2Before.qtyE8)
        assertEquals(12_000, s2Before.netInvestedMinor)
        // delete the opening: s1's BUY numbers equal the same BUY on its own
        val o = db.rawLong("SELECT id FROM invest_trade WHERE type = 'OPENING'")
        assertEquals(TradeResult.Deleted(o), repo.deleteTrade(o))
        val p = repo.snapshot().security(s1).metrics.position
        assertEquals(10 * ONE_E8, p.qtyE8)
        assertEquals(12_000, p.netInvestedMinor)
        assertEquals(listOf(b), repo.snapshot().security(s1).trades.map { it.id })
    }
}
