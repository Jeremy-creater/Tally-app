package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.CashSaveResult
import app.tally.data.invest.at
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 期初持仓也扣现金（0.13.0）：含期初持仓的备份恢复后，现金一样扣；没记期初资金的旧账显示负现金。全部假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class HubBackupOpeningCashTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private suspend fun cashIn(invest: app.tally.data.invest.InvestRepository, kind: CashKind, amount: String, time: String) {
        val r = invest.saveCash(CashDraft(kind, InvestCurrency.CNY, amount, at(time), "", ""))
        assertTrue("$r", r is CashSaveResult.Saved)
    }

    private suspend fun ledgerWithOpening(hub: LedgerHub, funds: Pair<CashKind, String>, withExchange: Boolean): Long {
        val id = created(hub.create(LedgerType.INVESTMENT, "期初现金账本", baseCurrency = "CNY"))
        val invest = hub.book(id).invest
        val p = okId(invest.createPortfolio("长期", InvestCurrency.CNY))
        val s = okId(invest.createSecurity(p, "测试基金", "FUND1"))
        cashIn(invest, funds.first, funds.second, "2026-01-01 00:00")
        savedId(invest.saveTrade(draft(TradeType.OPENING, s, "100", "", "5", "2026-01-01 00:00", gross = "3000")))
        if (withExchange) invest.saveExchange(ExchangeDraft(InvestCurrency.CNY, InvestCurrency.USDT, "700", "100", at("2026-02-01 10:00"), "", ""))
        return id
    }

    @Test
    fun `a restored backup with funds, an opening holding and an exchange gives the same deducted cash`() = timed {
        val c = files.start()
        val id = ledgerWithOpening(c.hub, CashKind.OPENING to "10000", withExchange = true)
        val before = c.hub.book(id).invest.snapshot().cashBook()
        assertEquals(699_500_000_000L, before.lines.single { it.currency == InvestCurrency.CNY }.balanceE8) // 10,000.00 - 3,000.00 - 5.00

        val text = AppBackupCodec.encode(c.hub.backup())
        val backup = (AppBackupCodec.decode(text) as AppBackupDecodeResult.Full).backup
        c.hub.book(id).invest.wipe()
        c.hub.restoreOk(backup)

        val restored = c.hub.book(c.hub.ledgerList.value.single { it.name == "期初现金账本" }.id)
        val after = restored.invest.snapshot().cashBook()
        assertEquals(before, after)
        assertEquals(699_500_000_000L, after.lines.single { it.currency == InvestCurrency.CNY }.balanceE8)
    }

    @Test
    fun `an old ledger without opening funds shows negative cash after the upgrade`() = timed {
        val c = files.start()
        val id = ledgerWithOpening(c.hub, CashKind.IN to "500", withExchange = false)
        val book = c.hub.book(id).invest.snapshot().cashBook()
        assertTrue(book.active)
        assertEquals(-250_500_000_000L, book.lines.single { it.currency == InvestCurrency.CNY }.balanceE8) // 500.00 - 3,005.00
    }
}
