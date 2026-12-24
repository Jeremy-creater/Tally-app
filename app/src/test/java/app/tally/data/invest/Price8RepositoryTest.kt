package app.tally.data.invest

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.PriceToSave
import app.tally.core.invest.TradeType
import app.tally.data.inMemoryDb
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** F12-12：仓库收 8 位小数的价格，导出的也是 8 位。全部假数据。 */
@RunWith(AndroidJUnit4::class)
class Price8RepositoryTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val db = inMemoryDb()
    private val repo = InvestRepository(db, { at("2026-12-11 10:00") }, Dispatchers.Default)
    private val max = 10_000_000_000_000_000L

    @After
    fun close() = db.close()

    private fun security(): Long = runBlocking {
        okId(repo.createSecurity(okId(repo.createPortfolio("假组合", InvestCurrency.USDT)), "假币", ""))
    }

    private fun stored() = runBlocking { db.investDao().allPrices().map { it.priceE8 } }

    // D1
    @Test
    fun `D1 the cap is stored, one above is refused and a bad batch writes nothing`(): Unit = runBlocking {
        val s = security()
        val ok = repo.enterPrice(s, max)
        assertTrue("$ok", ok is PriceResult.Ok)
        assertEquals(PriceResult.OverCap, repo.enterPrice(s, max + 1))
        assertEquals(PriceBatchWrite.Rejected(s), repo.enterPrices(listOf(PriceToSave(s, 1), PriceToSave(s, max + 1))))
        assertEquals(listOf(max), stored())
    }

    // D3
    @Test
    fun `D3 the exported trade file shows the 8 decimal price`(): Unit = runBlocking {
        val s = security()
        savedId(repo.saveTrade(draft(TradeType.BUY, s, "1000000", "0.01234567", time = "2026-03-02 09:00")))
        val file = File.createTempFile("trades", ".csv").apply { deleteOnExit() }
        InvestExportRepository(db, context.contentResolver, INVEST_ZONE).exportTrades(Uri.fromFile(file))
        val text = file.readText()
        assertTrue(text, ",0.01234567,12345.67," in text)
    }
}
