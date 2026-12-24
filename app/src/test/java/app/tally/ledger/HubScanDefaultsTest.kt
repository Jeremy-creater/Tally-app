package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackup
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.scan.ScanDefaults
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.okId
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private val EMPTY = ScanDefaults()
private val B = ScanDefaults(37, LocalTime.of(9, 45))
private val C = ScanDefaults(5, null)

/** F20-23：整机备份恢复和按账本隔离（P3～P6）。全部假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class HubScanDefaultsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private suspend fun ledger(hub: LedgerHub, name: String): Long = created(hub.create(LedgerType.INVESTMENT, name, baseCurrency = "CNY"))

    private fun backupOf(text: String): AppBackup = (AppBackupCodec.decode(text) as AppBackupDecodeResult.Full).backup

    private suspend fun invest(hub: LedgerHub, ledgerName: String): InvestRepository =
        hub.book(hub.ledgerList.value.single { it.name == ledgerName }.id).invest

    private suspend fun byName(invest: InvestRepository, name: String): ScanDefaults {
        val id = invest.portfolios().first().single { it.name == name }.id
        return invest.scanDefaults(id)
    }

    @Test
    fun `P3 a backup round trip keeps each portfolio's own defaults`() = timed {
        val c = files.start()
        val invest = c.hub.book(ledger(c.hub, "投资甲")).invest
        val a = okId(invest.createPortfolio("A", CNY))
        val b = okId(invest.createPortfolio("B", CNY))
        val d = okId(invest.createPortfolio("C", CNY))
        invest.deletePortfolio(a)
        invest.setScanDefaults(b, B)
        invest.setScanDefaults(d, C)
        val text = AppBackupCodec.encode(c.hub.backup())

        invest.setScanDefaults(b, ScanDefaults(99, LocalTime.of(23, 0)))
        invest.setScanDefaults(d, EMPTY)
        c.hub.restoreOk(backupOf(text))

        val restored = invest(c.hub, "投资甲")
        assertEquals(B, byName(restored, "B"))
        assertEquals(C, byName(restored, "C"))
    }

    @Test
    fun `P4 restoring a backup without keys leaves them empty`() = timed {
        val c = files.start()
        val id = ledger(c.hub, "投资甲")
        val invest = c.hub.book(id).invest
        val p = okId(invest.createPortfolio("A", CNY))
        val text = AppBackupCodec.encode(c.hub.backup())
        invest.setScanDefaults(p, B)
        assertEquals(B, invest.scanDefaults(p))
        c.hub.restoreOk(backupOf(text))

        assertEquals(EMPTY, byName(invest(c.hub, "投资甲"), "A"))
        val restoredId = c.hub.ledgerList.value.single { it.name == "投资甲" }.id
        assertEquals(
            emptyList<Pair<String, String>>(),
            files.settings(LedgerHub.fileName(restoredId)).filter { it.first.startsWith("invest.pf") },
        )
    }

    @Test
    fun `P5 a portfolio created after a restore picks up no old value`() = timed {
        val c = files.start()
        val invest = c.hub.book(ledger(c.hub, "投资甲")).invest
        okId(invest.createPortfolio("A", CNY))
        val last = okId(invest.createPortfolio("B", CNY))
        invest.setScanDefaults(last, B)
        assertEquals(B, invest.scanDefaults(last))
        invest.deletePortfolio(last)
        c.hub.restoreOk(backupOf(AppBackupCodec.encode(c.hub.backup())))

        val restored = invest(c.hub, "投资甲")
        val fresh = okId(restored.createPortfolio("C", CNY))
        assertEquals(EMPTY, restored.scanDefaults(fresh))
    }

    @Test
    fun `P6 two investment ledgers with the same portfolio id do not share defaults`() = timed {
        val c = files.start()
        val a = c.hub.book(ledger(c.hub, "投资甲")).invest
        val pa = okId(a.createPortfolio("A", CNY))
        a.setScanDefaults(pa, B)
        val b = invest(c.hub.also { ledger(it, "投资乙") }, "投资乙")
        val pb = okId(b.createPortfolio("A", CNY))
        assertEquals(pa, pb)
        assertEquals(EMPTY, b.scanDefaults(pb))
        b.setScanDefaults(pb, C)
        b.deletePortfolio(pb)
        assertEquals(B, invest(c.hub, "投资甲").scanDefaults(pa))
    }
}
