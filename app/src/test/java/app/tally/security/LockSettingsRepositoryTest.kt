package app.tally.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.lock.PinHasher
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 应用锁设置存在本机 setting 表里：只存加盐哈希，不存明文密码。 */
@RunWith(AndroidJUnit4::class)
class LockSettingsRepositoryTest {
    private val db = inMemoryDb()
    private val repo = LockSettingsRepository(db, PinHasher(1000))

    @After
    fun close() = db.close()

    private fun rows(): List<Pair<String, String>> {
        val c = db.openHelper.readableDatabase.query("SELECT `key`, value FROM setting")
        val out = mutableListOf<Pair<String, String>>()
        c.use { while (it.moveToNext()) out += it.getString(0) to it.getString(1) }
        return out
    }

    @Test
    fun `W11-17 setPin stores only a salted hash, verifyPin accepts the right PIN only`(): Unit = runBlocking {
        assertFalse(repo.isEnabled())
        repo.setPin("123456")
        val all = rows()
        assertTrue(all.toString(), all.none { (_, v) -> v.contains("123456") })
        val hash = all.single { it.first == "lock.pinHash" }.second
        assertTrue(hash, hash.startsWith("pbkdf2-sha256$"))
        assertTrue(repo.isEnabled())
        assertTrue(repo.verifyPin("123456"))
        assertFalse(repo.verifyPin("654321"))
    }

    // 追加：关掉后不再上锁，也不留旧的密码哈希
    @Test
    fun `disable turns the lock off and removes every lock setting`(): Unit = runBlocking {
        repo.setPin("123456")
        repo.disable()
        assertFalse(repo.isEnabled())
        assertEquals(emptyList<String>(), rows().map { it.first }.filter { it.startsWith("lock.") })
        assertFalse(repo.verifyPin("123456"))
    }

    // 追加：不合规则的密码不能设
    @Test
    fun `setPin rejects a PIN that is not six ASCII digits and stores nothing`(): Unit = runBlocking {
        for (bad in listOf("12345", "１２３４５６", "abcdef", "")) {
            try {
                repo.setPin(bad)
                fail("<$bad> must be rejected")
            } catch (e: IllegalArgumentException) {
                assertTrue(true)
            }
        }
        assertFalse(repo.isEnabled())
        assertEquals(emptyList<Pair<String, String>>(), rows().filter { it.first.startsWith("lock.") })
    }
}
