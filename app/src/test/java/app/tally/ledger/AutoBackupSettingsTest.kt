package app.tally.ledger

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.AutoBackupError
import app.tally.core.backup.AutoBackupFailure
import app.tally.core.backup.AutoBackupSettings
import app.tally.data.AppBackupFiles
import app.tally.data.inMemoryDb
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.io.File
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F21-8～F21-12：自动备份的三个设置（文件夹、上次自动备份时间、失败原因）存在登记库 meta.db 里，
 * 不进备份文件，整机恢复也不改。全部假数据、真文件；读回一律用原始 SQL。
 */
@RunWith(AndroidJUnit4::class)
class AutoBackupSettingsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val out = File(app.cacheDir, "wi5-backup.json")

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

    private fun raw(key: String): String? = files.setting(LedgerFiles.META, key)

    private fun autoRows(): List<Pair<String, String>> = files.settings(LedgerFiles.META).filter { it.first.startsWith("backup.auto") }

    // 5.1：全新的手机，自动备份是关着的，三个设置都没有
    @Test
    fun `5_1 a fresh phone has auto backup off and no auto keys`() = timed {
        val c = files.start()

        val s = c.hub.autoBackupSettings()

        assertEquals(AutoBackupSettings(folder = null, lastAt = null, error = null), s)
        assertFalse(s.enabled)
        assertEquals(emptyList<Pair<String, String>>(), autoRows())
    }

    // 5.1（补）：选了文件夹后关掉重开还在
    @Test
    fun `5_1b the settings survive closing and reopening`() = timed {
        val c = files.start()
        c.hub.setAutoFolder(URI_A)
        c.hub.markAutoBackedUp(T1)
        c.hub.markAutoFailed(T2, AutoBackupFailure.Ledger("旅行"))
        files.stop(c)

        val again = files.start()

        assertEquals(
            AutoBackupSettings(URI_A, T1, AutoBackupError(T2, AutoBackupFailure.Ledger("旅行"))),
            again.hub.autoBackupSettings(),
        )
        assertTrue(again.hub.autoBackupSettings().enabled)
        assertEquals(URI_A, raw(KEY_FOLDER))
        assertEquals(T1.toString(), raw(KEY_LAST))
        assertEquals(AutoBackupError.encode(T2, AutoBackupFailure.Ledger("旅行")), raw(KEY_ERROR))
    }

    // 5.3：成功一次，两个时间都记成那一刻，失败原因清掉
    @Test
    fun `5_3 a success marks both times and clears the error`() = timed {
        val c = files.start()
        c.hub.setAutoFolder(URI_A)
        c.hub.markAutoFailed(T1, AutoBackupFailure.Write)
        files.now += 60_000

        c.hub.markAutoBackedUp(files.now)

        val s = c.hub.autoBackupSettings()
        assertEquals(files.now, s.lastAt)
        assertEquals(files.now, c.hub.lastBackupAt())
        assertNull(s.error)
        assertEquals(files.now.toString(), raw(KEY_LAST))
        assertEquals(files.now.toString(), raw("backup.lastAt"))
        assertNull(raw(KEY_ERROR))
    }

    // 5.4a：失败不动已有的两个时间
    @Test
    fun `5_4a a failure records the error and leaves existing times alone`() = timed {
        val c = files.start()
        c.hub.setAutoFolder(URI_A)
        c.hub.markAutoBackedUp(T0)

        c.hub.markAutoFailed(T1, AutoBackupFailure.Folder)

        val s = c.hub.autoBackupSettings()
        assertEquals(T0, s.lastAt)
        assertEquals(T0, c.hub.lastBackupAt())
        assertEquals(AutoBackupError(T1, AutoBackupFailure.Folder), s.error)
        assertEquals(AutoBackupError.encode(T1, AutoBackupFailure.Folder), raw(KEY_ERROR))
        assertEquals(T0.toString(), raw(KEY_LAST))
    }

    // 5.4b：从没成功过时失败，两个时间仍然没有
    @Test
    fun `5_4b a failure with no earlier success leaves both times absent`() = timed {
        val c = files.start()
        c.hub.setAutoFolder(URI_A)

        c.hub.markAutoFailed(T1, AutoBackupFailure.Write)

        val s = c.hub.autoBackupSettings()
        assertNull(s.lastAt)
        assertNull(c.hub.lastBackupAt())
        assertNull(raw(KEY_LAST))
        assertNull(raw("backup.lastAt"))
        assertEquals(AutoBackupError(T1, AutoBackupFailure.Write), s.error)
    }

    // 5.5：换文件夹清掉自动备份时间和失败原因；关掉清掉全部三个；手动的“上次备份”都不动
    @Test
    fun `5_5 changing the folder and turning off clear the right keys`() = timed {
        val c = files.start()
        c.hub.setAutoFolder(URI_A)
        c.hub.markAutoBackedUp(T1)
        c.hub.markAutoFailed(T2, AutoBackupFailure.Write)

        c.hub.setAutoFolder(URI_B)

        assertEquals(AutoBackupSettings(URI_B, null, null), c.hub.autoBackupSettings())
        assertEquals(listOf(KEY_FOLDER to URI_B), autoRows())
        assertEquals(T1, c.hub.lastBackupAt())

        c.hub.disableAutoBackup()

        assertEquals(AutoBackupSettings(), c.hub.autoBackupSettings())
        assertFalse(c.hub.autoBackupSettings().enabled)
        assertEquals(emptyList<Pair<String, String>>(), autoRows())
        assertEquals(T1, c.hub.lastBackupAt())
    }

    // 5.6：备份文件里没有这三个设置（也没有文件夹地址），整机恢复后三个值原样
    @Test
    fun `5_6 a full restore leaves the settings alone and the backup carries none of them`() = timed {
        val c = files.start()
        c.hub.setAutoFolder(URI_SYNC)
        c.hub.markAutoBackedUp(T1)
        c.hub.markAutoFailed(T2, AutoBackupFailure.Write)
        val before = autoRows()
        val beforeSettings = c.hub.autoBackupSettings()

        val writer = AppBackupFiles(c.hub, app.contentResolver) { File(it.path!!).delete() }
        assertTrue(writer.writeTo(Uri.fromFile(out)))
        val text = out.readText(Charsets.UTF_8)
        for (needle in listOf(KEY_FOLDER, KEY_LAST, KEY_ERROR, "com.example.sync", "Tally备份", "Tally%E5%A4%87%E4%BB%BD")) {
            assertFalse("备份文件不该带上 $needle", text.contains(needle))
        }
        // 写成功会把手动的“上次备份”记下，但不碰自动备份的三个设置
        assertEquals(before, autoRows())

        val decoded = AppBackupCodec.decode(text) as AppBackupDecodeResult.Full
        files.now += 24 * 3600_000L
        c.hub.restoreOk(decoded.backup)

        assertEquals(before, autoRows())
        assertEquals(beforeSettings, c.hub.autoBackupSettings())
    }

    // 5.7：单账本测试模式（没有登记库）：什么都不做、不抛异常，一直是“没开”
    @Test
    fun `5_7 single-ledger mode ignores every change and reports off`() = timed {
        val db = inMemoryDb()
        try {
            val hub = LedgerHub.single(db, clock = { files.now }, zone = UiFixture.zone)
            val calls: List<suspend () -> Unit> = listOf(
                { hub.setAutoFolder(URI_A) },
                { hub.markAutoBackedUp(T1) },
                { hub.markAutoFailed(T2, AutoBackupFailure.Folder) },
                { hub.disableAutoBackup() },
            )
            for ((i, call) in calls.withIndex()) {
                call()
                assertEquals("call $i", AutoBackupSettings(), hub.autoBackupSettings())
                assertFalse("call $i", hub.autoBackupSettings().enabled)
                assertNull("call $i", hub.lastBackupAt())
            }
        } finally {
            db.close()
        }
    }

    /**
     * 5.2：按 PRD 写的纯模型，对随机操作序列逐步比对 meta.db 里读回的值（不变式 I1～I6）。
     * 没开（没有文件夹）时的成功只记手动的“上次备份”、失败什么都不记，保证“关着 = 三个设置都没有”。
     */
    private data class Model(val folder: String?, val autoLastAt: Long?, val error: String?, val lastAt: Long?)

    private sealed class Op {
        data class SetFolder(val uri: String) : Op()
        data class Success(val at: Long) : Op()
        data class Failure(val at: Long, val reason: AutoBackupFailure) : Op()
        data object Disable : Op()
        data object Reopen : Op()
    }

    private fun Model.apply(op: Op): Model = when (op) {
        is Op.SetFolder -> copy(folder = op.uri, autoLastAt = null, error = null)
        is Op.Success -> if (folder == null) copy(lastAt = op.at) else copy(autoLastAt = op.at, error = null, lastAt = op.at)
        is Op.Failure -> if (folder == null) this else copy(error = AutoBackupError.encode(op.at, op.reason))
        Op.Disable -> copy(folder = null, autoLastAt = null, error = null)
        Op.Reopen -> this
    }

    @Test
    fun `5_2 random operation sequences match the model after every step`() = timed(300_000) {
        val reasons = listOf(AutoBackupFailure.Folder, AutoBackupFailure.Write, AutoBackupFailure.Ledger("旅行"))
        for (seed in 1..25) {
            files.cleanUp()
            val rnd = Random(seed)
            var c: AppContainer = files.start()
            files.stop(c)
            files.put(LedgerFiles.META, "backup.lastAt", T0.toString())
            c = files.start()
            var model = Model(null, null, null, T0)
            var t = T0
            repeat(12) { step ->
                t += rnd.nextLong(1, 300_000_001)
                val op = when (rnd.nextInt(6)) {
                    0 -> Op.SetFolder(URI_A)
                    1 -> Op.SetFolder(URI_B)
                    2 -> Op.Success(t)
                    3 -> Op.Failure(t, reasons[rnd.nextInt(reasons.size)])
                    4 -> Op.Disable
                    else -> Op.Reopen
                }
                when (op) {
                    is Op.SetFolder -> c.hub.setAutoFolder(op.uri)
                    is Op.Success -> c.hub.markAutoBackedUp(op.at)
                    is Op.Failure -> c.hub.markAutoFailed(op.at, op.reason)
                    Op.Disable -> c.hub.disableAutoBackup()
                    Op.Reopen -> {
                        files.stop(c)
                        c = files.start()
                    }
                }
                model = model.apply(op)
                val msg = "seed $seed step $step $op"
                assertEquals(msg, model.folder, raw(KEY_FOLDER))
                assertEquals(msg, model.autoLastAt?.toString(), raw(KEY_LAST))
                assertEquals(msg, model.error, raw(KEY_ERROR))
                assertEquals(msg, model.lastAt, c.hub.lastBackupAt())
                assertEquals(
                    msg,
                    AutoBackupSettings(model.folder, model.autoLastAt, AutoBackupError.decode(model.error)),
                    c.hub.autoBackupSettings(),
                )
            }
        }
    }

    private companion object {
        const val KEY_FOLDER = "backup.autoFolder"
        const val KEY_LAST = "backup.autoLastAt"
        const val KEY_ERROR = "backup.autoError"
        const val URI_A = "content://com.example.docs/tree/primary%3AA"
        const val URI_B = "content://com.example.docs/tree/primary%3AB"
        const val URI_SYNC = "content://com.example.sync/tree/primary%3ATally备份"
        val T0 = UiFixture.now - 10 * 24 * 3600_000L
        val T1 = UiFixture.now - 5 * 24 * 3600_000L
        val T2 = UiFixture.now - 2 * 24 * 3600_000L
    }
}
