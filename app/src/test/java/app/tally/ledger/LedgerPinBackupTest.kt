package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.ledger.LedgerType
import app.tally.security.PinAttempt
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 投资账本密码不进整机备份（F22-7，WI-11 B-01）：账本内容照常备份，密码只在 meta.db。全部假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class LedgerPinBackupTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    @Test
    fun `B-01 the backup has the locked ledger's data but no PIN material`(): Unit = runBlocking {
        val hub = files.start().hub
        hub.lockSettings.setPin("123456")
        val a = created(hub.create(LedgerType.INVESTMENT, "我的投资"))
        seedInvest(hub.book(a), "示例")
        val pins = checkNotNull(hub.ledgerPins)
        pins.forLedger(a).setPin("246810")
        assertEquals(PinAttempt.Wrong, pins.forLedger(a).attemptPin("000000"))
        assertEquals(3, files.settings(LedgerFiles.META).count { it.first.startsWith("ledgerLock.$a.") })
        assertEquals(setOf(a), pins.lockedIds())

        val json = AppBackupCodec.encode((hub.backupAll() as HubBackup.Ok).backup)

        assertTrue(json.contains("示例ETF"))
        for (secret in listOf("ledgerLock", "pbkdf2", "246810", "lock.")) {
            assertFalse("backup contains $secret", json.contains(secret))
        }
    }
}
