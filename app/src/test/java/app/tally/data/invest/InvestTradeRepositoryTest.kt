package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestInputError
import app.tally.core.invest.SellExceedsHolding
import app.tally.core.invest.TradeDraftError
import app.tally.core.invest.TradeDraftField
import app.tally.core.invest.TradeEditResult
import app.tally.core.invest.TradePreview
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 投资仓库：交易的记、改、删（M7-10.01～10.04、10.06、10.08、10.15、10.16）。内存库，全部假数据。
 * 时钟固定在 2026-12-11 10:00（上海）。
 */
@RunWith(AndroidJUnit4::class)
class InvestTradeRepositoryTest {
    private var now = at("2026-12-11 10:00")
    private val opened = mutableListOf<TallyDatabase>()

    private fun newDb(): TallyDatabase = inMemoryDb().also { opened += it }

    private val db = newDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)

    @After
    fun close() = opened.forEach { it.close() }

    private suspend fun security(repo: InvestRepository, portfolio: String, currency: app.tally.core.invest.InvestCurrency, name: String, code: String = ""): Long {
        val p = okId(repo.createPortfolio(portfolio, currency))
        return okId(repo.createSecurity(p, name, code))
    }

    private fun oversell(tradeId: Long, availableE8: Long, wantedE8: Long, time: String) =
        TradeResult.Refused(TradeEditResult.Oversell(SellExceedsHolding(tradeId, availableE8, wantedE8), at(time)))

    @Test
    fun `M7-10_01 save, read back and recompute the BTC example`() = runBlocking {
        val btc = security(repo, "组合C", USDT, "比特币", "BTC")
        val t1 = savedId(repo.saveTrade(draft(BUY, btc, "0.03", "76900", "1.20", "2026-01-15 10:00")))
        val t2 = savedId(repo.saveTrade(draft(BUY, btc, "0.04", "80500", "1.20", "2026-04-01 10:00")))
        val t3 = savedId(repo.saveTrade(draft(SELL, btc, "0.015", "91200", "1.20", "2026-10-08 10:00")))

        assertEquals(
            listOf(
                "$t1|$btc|BUY|${at("2026-01-15 10:00")}|3000000|7690000000000|120|230700|",
                "$t2|$btc|BUY|${at("2026-04-01 10:00")}|4000000|8050000000000|120|322000|",
                "$t3|$btc|SELL|${at("2026-10-08 10:00")}|1500000|9120000000000|120|136800|",
            ),
            tradeRows(db),
        )
        val position = repo.snapshot().security(btc).metrics.position
        assertEquals(5_500_000L, position.qtyE8)
        assertEquals(416_260L, position.netInvestedMinor)
        assertEquals(18_193L, position.realizedTotalMinor)
    }

    @Test
    fun `M7-10_02 a backdated buy is accepted and changes the later realized value`() = runBlocking {
        val s = security(repo, "组合A", CNY, "沪深300ETF", "510300")
        savedId(repo.saveTrade(draft(BUY, s, "10", "10", time = "2026-12-01 10:00")))
        savedId(repo.saveTrade(draft(SELL, s, "5", "12", time = "2026-12-05 10:00")))
        assertEquals(1_000L, repo.snapshot().security(s).metrics.position.realizedTotalMinor)

        savedId(repo.saveTrade(draft(BUY, s, "10", "20", time = "2026-11-20 10:00")))
        val position = repo.snapshot().security(s).metrics.position
        assertEquals(-1_500L, position.realizedTotalMinor)
        assertEquals(24_000L, position.netInvestedMinor)
        assertEquals(1_500_000_000L, position.qtyE8)
    }

    @Test
    fun `M7-10_03 refusals write nothing and name the failing trade`() = runBlocking {
        val s = security(repo, "组合A", CNY, "沪深300ETF")
        val buy = savedId(repo.saveTrade(draft(BUY, s, "10", "10", time = "2026-12-01 10:00")))
        val sell = savedId(repo.saveTrade(draft(SELL, s, "5", "12", time = "2026-12-05 10:00")))

        // (a) a new sell over the holding: the new trade is named
        assertRefusedUnchanged(db, oversell(TradePreview.NEW_ID, 500_000_000, 600_000_000, "2026-12-06 10:00")) {
            repo.saveTrade(draft(SELL, s, "6", "12", time = "2026-12-06 10:00"))
        }
        // (b) moving the sell before the buy
        assertRefusedUnchanged(db, oversell(sell, 0, 500_000_000, "2026-11-30 10:00")) {
            repo.updateTrade(sell, draft(SELL, s, "5", "12", time = "2026-11-30 10:00"))
        }
        assertEquals("SELL|${at("2026-12-05 10:00")}|500000000|1200000000|0|6000", tradeRow(db, sell))
        // (c) deleting the buy leaves the sell oversold
        assertRefusedUnchanged(db, oversell(sell, 0, 500_000_000, "2026-12-05 10:00")) { repo.deleteTrade(buy) }
        // (d) one minute after the clock
        assertRefusedUnchanged(db, TradeResult.Refused(TradeEditResult.FutureTime)) {
            repo.saveTrade(draft(BUY, s, "1", "10", time = "2026-12-11 10:01"))
        }
        assertEquals(2, tradeRows(db).size)
    }

    @Test
    fun `M7-10_03e an invalid draft is reported per field and writes nothing`() = runBlocking {
        val s = security(repo, "组合A", CNY, "沪深300ETF")
        val before = investDump(db)

        val bad = repo.saveTrade(draft(BUY, s, "", "abc", "-1", time = "2026-12-01 10:00"))
        assertTrue("$bad", bad is TradeResult.Invalid)
        val errors = (bad as TradeResult.Invalid).errors
        assertEquals(setOf(TradeDraftField.QUANTITY, TradeDraftField.PRICE, TradeDraftField.FEE), errors.keys)
        assertEquals(TradeDraftError.Input(InvestInputError.Empty), errors.getValue(TradeDraftField.QUANTITY).error)

        val noSecurity = repo.saveTrade(draft(BUY, null, "1", "1", time = "2026-12-01 10:00"))
        assertEquals(setOf(TradeDraftField.SECURITY), (noSecurity as TradeResult.Invalid).errors.keys)
        assertEquals(before, investDump(db))
    }

    @Test
    fun `M7-10_04 moving a trade to another security re-checks both`() = runBlocking {
        val a = security(repo, "组合A", CNY, "甲")
        val b = security(repo, "人民币2", CNY, "乙")
        val t1 = savedId(repo.saveTrade(draft(BUY, a, "10", "1", time = "2026-12-01 10:00")))
        val t2 = savedId(repo.saveTrade(draft(SELL, a, "4", "1", time = "2026-12-05 10:00")))
        val t5 = savedId(repo.saveTrade(draft(BUY, b, "1", "1", time = "2026-12-01 10:00")))

        // (a) the old security fails
        assertRefusedUnchanged(db, oversell(t2, 0, 400_000_000, "2026-12-05 10:00")) {
            repo.updateTrade(t1, draft(BUY, b, "10", "1", time = "2026-12-01 10:00"))
        }
        // (b) the new security fails
        assertRefusedUnchanged(db, oversell(t2, 100_000_000, 400_000_000, "2026-12-05 10:00")) {
            repo.updateTrade(t2, draft(SELL, b, "4", "1", time = "2026-12-05 10:00"))
        }
        // (c) allowed: the row moves
        assertEquals(TradeResult.Saved(t5), repo.updateTrade(t5, draft(BUY, a, "1", "1", time = "2026-12-01 10:00")))
        assertEquals(listOf("$a"), db.rawRows("SELECT securityId FROM invest_trade WHERE id = ?", t5))
        assertEquals(listOf("$a", "$a", "$a"), db.rawRows("SELECT securityId FROM invest_trade ORDER BY id"))
    }

    @Test
    fun `M7-10_06 editing a buy's price recomputes realized value and diluted cost`() = runBlocking {
        val s = security(repo, "组合A", CNY, "沪深300ETF")
        val buy = savedId(repo.saveTrade(draft(BUY, s, "100", "10", "0", "2026-12-01 10:00")))
        savedId(repo.saveTrade(draft(SELL, s, "40", "12", "0", "2026-12-05 10:00")))
        assertEquals(8_000L, repo.snapshot().security(s).metrics.position.realizedTotalMinor)

        assertEquals(TradeResult.Saved(buy), repo.updateTrade(buy, draft(BUY, s, "100", "11", "0", "2026-12-01 10:00")))
        assertEquals("BUY|${at("2026-12-01 10:00")}|10000000000|1100000000|0|110000", tradeRow(db, buy))
        val m = repo.snapshot().security(s).metrics
        assertEquals(4_000L, m.position.realizedTotalMinor)
        assertEquals(62_000L, m.position.netInvestedMinor)
        assertEquals(6_000_000_000L, m.position.qtyE8)
        assertEquals(1_033_333_333L, m.dilutedCostE8)
    }

    @Test
    fun `M7-10_08 a dividend is stored with price 0, fee 0 and gross 0`() = runBlocking {
        val s = security(repo, "组合A", CNY, "沪深300ETF")
        val id = savedId(repo.saveTrade(draft(DIVIDEND, s, "100", "5", "1", "2026-12-01 10:00")))
        assertEquals("DIVIDEND|${at("2026-12-01 10:00")}|10000000000|0|0|0", tradeRow(db, id))
    }

    /** M7-10.15 的初始数据：id1 BUY 10 @ 5 手续费 1（12-01），id2 SELL 8 @ 6（12-05）。 */
    private suspend fun typeFixture(repo: InvestRepository): Triple<Long, Long, Long> {
        val s = security(repo, "组合A", CNY, "沪深300ETF")
        val t1 = savedId(repo.saveTrade(draft(BUY, s, "10", "5", "1", "2026-12-01 10:00")))
        val t2 = savedId(repo.saveTrade(draft(SELL, s, "8", "6", "0", "2026-12-05 10:00")))
        return Triple(s, t1, t2)
    }

    @Test
    fun `M7-10_15ab updateTrade stores the new type, and a refused type change writes nothing`() = runBlocking {
        val (s, t1, t2) = typeFixture(repo)

        // (a) BUY → SELL at the start: oversold, nothing written, still a BUY
        assertRefusedUnchanged(db, oversell(t1, 0, 1_000_000_000, "2026-12-01 10:00")) {
            repo.updateTrade(t1, draft(SELL, s, "10", "5", "1", "2026-12-01 10:00"))
        }
        assertEquals("BUY", db.rawRows("SELECT type FROM invest_trade WHERE id = ?", t1).single())

        // (b) SELL → BUY
        assertEquals(TradeResult.Saved(t2), repo.updateTrade(t2, draft(BUY, s, "8", "6", "0", "2026-12-05 10:00")))
        assertEquals("BUY|${at("2026-12-05 10:00")}|800000000|600000000|0|4800", tradeRow(db, t2))
        assertEquals(1_800_000_000L, repo.snapshot().security(s).metrics.position.qtyE8)
    }

    @Test
    fun `M7-10_15cd a change to DIVIDEND clears price, fee and gross - changing back restores the rows`() = runBlocking {
        val (s, t1, _) = typeFixture(repo)
        val original = investDump(db)

        // (c) the price and fee fields still hold "5" and "1"
        assertEquals(TradeResult.Saved(t1), repo.updateTrade(t1, draft(DIVIDEND, s, "10", "5", "1", "2026-12-01 10:00")))
        assertEquals("DIVIDEND|${at("2026-12-01 10:00")}|1000000000|0|0|0", tradeRow(db, t1))
        val p = repo.snapshot().security(s).metrics.position
        assertEquals(200_000_000L, p.qtyE8)
        assertEquals(-4_800L, p.netInvestedMinor)
        assertEquals(4_800L, p.realizedTotalMinor)

        // (d) back to the original buy
        assertEquals(TradeResult.Saved(t1), repo.updateTrade(t1, draft(BUY, s, "10", "5", "1", "2026-12-01 10:00")))
        assertEquals("BUY|${at("2026-12-01 10:00")}|1000000000|500000000|100|5000", tradeRow(db, t1))
        assertEquals(original, investDump(db))
    }

    @Test
    fun `M7-10_16 a trade cannot move to a security of another currency`() = runBlocking {
        val p1 = okId(repo.createPortfolio("人民币", CNY))
        val p2 = okId(repo.createPortfolio("美股", USD))
        val p3 = okId(repo.createPortfolio("人民币2", CNY))
        val p4 = okId(repo.createPortfolio("加密", USDT))
        val sS = okId(repo.createSecurity(p1, "S"))
        val sU = okId(repo.createSecurity(p2, "U"))
        val sU2 = okId(repo.createSecurity(p2, "U2"))
        val sV = okId(repo.createSecurity(p3, "V"))
        val sW = okId(repo.createSecurity(p4, "W"))
        val t1 = savedId(repo.saveTrade(draft(BUY, sS, "10", "1", time = "2026-12-01 10:00")))
        val t2 = savedId(repo.saveTrade(draft(SELL, sS, "4", "1", time = "2026-12-05 10:00")))
        val t7 = savedId(repo.saveTrade(draft(BUY, sU2, "1", "1", time = "2026-12-02 10:00")))
        savedId(repo.saveTrade(draft(BUY, sV, "10", "1", time = "2026-12-01 10:00")))

        // (a) checked before the replay: not an oversell
        assertRefusedUnchanged(db, TradeResult.Refused(TradeEditResult.CurrencyMismatch(t1, CNY, USD))) {
            repo.updateTrade(t1, draft(BUY, sU, "10", "1", time = "2026-12-01 10:00"))
        }
        // (b) USDT is not USD
        assertRefusedUnchanged(db, TradeResult.Refused(TradeEditResult.CurrencyMismatch(t7, USD, USDT))) {
            repo.updateTrade(t7, draft(BUY, sW, "1", "1", time = "2026-12-02 10:00"))
        }
        // (c) same currency
        assertEquals(TradeResult.Saved(t2), repo.updateTrade(t2, draft(SELL, sV, "4", "1", time = "2026-12-05 10:00")))
        assertEquals(listOf("$sV"), db.rawRows("SELECT securityId FROM invest_trade WHERE id = ?", t2))
        val snap = repo.snapshot()
        assertEquals(1_000_000_000L, snap.security(sS).metrics.position.qtyE8)
        assertEquals(600_000_000L, snap.security(sV).metrics.position.qtyE8)
    }

    @Test
    fun `M7-10_16b unknown ids are the caller's error`() = runBlocking {
        val s = security(repo, "人民币", CNY, "S")
        val before = investDump(db)
        assertThrowsIae { repo.saveTrade(draft(BUY, 9_999, "1", "1", time = "2026-12-01 10:00")) }
        assertThrowsIae { repo.updateTrade(9_999, draft(BUY, s, "1", "1", time = "2026-12-01 10:00")) }
        assertThrowsIae { repo.deleteTrade(9_999) }
        assertEquals(before, investDump(db))
    }

    @Test
    fun `M7-10_03f a valid delete removes only that row`() = runBlocking {
        val s = security(repo, "人民币", CNY, "S")
        val b1 = savedId(repo.saveTrade(draft(BUY, s, "10", "1", time = "2026-12-01 10:00")))
        val b2 = savedId(repo.saveTrade(draft(BUY, s, "5", "1", time = "2026-12-02 10:00")))
        savedId(repo.saveTrade(draft(SELL, s, "10", "1", time = "2026-12-05 10:00")))
        assertEquals(TradeResult.Deleted(b2), repo.deleteTrade(b2))
        assertEquals(listOf("$b1", "${b2 + 1}"), db.rawRows("SELECT id FROM invest_trade ORDER BY id"))
        assertEquals(0L, repo.snapshot().security(s).metrics.position.qtyE8)
    }

    private suspend fun assertThrowsIae(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        org.junit.Assert.fail("expected IllegalArgumentException")
    }
}
