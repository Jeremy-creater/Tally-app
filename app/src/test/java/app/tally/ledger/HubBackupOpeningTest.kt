package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.PositionReplay
import app.tally.core.invest.ReplayResult
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.draft
import app.tally.data.invest.investDump
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import app.tally.data.invest.storedTrades
import app.tally.data.invest.tradeRows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 含期初持仓的整机备份：导出 → 文件 → 恢复，持仓和设置一点不变（矩阵 WI-6-09、WI-6-11）。全部假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class HubBackupOpeningTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private data class Seeded(val id: Long, val security: Long, val second: Long)

    private suspend fun seed(hub: LedgerHub, base: String, rates: Map<InvestCurrency, Long>): Seeded {
        val id = created(hub.create(LedgerType.INVESTMENT, "期初账本", baseCurrency = base))
        val invest = hub.book(id).invest
        val p = okId(invest.createPortfolio("长期", InvestCurrency.CNY))
        val s = okId(invest.createSecurity(p, "测试基金", "FUND1"))
        val s2 = okId(invest.createSecurity(p, "除不尽基金"))
        // 100 sh, cost 1000.00, fee 5.00; sell 40 sh @ 12
        savedId(invest.saveTrade(draft(TradeType.OPENING, s, "100", "", "5", "2026-01-01 00:00", gross = "1000")))
        savedId(invest.saveTrade(draft(TradeType.SELL, s, "40", "12", time = "2026-03-01 10:00")))
        // 30000 sh for 1000.00: the display price 0.033333 times the quantity is 999.99, not the stored cost
        savedId(invest.saveTrade(draft(TradeType.OPENING, s2, "30000", "", time = "2026-01-01 00:00", gross = "1000")))
        rates.forEach { (c, r) -> invest.setRate(c, r) }
        return Seeded(id, s, s2)
    }

    private suspend fun restoredBook(hub: LedgerHub): LedgerContainer = hub.book(hub.ledgerList.value.single { it.name == "期初账本" }.id)

    private suspend fun positions(c: LedgerContainer, vararg security: Long) = security.map {
        (PositionReplay.of(storedTrades(c.db, it)) as ReplayResult.Ok).position
    }

    private fun roundTrip(base: String, rates: Map<InvestCurrency, Long>) = timed {
        val c = files.start()
        val seeded = seed(c.hub, base, rates)
        val before = c.hub.book(seeded.id)
        val rowsBefore = tradeRows(before.db)
        val dumpBefore = investDump(before.db)
        val positionsBefore = positions(before, seeded.security, seeded.second)

        // through the real text file, as a user's backup would be
        val text = AppBackupCodec.encode(c.hub.backup())
        val backup = (AppBackupCodec.decode(text) as AppBackupDecodeResult.Full).backup
        before.invest.wipe()
        c.hub.restoreOk(backup)

        val after = restoredBook(c.hub)
        assertEquals(rowsBefore, tradeRows(after.db))
        assertEquals(dumpBefore, investDump(after.db))
        assertEquals(positionsBefore, positions(after, *investSecurities(after)))
        assertEquals(InvestCurrency.fromCode(base), after.invest.baseCurrency())
        assertEquals(rates, after.invest.rates().ratesE6)
    }

    private suspend fun investSecurities(c: LedgerContainer): LongArray =
        c.db.openHelper.readableDatabase.query("SELECT id FROM invest_security ORDER BY id").use { cur ->
            buildList { while (cur.moveToNext()) add(cur.getLong(0)) }.toLongArray()
        }

    @Test
    fun `an opening and a later sell give the same positions after export and restore`() = roundTrip("CNY", mapOf(InvestCurrency.USD to 138_889L))

    @Test
    fun `the opening figures are exactly the expected ones`() = timed {
        val c = files.start()
        val seeded = seed(c.hub, "CNY", mapOf(InvestCurrency.USD to 138_889L))
        c.hub.restoreOk(c.hub.backup())
        val after = restoredBook(c.hub)
        val p = positions(after, *investSecurities(after))[0]
        assertEquals(6_000_000_000L, p.qtyE8)
        assertEquals(52_500L, p.netInvestedMinor)
        assertEquals(60_300L, p.basisMinor)
        assertEquals(7_800L, p.realizedTotalMinor)
        assertTrue(seeded.id > 0)
    }

    @Test
    fun `base USD without any rate survives`() = roundTrip("USD", emptyMap())

    @Test
    fun `base USD with CNY and HKD rates survives`() =
        roundTrip("USD", mapOf(InvestCurrency.CNY to 138_889L, InvestCurrency.HKD to 127_778L))

    @Test
    fun `base CNY with USD and HKD rates survives`() =
        roundTrip("CNY", mapOf(InvestCurrency.USD to 7_200_000L, InvestCurrency.HKD to 920_000L))
}
