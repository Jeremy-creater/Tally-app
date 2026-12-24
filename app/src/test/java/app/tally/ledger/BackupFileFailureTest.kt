package app.tally.ledger

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.data.AppBackupFiles
import app.tally.data.BackupTooLargeException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 备份写到一半失败不留半个文件；选错超大文件、或大到读不下时不闪退。全部假数据。 */
@RunWith(AndroidJUnit4::class)
class BackupFileFailureTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val out = File(app.cacheDir, "backup-failure.json")
    private val uri = Uri.parse("content://fake/backup")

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

    private fun backupFiles(discard: (Uri) -> Unit = {}) = AppBackupFiles(files.start().hub, app.contentResolver, discard)

    @Test
    fun `a write that fails halfway leaves no half file behind`() {
        val halfway = object : OutputStream() {
            override fun write(b: Int) = throw IOException("no space")
            override fun write(b: ByteArray, off: Int, len: Int) {
                out.writeBytes(b.copyOfRange(off, off + len / 2))
                throw IOException("no space")
            }
        }
        shadowOf(app.contentResolver).registerOutputStream(uri, halfway)
        val target = backupFiles(discard = { if (it == uri) out.delete() })

        assertThrows(IOException::class.java) { timed { target.backupTo(uri) } }

        assertFalse("半个文件要删掉", out.exists())
    }

    @Test
    fun `a file that cannot be opened is left alone`() {
        val discarded = mutableListOf<Uri>()
        val missing = Uri.fromFile(File(app.cacheDir, "no-such-dir/backup.json"))
        val target = backupFiles(discard = { discarded += it })

        assertThrows(IOException::class.java) { timed { target.backupTo(missing) } }

        assertEquals("没打开就没写过，别删人家的文件", emptyList<Uri>(), discarded)
    }

    @Test
    fun `a huge file that is not a backup is refused without reading it all`() {
        var served = 0
        val huge = object : InputStream() {
            override fun read(): Int {
                if (++served > 1_000_000) throw IOException("read too much")
                return 'x'.code
            }
        }
        shadowOf(app.contentResolver).registerInputStream(uri, huge)
        val target = backupFiles()

        var result: AppBackupDecodeResult? = null
        timed { result = target.readFrom(uri) }

        assertEquals(AppBackupDecodeResult.Corrupt, result)
    }

    @Test
    fun `running out of memory while reading is reported, not a crash`() {
        val tooBig = object : InputStream() {
            private var first = true
            override fun read(): Int {
                if (first) {
                    first = false
                    return '{'.code
                }
                throw OutOfMemoryError("fake")
            }
        }
        shadowOf(app.contentResolver).registerInputStream(uri, tooBig)
        val target = backupFiles()

        assertThrows(BackupTooLargeException::class.java) { timed { target.readFrom(uri) } }
    }
}
