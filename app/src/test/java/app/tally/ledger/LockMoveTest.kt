package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.NotificationRepository
import app.tally.data.meta.LedgerRegistry
import app.tally.data.meta.MetaDatabase
import app.tally.ledger.LedgerFiles.Companion.MARKER
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.security.LockSettingsRepository
import app.tally.security.PinAttempt
import app.tally.ui.AppContainer
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 应用锁从 tally.db 搬到 meta.db（决策 A、8）：先在 meta 的一个事务里写锁和标记 `meta.lockMigrated=1`，
 * 提交后才删 tally.db 里的旧行；中途任何一步断掉，下次启动都能收拢。全部假数据、真文件。
 */
@RunWith(AndroidJUnit4::class)
class LockMoveTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    /** 老版本的 tally.db：开着锁（密码 [pin]），输错过 [wrong] 次，还开着自动记账。 */
    private fun oldInstall(pin: String = "123456", wrong: Int = 3) = runBlocking {
        files.withTally { db ->
            NotificationRepository(db) { files.now }.setEnabled(true)
            val repo = LockSettingsRepository(db, files.hasher) { files.boot }
            repo.setPin(pin)
            repeat(wrong) { assertEquals(PinAttempt.Wrong, repo.attemptPin("000000")) }
        }
    }

    /** 不经过 hub，直接在 meta.db 上用一个新的锁设置仓库，用完关库。 */
    private suspend fun <T> withMetaRepo(block: suspend (LockSettingsRepository) -> T): T {
        val meta = MetaDatabase.builder(app).build()
        try {
            return block(LockSettingsRepository(meta, meta.settingDao(), files.hasher) { files.boot })
        } finally {
            meta.close()
        }
    }

    @Test
    fun `M6-5_04 the lock moves to meta and still works with the old PIN and old count`() = runBlocking {
        oldInstall()
        val old = files.lockRows(TALLY)
        assertEquals(3, old.size)

        val container = files.start()
        files.stop(container)
        assertEquals(old, files.lockRows(META))
        assertEquals("1", files.setting(META, MARKER))
        assertEquals(emptyList<Pair<String, String>>(), files.lockRows(TALLY))
        assertEquals("true", files.setting(TALLY, NotificationRepository.ENABLED_KEY))
        assertTrue(files.setting(TALLY, NotificationRepository.ENABLED_AT_KEY) != null)

        val again = files.start()
        assertEquals(3, again.lockSettings.failureCount())
        assertEquals(PinAttempt.Accepted, again.lockSettings.attemptPin("123456"))
    }

    @Test
    fun `M6-5_05 the lock move is idempotent and the marker stops it overwriting a newer lock`() = runBlocking {
        oldInstall()
        files.stop(files.start())
        val first = files.lockRows(META)
        assertEquals(3, first.size)
        repeat(3) {
            files.stop(files.start())
            assertEquals(first, files.lockRows(META))
            assertEquals(emptyList<Pair<String, String>>(), files.lockRows(TALLY))
        }

        val c = files.start()
        c.lockSettings.setPin("222222")
        files.stop(c)
        val newer = files.lockRows(META)
        assertNotEquals(first, newer)
        // 一份过时的旧锁又出现在 tally.db 里（比如老备份留下的）
        val stale = first.toMap()
        files.put(TALLY, LockSettingsRepository.KEY_PIN_HASH, stale.getValue(LockSettingsRepository.KEY_PIN_HASH))
        files.put(TALLY, LockSettingsRepository.KEY_ENABLED, "true")

        val after = files.start()
        assertEquals(PinAttempt.Accepted, after.lockSettings.attemptPin("222222"))
        assertEquals(PinAttempt.Wrong, after.lockSettings.attemptPin("123456"))
        files.stop(after)
        assertEquals(newer.toMap().getValue(LockSettingsRepository.KEY_PIN_HASH), files.setting(META, LockSettingsRepository.KEY_PIN_HASH))
        assertEquals(emptyList<Pair<String, String>>(), files.lockRows(TALLY))
    }

    @Test
    fun `M6-5_06 if meta cannot be written the old lock stays in tally_db and the next start retries`() = runBlocking {
        oldInstall()
        val old = files.lockRows(TALLY)
        // meta.db 的位置被一个目录占着，打不开
        val blocker = files.path(META)
        assertTrue(blocker.mkdirs())
        File(blocker, "keep").writeText("x")

        try {
            files.track(AppContainer.get(app))
            fail("start must fail rather than run without its lock")
        } catch (e: Exception) {
            // 期望的失败：打不开 meta.db
        }
        assertEquals(old, files.lockRows(TALLY))

        blocker.deleteRecursively()
        val container = files.track(AppContainer.get(app))
        assertEquals(PinAttempt.Accepted, container.lockSettings.attemptPin("123456"))
        files.stop(container)
        assertEquals("1", files.setting(META, MARKER))
        assertEquals(old.toMap().getValue(LockSettingsRepository.KEY_PIN_HASH), files.setting(META, LockSettingsRepository.KEY_PIN_HASH))
        assertEquals(emptyList<Pair<String, String>>(), files.lockRows(TALLY))
    }

    @Test
    fun `M6-5_10 a start that died after creating meta but before copying the lock is completed`() = runBlocking {
        val meta = MetaDatabase.builder(app).build()
        assertEquals(listOf(1L), LedgerRegistry(meta).list().map { it.id })
        meta.close()
        assertEquals(null, files.setting(META, MARKER))
        oldInstall()
        val old = files.lockRows(TALLY)
        assertEquals(3, old.size)

        val container = files.start()
        assertEquals(3, container.lockSettings.failureCount())
        files.stop(container)
        assertEquals(old, files.lockRows(META))
        assertEquals("1", files.setting(META, MARKER))
        assertEquals(emptyList<Pair<String, String>>(), files.lockRows(TALLY))
        assertEquals(listOf(1L), files.ledgerIds())

        val again = files.start()
        assertEquals(PinAttempt.Accepted, again.lockSettings.attemptPin("123456"))
    }

    @Test
    fun `M6-5_11 marker committed but old rows left in tally_db are deleted and meta is untouched`() = runBlocking {
        // meta 已经搬好：密码 222222，输错 2 次，标记已写
        withMetaRepo { repo ->
            repo.setPin("222222")
            repeat(2) { assertEquals(PinAttempt.Wrong, repo.attemptPin("000000")) }
        }
        files.put(META, MARKER, "1")
        // tally.db 还留着旧锁：密码 123456，输错 4 次
        oldInstall(pin = "123456", wrong = 4)
        val metaBefore = files.lockRows(META)
        assertEquals(3, files.lockRows(TALLY).size)

        val container = files.start()
        files.stop(container)
        assertEquals(emptyList<Pair<String, String>>(), files.lockRows(TALLY))
        assertEquals(metaBefore, files.lockRows(META))

        val c = files.start()
        assertEquals(2, c.lockSettings.failureCount())
        assertEquals(PinAttempt.Accepted, c.lockSettings.attemptPin("222222"))
        files.stop(c)
        assertEquals(PinAttempt.Wrong, withMetaRepo { it.attemptPin("123456") })

        val metaAfter = files.settings(META)
        val tallyAfter = files.settings(TALLY)
        files.stop(files.start())
        assertEquals(metaAfter, files.settings(META))
        assertEquals(tallyAfter, files.settings(TALLY))
    }
}
