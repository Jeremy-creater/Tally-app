package app.tally.data.invest

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.SellExceedsHolding
import app.tally.core.invest.TradeEditResult
import app.tally.core.invest.TradePreview
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.SELL
import app.tally.core.ledger.LedgerType
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerContainer
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerHub
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M7-9.13：同时新建组合（真文件库，经过 hub 打开；两个协程在 IO 线程上同时放行），
 * 名字仍不重复、排序仍是 0..n-1。每轮一本新的投资账本，共 30 轮。假数据。
 * M7-10.05、10.17、10.18：同一个标的上同时记卖出、删买入、改买入，恰好一个成功，库里从不存下卖超的状态。
 */
@RunWith(AndroidJUnit4::class)
class InvestConcurrencyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    /** 新建一本投资账本，拿到它的容器（在 hub 的锁外面用，才能真的并发）。 */
    private suspend fun freshLedger(hub: LedgerHub, name: String): LedgerContainer {
        val result = hub.create(LedgerType.INVESTMENT, name)
        assertTrue("$result", result is LedgerCreateResult.Created)
        return checkNotNull(hub.withLedger((result as LedgerCreateResult.Created).id) { it })
    }

    private suspend fun <T> race(a: suspend () -> T, b: suspend () -> T): List<T> = kotlinx.coroutines.coroutineScope {
        val gate = CompletableDeferred<Unit>()
        val jobs = listOf(a, b).map { call -> async(Dispatchers.IO) { gate.await(); call() } }
        gate.complete(Unit)
        jobs.awaitAll()
    }

    @Test
    fun `M7-9_13a two creates of the same name - exactly one wins, one row at sortOrder 0`() = runBlocking {
        val c = files.start()
        repeat(30) { i ->
            val ledger = freshLedger(c.hub, "同名$i")
            val invest = ledger.invest
            val results = race({ invest.createPortfolio("组合A", CNY) }, { invest.createPortfolio("组合A", CNY) })
            assertEquals("round $i: $results", 1, results.count { it is PortfolioResult.Ok })
            assertEquals("round $i: $results", 1, results.count { it == PortfolioResult.Duplicate })
            assertEquals("round $i", listOf("组合A|0"), ledger.rows())
        }
        files.stop(c)
    }

    @Test
    fun `M7-9_13b two creates of different names - both saved, sortOrders exactly 0 and 1`() = runBlocking {
        val c = files.start()
        repeat(30) { i ->
            val ledger = freshLedger(c.hub, "并发$i")
            val invest = ledger.invest
            val results = race({ invest.createPortfolio("A", CNY) }, { invest.createPortfolio("B", USD) })
            assertTrue("round $i: $results", results.all { it is PortfolioResult.Ok })
            val rows = ledger.rows()
            assertEquals("round $i: $rows", 2, rows.size)
            assertEquals("round $i: $rows", setOf("0", "1"), rows.map { it.substringAfter('|') }.toSet())
            assertEquals("round $i: $rows", setOf("A", "B"), rows.map { it.substringBefore('|') }.toSet())
        }
        files.stop(c)
    }

    private fun LedgerContainer.rows(): List<String> =
        db.rawRows("SELECT name, sortOrder FROM invest_portfolio ORDER BY sortOrder, id")

    // ---------- M7-10.05、10.17、10.18（L10）：交易的并发写。每轮一个新标的，先 BUY 100 @ 1（12-01）。 ----------

    private val sell60 = { s: Long -> draft(SELL, s, "60", "1", time = "2026-12-02 10:00") }

    private fun oversell(tradeId: Long, availableE8: Long) =
        TradeResult.Refused(TradeEditResult.Oversell(SellExceedsHolding(tradeId, availableE8, 60 * ONE_E8), at("2026-12-02 10:00")))

    /** 一本投资账本里一个人民币组合；[round] 每轮建一个新标的并买入 100，返回 (标的, 买入 id)。 */
    private suspend fun tradeLedger(hub: LedgerHub, name: String): Pair<LedgerContainer, suspend (Int) -> Pair<Long, Long>> {
        val ledger = freshLedger(hub, name)
        val p = okId(ledger.invest.createPortfolio("人民币", CNY))
        val next: suspend (Int) -> Pair<Long, Long> = { i ->
            val s = okId(ledger.invest.createSecurity(p, "标的$i"))
            s to savedId(ledger.invest.saveTrade(draft(BUY, s, "100", "1", time = "2026-12-01 10:00")))
        }
        return ledger to next
    }

    private fun LedgerContainer.sellCount(s: Long): Long = db.rawLong("SELECT COUNT(*) FROM invest_trade WHERE securityId = ? AND type = 'SELL'", s)

    private fun LedgerContainer.tradeCount(s: Long): Long = db.rawLong("SELECT COUNT(*) FROM invest_trade WHERE securityId = ?", s)

    @Test
    fun `M7-10_05 two concurrent sells, each valid alone - exactly one is saved`() = runBlocking {
        val c = files.start()
        val (ledger, round) = tradeLedger(c.hub, "卖出并发")
        val invest = ledger.invest
        repeat(30) { i ->
            val (s, _) = round(i)
            val results = race({ invest.saveTrade(sell60(s)) }, { invest.saveTrade(sell60(s)) })
            assertEquals("round $i: $results", 1, results.count { it is TradeResult.Saved })
            assertEquals("round $i: $results", 1, results.count { it == oversell(TradePreview.NEW_ID, 40 * ONE_E8) })
            assertEquals("round $i", 40 * ONE_E8, invest.snapshot().security(s).metrics.position.qtyE8)
            assertEquals("round $i", 1L, ledger.sellCount(s))
            assertStoredReplays(ledger.db, s, "round $i")
        }
        files.stop(c)
    }

    @Test
    fun `M7-10_17 deleteTrade racing saveTrade never leaves an oversold position`() = runBlocking {
        val c = files.start()
        val (ledger, round) = tradeLedger(c.hub, "删除并发")
        val invest = ledger.invest
        repeat(30) { i ->
            val (s, b) = round(i)
            val (deleted, sold) = race({ invest.deleteTrade(b) }, { invest.saveTrade(sell60(s)) })
            val successes = listOf(deleted is TradeResult.Deleted, sold is TradeResult.Saved).count { it }
            assertEquals("round $i: $deleted / $sold", 1, successes)
            if (deleted is TradeResult.Deleted) {
                assertEquals("round $i", TradeResult.Deleted(b), deleted)
                assertEquals("round $i", oversell(TradePreview.NEW_ID, 0), sold)
                assertEquals("round $i", 0L, ledger.tradeCount(s))
            } else {
                val sell = savedId(sold)
                assertEquals("round $i", oversell(sell, 0), deleted)
                assertEquals("round $i", 2L, ledger.tradeCount(s))
                assertEquals("round $i", 40 * ONE_E8, invest.snapshot().security(s).metrics.position.qtyE8)
            }
            assertStoredReplays(ledger.db, s, "round $i")
        }
        files.stop(c)
    }

    @Test
    fun `M7-10_18 updateTrade racing saveTrade never leaves an oversold position`() = runBlocking {
        val c = files.start()
        val (ledger, round) = tradeLedger(c.hub, "修改并发")
        val invest = ledger.invest
        repeat(30) { i ->
            val (s, b) = round(i)
            val (updated, sold) = race(
                { invest.updateTrade(b, draft(BUY, s, "50", "1", time = "2026-12-01 10:00")) },
                { invest.saveTrade(sell60(s)) },
            )
            val successes = listOf(updated is TradeResult.Saved, sold is TradeResult.Saved).count { it }
            assertEquals("round $i: $updated / $sold", 1, successes)
            val buyQty = ledger.db.rawLong("SELECT qtyE8 FROM invest_trade WHERE id = ?", b)
            if (updated is TradeResult.Saved) {
                assertEquals("round $i", oversell(TradePreview.NEW_ID, 50 * ONE_E8), sold)
                assertEquals("round $i", 50 * ONE_E8, buyQty)
                assertEquals("round $i", 50 * ONE_E8, invest.snapshot().security(s).metrics.position.qtyE8)
            } else {
                assertEquals("round $i", oversell(savedId(sold), 50 * ONE_E8), updated)
                assertEquals("round $i", 100 * ONE_E8, buyQty)
                assertEquals("round $i", 40 * ONE_E8, invest.snapshot().security(s).metrics.position.qtyE8)
            }
            assertStoredReplays(ledger.db, s, "round $i")
        }
        files.stop(c)
    }
}
