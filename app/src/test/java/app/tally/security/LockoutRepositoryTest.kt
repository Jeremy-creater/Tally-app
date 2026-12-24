package app.tally.security

import android.app.Application
import android.provider.Settings
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.lock.BootTime
import app.tally.core.lock.PinHasher
import app.tally.data.BackupRepository
import app.tally.data.RestoreResult
import app.tally.data.WipeRepository
import app.tally.data.category
import app.tally.data.cnyEntry
import app.tally.data.inMemoryDb
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowSystemClock

/** 密码错误等待的存储和解锁入口（F6-4）。开机时间是假的（测试里改 [boot]），数据库是真的。 */
@RunWith(AndroidJUnit4::class)
class LockoutRepositoryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)
    private var boot = BootTime("1", 10_000)
    private var wall = UiFixture.now
    private fun newRepo() = LockSettingsRepository(db, hasher, bootClock = { boot })
    private val repo = newRepo()

    @After
    fun close() {
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun advance(ms: Long) {
        boot = boot.copy(elapsedMs = boot.elapsedMs + ms)
    }

    private suspend fun wrong(times: Int, r: LockSettingsRepository = repo) = repeat(times) {
        assertEquals(PinAttempt.Wrong, r.attemptPin("000000"))
    }

    @Test
    fun `M211-04 the correct PIN is refused while waiting and wall clock changes do nothing`(): Unit = runBlocking {
        val container = AppContainer(db, clock = { wall }, zone = UiFixture.zone, pinHasher = hasher, bootClock = { boot })
        container.lockSettings.setPin("123456")
        val lock = container.appLock
        lock.load()
        repeat(5) { assertEquals(false, lock.unlockWithPin("000000")) }

        assertEquals(false, lock.unlockWithPin("123456"))
        for (shift in listOf(86_400_000L, -2 * 86_400_000L)) {
            wall += shift
            assertEquals(PinAttempt.Waiting(30_000), container.lockSettings.attemptPin("123456"))
            assertEquals(false, lock.unlockWithPin("123456"))
        }
        assertEquals(LockGate.Locked, lock.gate.value)

        advance(29_999)
        assertEquals(PinAttempt.Waiting(1), container.lockSettings.attemptPin("123456"))
        advance(1)
        assertEquals(true, lock.unlockWithPin("123456"))
        assertEquals(LockGate.Unlocked, lock.gate.value)
    }

    @Test
    fun `M211-05 the count and the wait survive a new repository on the same database`(): Unit = runBlocking {
        repo.setPin("123456")
        wrong(4)
        val second = newRepo()
        assertEquals(4, second.failureCount())
        assertEquals(0L, second.lockoutRemainingMs())
        wrong(1, second)
        assertEquals(30_000L, newRepo().lockoutRemainingMs())
        assertEquals(PinAttempt.Waiting(30_000), newRepo().attemptPin("123456"))
    }

    @Test
    fun `a reboot restarts the wait once, and the new start is remembered`(): Unit = runBlocking {
        repo.setPin("123456")
        wrong(5)
        advance(20_000)
        boot = BootTime("2", 90_000)
        assertEquals(30_000L, repo.lockoutRemainingMs())
        advance(10_000)
        assertEquals(20_000L, newRepo().lockoutRemainingMs())
        advance(20_000)
        assertEquals(PinAttempt.Accepted, newRepo().attemptPin("123456"))
    }

    @Test
    fun `M211-06 ten simultaneous wrong guesses are evaluated only five times`(): Unit = runBlocking {
        repo.setPin("123456")
        val results = coroutineScope {
            (1..10).map { async(Dispatchers.Default) { newRepo().attemptPin("000000") } }.awaitAll()
        }
        assertEquals(5, results.count { it == PinAttempt.Wrong })
        assertEquals(5, results.count { it is PinAttempt.Waiting })
        assertEquals(5, repo.failureCount())
    }

    @Test
    fun `M211-07 a correct PIN, turning the lock off and changing the PIN reset the count`(): Unit = runBlocking {
        repo.setPin("123456")
        wrong(4)
        assertEquals(4, repo.failureCount())
        assertEquals(PinAttempt.Accepted, repo.attemptPin("123456"))
        assertEquals(0, repo.failureCount())

        wrong(4)
        repo.disable()
        assertEquals(0, repo.failureCount())

        repo.setPin("123456")
        wrong(5)
        repo.setPin("222222")
        assertEquals(0, repo.failureCount())
        assertEquals(PinAttempt.Accepted, repo.attemptPin("222222"))
    }

    @Test
    fun `M211-07 fingerprint success unlocks during a wait and resets the count`(): Unit = runBlocking {
        repo.setPin("123456")
        val lock = AppLockObserver(repo, clock = { wall })
        lock.load()
        repeat(5) { lock.unlockWithPin("000000") }
        assertEquals(5, repo.failureCount())

        lock.unlockVerified()
        assertEquals(LockGate.Unlocked, lock.gate.value)
        withTimeoutOrNull(5_000) { while (repo.failureCount() != 0) delay(10) }
        assertEquals(0, repo.failureCount())
        assertEquals(0L, repo.lockoutRemainingMs())
    }

    @Test
    fun `M211-07 backup leaves the wait out, restore and wipe keep it, failures delete nothing`(): Unit = runBlocking {
        val backup = BackupRepository(db, app.contentResolver)
        db.entryDao().insert(cnyEntry(db.category("三餐").id))
        val clean = backup.snapshot()
        repo.setPin("123456")
        repeat(20) {
            repo.attemptPin("000000")
            advance(900_000)
        }
        assertEquals(20, repo.failureCount())
        assertEquals(1, db.entryDao().count())
        assertTrue(repo.isEnabled())
        repo.attemptPin("000000")

        val s = backup.snapshot()
        assertTrue(s.settings.keys.none { it.startsWith("lock.") })
        val planted = clean.copy(settings = clean.settings + mapOf("lock.lockout" to "0:0:1", "lock.failures" to "0"))
        assertEquals(RestoreResult.Ok, backup.restore(planted))
        assertEquals(21, repo.failureCount())
        assertEquals(900_000L, repo.lockoutRemainingMs())

        WipeRepository(db).clearEntries()
        assertEquals(21, repo.failureCount())
        assertEquals(900_000L, repo.lockoutRemainingMs())
    }

    @Test
    fun `the real boot clock follows the boot count and time since boot, and the app container uses it`() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
        val clock = androidBootClock(app)
        val first = clock()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(42))
        val later = clock()
        assertEquals("7", first.bootId)
        assertEquals(42_000L, later.elapsedMs - first.elapsedMs)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 8)
        assertEquals("8", clock().bootId)

        runBlocking {
            val container = AppContainer(db, pinHasher = hasher, appContext = app)
            container.lockSettings.setPin("123456")
            repeat(5) { container.lockSettings.attemptPin("000000") }
            ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
            assertEquals(20_000L, container.lockSettings.lockoutRemainingMs())
            Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 9)
            assertEquals(30_000L, container.lockSettings.lockoutRemainingMs())
        }
    }
}
