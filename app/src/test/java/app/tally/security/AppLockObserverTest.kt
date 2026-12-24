package app.tally.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.lock.PinHasher
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** FX-7 守卫：锁着的时候不能关锁，也不能换密码。 */
@RunWith(AndroidJUnit4::class)
class AppLockObserverTest {
    private val db = inMemoryDb()
    private val repo = LockSettingsRepository(db, PinHasher(1000))
    private val lock = AppLockObserver(repo, clock = { 0L })

    @After
    fun close() = db.close()

    @Test
    fun `while locked, disable and enable are refused and the stored PIN is unchanged`(): Unit = runBlocking {
        repo.setPin("123456")
        val hash = db.settingDao().get(LockSettingsRepository.KEY_PIN_HASH)
        lock.load()
        assertEquals(LockGate.Locked, lock.gate.value)

        assertFalse(lock.disable())
        assertFalse(lock.enable("000000"))

        assertEquals(LockGate.Locked, lock.gate.value)
        assertTrue(lock.enabled.value)
        assertTrue(repo.isEnabled())
        assertEquals(hash, db.settingDao().get(LockSettingsRepository.KEY_PIN_HASH))
        assertTrue(repo.verifyPin("123456"))
        assertFalse(repo.verifyPin("000000"))
    }

    @Test
    fun `before the settings are read, disable and enable do nothing`(): Unit = runBlocking {
        repo.setPin("123456")

        assertFalse(lock.disable())
        assertFalse(lock.enable("000000"))

        assertTrue(repo.isEnabled())
        assertTrue(repo.verifyPin("123456"))
    }
}
