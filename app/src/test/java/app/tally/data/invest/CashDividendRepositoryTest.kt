package app.tally.data.invest

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.CASH_DIVIDEND
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import java.io.File
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** F12-13：现金分红经仓库存、改、删、转类型和导出。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class CashDividendRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val now = at("2026-12-16 12:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)
    private var s = 0L

    @Before
    fun seed() = runBlocking {
        setBase(db, "CNY")
        s = okId(repo.createSecurity(okId(repo.createPortfolio("A股", CNY)), "测试ETF", "510999"))
        repo.saveCash(CashDraft(CashKind.IN, CNY, "10000", at("2026-11-01 09:00"), "", ""))
        Unit
    }

    @After
    fun close() = db.close()

    private suspend fun balance(): Long = repo.snapshot().cashBook().lines.single().balanceE8

    private fun cashDraft(gross: String, time: String = "2026-12-02 10:00", note: String? = null, qty: String = "", price: String = "", fee: String = "") =
        TradeDraft(CASH_DIVIDEND, s, qty, price, fee, at(time), note, gross = gross)

    @Test
    fun `A1 A2 save at zero holdings, update and delete`() = runBlocking {
        val start = balance()
        val id = savedId(repo.saveTrade(cashDraft("123.45", note = "到账")))
        assertEquals("CASH_DIVIDEND|${at("2026-12-02 10:00")}|0|0|0|12345", tradeRow(db, id))
        assertEquals(start + 12_345_000_000L, balance())

        savedId(repo.updateTrade(id, cashDraft("0.01")))
        assertEquals("CASH_DIVIDEND|${at("2026-12-02 10:00")}|0|0|0|1", tradeRow(db, id))
        assertEquals(listOf("到账"), db.rawRows("SELECT note FROM invest_trade WHERE id = ?", id))

        repo.deleteTrade(id)
        assertEquals(emptyList<String>(), tradeRows(db))
        assertEquals(start, balance())
    }

    @Test
    fun `A3 every other type converts to cash dividend and back without leftovers`() = runBlocking {
        savedId(repo.saveTrade(draft(BUY, s, "100", "10", "5", "2026-12-01 09:00")))
        val others = listOf(
            draft(BUY, s, "10", "3", "1", "2026-12-03 10:00") to "BUY|%d|1000000000|300000000|100|3000",
            draft(SELL, s, "10", "3", "1", "2026-12-03 10:00") to "SELL|%d|1000000000|300000000|100|3000",
            draft(DIVIDEND, s, "10", "", "", "2026-12-03 10:00") to "DIVIDEND|%d|1000000000|0|0|0",
            draft(OPENING, s, "10", "", "1", "2026-12-03 10:00", gross = "50") to "OPENING|%d|1000000000|500000000|100|5000",
        )
        for ((other, expected) in others) {
            val row = expected.format(at("2026-12-03 10:00"))
            val id = savedId(repo.saveTrade(other))
            assertEquals(row, tradeRow(db, id))
            savedId(repo.updateTrade(id, cashDraft("7", "2026-12-03 10:00", qty = "10", price = "3", fee = "1")))
            assertEquals("CASH_DIVIDEND|${at("2026-12-03 10:00")}|0|0|0|700", tradeRow(db, id))
            savedId(repo.updateTrade(id, other))
            assertEquals(row, tradeRow(db, id))
            repo.deleteTrade(id)
        }
    }

    @Test
    fun `A4 converting a buy that a later sell depends on is refused`() = runBlocking {
        val buy = savedId(repo.saveTrade(draft(BUY, s, "100", "10", "5", "2026-12-01 09:00")))
        savedId(repo.saveTrade(draft(SELL, s, "40", "12", "0", "2026-12-03 09:00")))
        val before = tradeRows(db)

        val result = repo.updateTrade(buy, cashDraft("30", "2026-12-01 09:00"))

        assertTrue("$result", result is TradeResult.Refused)
        assertEquals(before, tradeRows(db))
    }

    @Test
    fun `A5 an empty amount or a future time writes nothing`() = runBlocking {
        assertTrue(repo.saveTrade(cashDraft("")) is TradeResult.Invalid)
        val future = repo.saveTrade(cashDraft("1", "2026-12-17 10:00"))
        assertTrue("$future", future is TradeResult.Refused || future is TradeResult.Invalid)
        assertEquals(emptyList<String>(), tradeRows(db))
    }

    @Test
    fun `A6 random save, update and delete keep the row shape and the cash balance`() = runBlocking {
        val random = Random(4)
        val rows = linkedMapOf<Long, Long>()
        val start = balance()
        val seen = IntArray(3)
        repeat(30) { step ->
            val cents = 1L + random.nextInt(1_000_000)
            val text = java.math.BigDecimal.valueOf(cents, 2).toPlainString()
            val op = if (rows.isEmpty()) 0 else random.nextInt(3)
            seen[op]++
            when (op) {
                0 -> rows[savedId(repo.saveTrade(cashDraft(text)))] = cents
                1 -> rows.keys.elementAt(random.nextInt(rows.size)).let { savedId(repo.updateTrade(it, cashDraft(text))); rows[it] = cents }
                else -> rows.keys.elementAt(random.nextInt(rows.size)).let { repo.deleteTrade(it); rows.remove(it) }
            }
            assertEquals(
                "step $step",
                rows.map { "${it.key}|0|0|0|${it.value}" },
                db.rawRows("SELECT id, qtyE8, priceE8, fee, gross FROM invest_trade ORDER BY id"),
            )
            assertEquals("step $step", start + rows.values.sum() * 1_000_000L, balance())
        }
        assertTrue(seen.toList().toString(), seen.all { it >= 3 })
    }

    @Test
    fun `X1 the exported line names it, leaves the quantity empty and writes the amount`() = runBlocking {
        savedId(repo.saveTrade(cashDraft("123.45")))
        val file: File = tmp.newFile("trades.csv")
        val export = InvestExportRepository(db, ApplicationProvider.getApplicationContext<Context>().contentResolver, INVEST_ZONE)

        assertEquals(1, export.exportTrades(Uri.fromFile(file)))

        assertEquals(
            "2026-12-02,10:00,现金分红,A股,测试ETF,510999,,人民币,,,,,123.45,",
            file.readText(Charsets.UTF_8).split("\r\n")[1],
        )
    }
}
