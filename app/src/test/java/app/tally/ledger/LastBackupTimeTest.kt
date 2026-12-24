package app.tally.ledger

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.AppBackupFiles
import java.io.File
import java.io.IOException
import java.io.OutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** F21-1、F21-5：整机备份写成功之后才记“上次备份”的时间；它存在登记库里，不进备份文件，整机恢复也不改它。全部假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class LastBackupTimeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val out = File(app.cacheDir, "f21-backup.json")

    @Before
    fun clean() {
        files.cleanUp()
        out.delete()
    }

    @After
    fun tearDown() {
        files.cleanUp()
        out.delete()
    }

    private fun writer(hub: LedgerHub) = AppBackupFiles(hub, app.contentResolver) { File(it.path!!).delete() }

    // F21-5：旧版本升级上来、或全新安装，都没有这个设置
    @Test
    fun `F21-5 a fresh phone has never been backed up`() = timed {
        val c = files.start()

        assertNull(c.hub.lastBackupAt())
    }

    // F21-1：写成功后记下当时的时间
    @Test
    fun `F21-1 a successful backup records the time it finished`() = timed {
        val c = files.start()
        files.now += 5_000

        assertEquals(true, writer(c.hub).writeTo(Uri.fromFile(out)))

        assertEquals(files.now, c.hub.lastBackupAt())
    }

    // F21-1：再备份一次，换成新的时间
    @Test
    fun `F21-1 a second backup replaces the time`() = timed {
        val c = files.start()
        writer(c.hub).writeTo(Uri.fromFile(out))
        val first = files.now
        files.now += 3 * 24 * 3600_000L

        writer(c.hub).writeTo(Uri.fromFile(out))

        assertEquals(first + 3 * 24 * 3600_000L, c.hub.lastBackupAt())
    }

    // F21-1：存在登记库的设置里，重新打开应用还在
    @Test
    fun `F21-1 the time survives closing and reopening the app`() = timed {
        val c = files.start()
        writer(c.hub).writeTo(Uri.fromFile(out))
        val at = files.now
        files.stop(c)

        val again = files.start()

        assertEquals(at, again.hub.lastBackupAt())
        assertEquals(at.toString(), files.setting(LedgerFiles.META, "backup.lastAt"))
    }

    // F21-1：写到一半失败不记
    @Test
    fun `F21-1 a write that fails is not recorded`() = timed {
        val uri = Uri.parse("content://fake/f21")
        val failing = object : OutputStream() {
            override fun write(b: Int) = throw IOException("no space")
            override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("no space")
        }
        shadowOf(app.contentResolver).registerOutputStream(uri, failing)
        val c = files.start()

        assertThrows(IOException::class.java) { timed { writer(c.hub).backupTo(uri) } }

        assertNull(c.hub.lastBackupAt())
    }

    // F21-1：文件打不开（取消、没权限）也不记
    @Test
    fun `F21-1 a file that cannot be opened is not recorded`() = timed {
        val c = files.start()
        val missing = Uri.fromFile(File(app.cacheDir, "no-such-dir/backup.json"))

        assertThrows(IOException::class.java) { timed { writer(c.hub).backupTo(missing) } }

        assertNull(c.hub.lastBackupAt())
    }

    // F21-1：备份文件里没有这个设置，整机恢复也不改它
    @Test
    fun `F21-1 the time is not in the backup file and a restore leaves it alone`() = timed {
        val c = files.start()
        writer(c.hub).writeTo(Uri.fromFile(out))
        val at = files.now
        assertFalse("备份文件不该带上这个设置", out.readText().contains("backup.lastAt"))
        val backup = c.hub.backup()
        files.now += 24 * 3600_000L

        c.hub.restoreOk(backup)

        assertEquals(at, c.hub.lastBackupAt())
    }
}
