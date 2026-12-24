package app.tally.data.invest

import android.app.Application
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.PriceToSave
import app.tally.core.invest.TradeType.BUY
import app.tally.core.ledger.LedgerType
import app.tally.data.category
import app.tally.data.cnyEntry
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerContainer
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerHub
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 投资账本清空（D16）：删交易、兑换、现价、标的；组合、市场、设置不动；别的账本文件完全不动。
 * 真文件库，经过 hub 打开。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class InvestWipeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    private val wiped = listOf("invest_trade", "invest_exchange", "invest_price", "invest_security", "invest_cash")

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private suspend fun freshLedger(hub: LedgerHub, name: String): LedgerContainer {
        val result = hub.create(LedgerType.INVESTMENT, name)
        assertTrue("$result", result is LedgerCreateResult.Created)
        return checkNotNull(hub.withLedger((result as LedgerCreateResult.Created).id) { it })
    }

    private fun savedExchange(result: ExchangeSaveResult): Long {
        if (result !is ExchangeSaveResult.Saved) fail("expected Saved, got $result")
        return (result as ExchangeSaveResult.Saved).id
    }

    private fun exchangeDraft(fromAmount: String) =
        ExchangeDraft(CNY, USDT, fromAmount, "100", at("2026-11-01 09:00"), "银行", "假的备注")

    /** 两个组合、两个市场、两个标的、交易、现价、兑换、参考汇率、上次用的组合。 */
    private suspend fun seed(ledger: LedgerContainer, prefix: String) {
        val invest = ledger.invest
        setBase(ledger.db, "CNY")
        val p1 = okId(invest.createPortfolio("${prefix}A股", CNY, 60, "red"))
        val p2 = okId(invest.createPortfolio("${prefix}美股", USD, 40))
        val m1 = okId(invest.createMarket("${prefix}上交所"))
        okId(invest.createMarket("${prefix}纳斯达克"))
        val s1 = okId(invest.createSecurity(p1, "${prefix}ETF", "510300", m1))
        val s2 = okId(invest.createSecurity(p2, "${prefix}基金"))
        savedId(invest.saveTrade(draft(BUY, s1, "100", "4", time = "2026-10-01 10:00")))
        savedId(invest.saveTrade(draft(BUY, s2, "10", "100", time = "2026-10-02 10:00")))
        priceId(invest.enterPrice(s1, 410_000_000))
        priceId(invest.enterPrice(s2, 10_100_000_000))
        savedExchange(invest.saveExchange(exchangeDraft("700")))
        savedExchange(invest.saveExchange(exchangeDraft("710")))
        assertEquals(RateResult.Ok, invest.setRate(USD, 7_100_000))
        invest.saveCash(CashDraft(CashKind.IN, CNY, "1000", at("2026-10-03 10:00"), "银行", "假的"))
        invest.saveCash(CashDraft(CashKind.OPENING, CNY, "500", at("2026-10-04 10:00"), "", ""))
        invest.rememberPortfolio(p2)
    }

    /** 清空后应该一行不动的部分。 */
    private fun kept(dump: List<String>): List<String> = dump.filterNot { row -> wiped.any { row.startsWith("$it: ") } }

    private fun maxId(ledger: LedgerContainer, table: String): Long = ledger.db.rawLong("SELECT MAX(id) FROM $table")

    // 6.4
    @Test
    fun `wipe empties trades, exchanges, prices and securities and leaves everything else`() = runBlocking {
        val c = files.start()
        val a = freshLedger(c.hub, "投资A")
        val b = freshLedger(c.hub, "投资B")
        seed(a, "甲")
        seed(b, "乙")
        val cashbook = checkNotNull(c.hub.withLedger(1) { it })
        cashbook.db.entryDao().insert(cnyEntry(cashbook.db.category("三餐").id))
        val nameA = LedgerHub.fileName(a.id)
        val before = files.dump(nameA)
        for (table in wiped) assertTrue("seed: $table is empty", before.any { it.startsWith("$table: ") })
        val otherInvest = files.dump(LedgerHub.fileName(b.id))
        val otherCash = files.dump(LedgerFiles.TALLY)
        assertTrue("seed: no entry", otherCash.any { it.startsWith("entry: ") })

        a.invest.wipe()

        for (table in wiped) assertEquals(table, 0, files.count(nameA, table))
        val after = files.dump(nameA)
        assertEquals(kept(before), after)
        assertEquals(otherInvest, files.dump(LedgerHub.fileName(b.id)))
        assertEquals(otherCash, files.dump(LedgerFiles.TALLY))
        files.stop(c)
    }

    // 6.4：清两次和清一次一样
    @Test
    fun `wiping twice is the same as wiping once`() = runBlocking {
        val c = files.start()
        val a = freshLedger(c.hub, "投资A")
        seed(a, "甲")
        val name = LedgerHub.fileName(a.id)
        a.invest.wipe()
        val once = files.dump(name)
        for (table in wiped) assertEquals(table, 0, files.count(name, table))

        a.invest.wipe()

        assertEquals(once, files.dump(name))
        files.stop(c)
    }

    // 6.4 + A12：清空后还能接着记，新记录的 id 比清空前用过的都大
    @Test
    fun `after a wipe new records can be made and ids are never reused`() = runBlocking {
        val c = files.start()
        val a = freshLedger(c.hub, "投资A")
        seed(a, "甲")
        val maxima = wiped.associateWith { maxId(a, it) }
        val portfolio = a.db.rawLong("SELECT MIN(id) FROM invest_portfolio")

        a.invest.wipe()

        assertEquals(0L, a.db.rawLong("SELECT COUNT(*) FROM invest_security"))
        val security = okId(a.invest.createSecurity(portfolio, "甲ETF", "510300"))
        val trade = savedId(a.invest.saveTrade(draft(BUY, security, "1", "1", time = "2026-12-01 10:00")))
        assertEquals(PriceBatchWrite.Ok(1), a.invest.enterPrices(listOf(PriceToSave(security, 2_000_000))))
        val exchange = savedExchange(a.invest.saveExchange(exchangeDraft("720")))
        val ids = mapOf(
            "invest_security" to security,
            "invest_trade" to trade,
            "invest_price" to maxId(a, "invest_price"),
            "invest_exchange" to exchange,
        )
        for ((table, id) in ids) assertTrue("$table: $id <= ${maxima[table]}", id > maxima.getValue(table))
        files.stop(c)
    }

    // 6.5
    @Test
    fun `a failure in any of the four deletes leaves the whole ledger as it was`() = runBlocking {
        val c = files.start()
        val a = freshLedger(c.hub, "投资A")
        seed(a, "甲")
        val name = LedgerHub.fileName(a.id)
        val before = files.dump(name)

        for (table in wiped) {
            a.db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER boom BEFORE DELETE ON $table BEGIN SELECT RAISE(ABORT, 'boom'); END",
            )
            try {
                a.invest.wipe()
                fail("$table: expected the wipe to fail")
            } catch (e: SQLiteException) {
                // expected
            }
            a.db.openHelper.writableDatabase.execSQL("DROP TRIGGER boom")
            assertEquals(table, before, files.dump(name))
        }
        files.stop(c)
    }

    // 6.6
    @Test
    fun `wipe racing trades and snapshot readers never shows or leaves half a security`() = runBlocking {
        val c = files.start()
        val a = freshLedger(c.hub, "并发")
        val invest = a.invest
        val portfolio = okId(invest.createPortfolio("人民币", CNY))
        repeat(5) { round ->
            val s = okId(invest.createSecurity(portfolio, "标的$round"))
            val first = savedId(invest.saveTrade(draft(BUY, s, "100", "1", time = "2026-12-01 10:00")))
            withTimeout(20_000) {
                coroutineScope {
                    val gate = CompletableDeferred<Unit>()
                    val writers = (1..50).map {
                        async(Dispatchers.IO) {
                            gate.await()
                            try {
                                val r = invest.saveTrade(draft(BUY, s, "1", "1", time = "2026-12-02 10:00"))
                                assertTrue("round $round: $r", r is TradeResult.Saved)
                            } catch (e: IllegalArgumentException) {
                                assertEquals("round $round", "no security $s", e.message)
                            }
                        }
                    }
                    val readers = (1..4).map {
                        async(Dispatchers.IO) {
                            gate.await()
                            repeat(10) {
                                val seen = invest.snapshot().portfolios.flatMap { p -> p.securities }
                                if (seen.isNotEmpty()) {
                                    assertEquals("round $round", listOf(s), seen.map { x -> x.security.id })
                                    assertTrue("round $round: security without its trades", seen.single().trades.any { t -> t.id == first })
                                }
                            }
                        }
                    }
                    val wiper = async(Dispatchers.IO) {
                        gate.await()
                        invest.wipe()
                    }
                    gate.complete(Unit)
                    (writers + readers + wiper).awaitAll()
                }
            }
            assertEquals("round $round", 0L, a.db.rawLong("SELECT COUNT(*) FROM invest_security"))
            assertEquals("round $round", 0L, a.db.rawLong("SELECT COUNT(*) FROM invest_trade"))
            assertEquals("round $round", 1L, a.db.rawLong("SELECT COUNT(*) FROM invest_portfolio"))
        }
        files.stop(c)
    }
}
