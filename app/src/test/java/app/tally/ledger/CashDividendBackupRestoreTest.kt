package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.at
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import app.tally.data.invest.tradeRows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** F12-13：整机备份恢复后现金分红一行不差。全部假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class CashDividendBackupRestoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    @Test
    fun `X2 backup, change, restore brings back the dividends, cash and realized`() = timed {
        val c = files.start()
        val id = created(c.hub.create(LedgerType.INVESTMENT, "分红账本", baseCurrency = "CNY"))
        val invest = c.hub.book(id).invest
        val p = okId(invest.createPortfolio("长期", InvestCurrency.CNY))
        val held = okId(invest.createSecurity(p, "测试ETF", "510999"))
        val none = okId(invest.createSecurity(p, "示例股"))
        invest.saveCash(CashDraft(CashKind.IN, InvestCurrency.CNY, "2000", at("2026-01-01 09:00"), "", ""))
        savedId(invest.saveTrade(draft(TradeType.BUY, held, "100", "10", "5", "2026-01-02 09:00")))
        savedId(invest.saveTrade(draft(TradeType.CASH_DIVIDEND, held, "", "", "", "2026-02-02 09:00", gross = "30")))
        savedId(invest.saveTrade(draft(TradeType.CASH_DIVIDEND, none, "", "", "", "2026-03-02 09:00", gross = "0.01")))
        suspend fun figures(ledger: Long) = c.hub.book(ledger).let { book ->
            val snapshot = book.invest.snapshot()
            Triple(
                tradeRows(book.db).map { it.split('|').drop(2) },
                snapshot.cashBook().lines.map { it.balanceE8 },
                snapshot.portfolios.single().securities.sumOf { it.metrics.position.realizedTotalMinor },
            )
        }
        val before = figures(id)
        // 2000.00 - 1005.00 + 30.00 + 0.01 = 1025.01
        assertEquals(listOf(102_501_000_000L), before.second)
        assertEquals(3_001L, before.third)

        val backup = (AppBackupCodec.decode(AppBackupCodec.encode(c.hub.backup())) as AppBackupDecodeResult.Full).backup
        c.hub.book(id).invest.wipe()
        c.hub.restoreOk(backup)

        assertEquals(before, figures(c.hub.ledgerList.value.single { it.name == "分红账本" }.id))
    }
}
