package app.tally.ledger

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.BackupCrypto
import app.tally.data.AppBackupFiles
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 备份文件加密码（PRD F17）：真文件、真账本中心，假数据。 */
@RunWith(AndroidJUnit4::class)
class EncryptedBackupFilesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val out = File(app.cacheDir, "f17-backup.json")

    @Before fun clean() { files.cleanUp(); out.delete() }
    @After fun tearDown() { files.cleanUp(); out.delete() }

    private fun backupFiles() = AppBackupFiles(files.start().hub, app.contentResolver) { File(it.path!!).delete() }
    private val uri get() = Uri.fromFile(out)

    @Test
    fun `给了密码写出的是加密文件，文件里看不到账本内容`() = timed {
        val f = backupFiles()
        assertTrue(f.writeTo(uri, "pw-123456"))
        val text = out.readText()
        assertTrue(BackupCrypto.isEncrypted(text))
        assertFalse(text.contains("生活账本"))
        assertFalse(text.contains("\"ledgers\""))
    }

    @Test
    fun `没给密码写出的还是明文备份`() = timed {
        val f = backupFiles()
        assertTrue(f.writeTo(uri))
        assertFalse(BackupCrypto.isEncrypted(out.readText()))
        assertTrue(out.readText().contains("生活账本"))
    }

    @Test
    fun `加密备份：没给密码要密码，给错说不对，给对读回和明文备份一样`() = timed {
        val f = backupFiles()
        assertTrue(f.writeTo(uri, "pw-123456"))
        assertEquals(AppBackupDecodeResult.NeedsPassword, f.readFrom(uri))
        assertEquals(AppBackupDecodeResult.WrongPassword, f.readFrom(uri, "wrong-pw"))
        val encrypted = f.readFrom(uri, "pw-123456")
        assertTrue(encrypted is AppBackupDecodeResult.Full)
        assertEquals(listOf("生活账本"), (encrypted as AppBackupDecodeResult.Full).backup.ledgers.map { it.name })
    }

    @Test
    fun `加密备份被改坏一个字节读出来说密码不对，不闪退`() = timed {
        val f = backupFiles()
        assertTrue(f.writeTo(uri, "pw-123456"))
        val t = out.readText()
        val i = t.indexOf("\"ciphertext\":\"") + 14
        out.writeText(t.substring(0, i) + (if (t[i] == 'A') 'B' else 'A') + t.substring(i + 1))
        assertEquals(AppBackupDecodeResult.WrongPassword, f.readFrom(uri, "pw-123456"))
    }
}
