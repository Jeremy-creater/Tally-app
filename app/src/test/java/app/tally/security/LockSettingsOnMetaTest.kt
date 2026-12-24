package app.tally.security

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.lock.BootTime
import app.tally.core.lock.PinHasher
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.data.meta.MetaDatabase
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 应用锁设置放在全 App 共用的 meta.db 里，行为和放在 tally.db 里完全一样（F11-7）。 */
@RunWith(AndroidJUnit4::class)
class LockSettingsOnMetaTest {
    private val hasher = PinHasher(1000)
    private var boot = BootTime("1", 10_000)
    private val opened = mutableListOf<RoomDatabase>()
    private val meta = newMeta()

    private fun newMeta(): MetaDatabase =
        MetaDatabase.builder(ApplicationProvider.getApplicationContext(), null).build().also { opened += it }

    private fun newLedger(): TallyDatabase = inMemoryDb().also { opened += it }

    private fun metaRepo(db: MetaDatabase = meta, clock: () -> BootTime = { boot }) =
        LockSettingsRepository(db, db.settingDao(), hasher, clock)

    @After
    fun close() {
        runBlocking { opened.forEach { it.withTransaction { } } }
        opened.forEach { it.close() }
    }

    private fun settingRows(db: RoomDatabase): List<Pair<String, String>> =
        db.openHelper.readableDatabase.query("SELECT `key`, value FROM setting ORDER BY `key`").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }

    private fun lockKeys(db: RoomDatabase) = settingRows(db).map { it.first }.filter { it.startsWith("lock.") }.toSet()

    @Test
    fun `M6-4_01 on meta setPin stores only a salted hash and verify accepts only the right PIN`(): Unit = runBlocking {
        val repo = metaRepo()
        assertFalse(repo.isEnabled())
        repo.setPin("123456")
        val all = settingRows(meta)
        assertTrue(all.toString(), all.none { (_, v) -> v.contains("123456") })
        val hash = all.single { it.first == "lock.pinHash" }.second
        assertTrue(hash, hash.startsWith("pbkdf2-sha256$"))
        assertEquals("true", all.single { it.first == "lock.enabled" }.second)
        assertTrue(repo.isEnabled())
        assertTrue(repo.verifyPin("123456"))
        assertFalse(repo.verifyPin("654321"))
    }

    @Test
    fun `M6-4_02 disable on meta removes every lock row`(): Unit = runBlocking {
        val repo = metaRepo()
        repo.setPin("123456")
        repeat(3) { assertEquals(PinAttempt.Wrong, repo.attemptPin("000000")) }
        assertEquals(3, repo.failureCount())
        repo.disable()
        assertEquals(emptySet<String>(), lockKeys(meta))
        assertFalse(repo.isEnabled())
        assertEquals(0, repo.failureCount())
    }

    @Test
    fun `M6-4_03 invalid PINs are rejected and nothing is stored in meta`(): Unit = runBlocking {
        val repo = metaRepo()
        for (bad in listOf("12345", "１２３４５６", "abcdef", "")) {
            try {
                repo.setPin(bad)
                fail("accepted invalid PIN '$bad'")
            } catch (e: IllegalArgumentException) {
                assertTrue(true)
            }
        }
        assertEquals(emptySet<String>(), lockKeys(meta))
        assertFalse(repo.isEnabled())
    }

    @Test
    fun `M6-4_04 the wait starts at the 5th wrong PIN and survives a new repository on the same meta`(): Unit = runBlocking {
        metaRepo().setPin("123456")
        repeat(4) { assertEquals(PinAttempt.Wrong, metaRepo().attemptPin("000000")) }
        assertEquals(0L, metaRepo().lockoutRemainingMs())
        assertEquals(PinAttempt.Wrong, metaRepo().attemptPin("000000"))
        assertEquals(30_000L, metaRepo().lockoutRemainingMs())
        assertEquals(PinAttempt.Waiting(30_000), metaRepo().attemptPin("123456"))
        assertTrue(lockKeys(meta).contains("lock.lockout"))
    }

    @Test
    fun `M6-4_05 n simultaneous wrong guesses on meta are evaluated exactly min(n, 5) times`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 12), Arb.int(1..20)) { n ->
            val db = newMeta()
            metaRepo(db).setPin("123456")
            val results = coroutineScope {
                (1..n).map { async(Dispatchers.Default) { metaRepo(db).attemptPin("000000") } }.awaitAll()
            }
            val evaluated = minOf(n, 5)
            assertEquals("n=$n", evaluated, results.count { it == PinAttempt.Wrong })
            assertEquals("n=$n", n - evaluated, results.count { it is PinAttempt.Waiting })
            assertEquals("n=$n", evaluated, metaRepo(db).failureCount())
        }
    }

    private sealed interface Op {
        data class SetPin(val pin: String) : Op
        data class Attempt(val pin: String) : Op
        data class Verify(val pin: String) : Op
        data object Disable : Op
        data object ClearLockout : Op
        data class Advance(val ms: Long) : Op
        data object Reboot : Op
    }

    /** 一边的状态：一个库、一个假的开机时钟；每一步都用新的仓库实例。 */
    private class Side(val db: RoomDatabase, val newRepo: (() -> BootTime) -> LockSettingsRepository) {
        var boot = BootTime("1", 10_000)
        private var boots = 1
        fun repo() = newRepo { boot }

        suspend fun run(op: Op): Any = when (op) {
            is Op.SetPin -> repo().setPin(op.pin).let { Unit }
            is Op.Attempt -> repo().attemptPin(op.pin)
            is Op.Verify -> repo().verifyPin(op.pin)
            Op.Disable -> repo().disable().let { Unit }
            Op.ClearLockout -> repo().clearLockout().let { Unit }
            is Op.Advance -> { boot = boot.copy(elapsedMs = boot.elapsedMs + op.ms); Unit }
            Op.Reboot -> { boots++; boot = BootTime("$boots", 5_000); Unit }
        }
    }

    @Test
    fun `M6-4_06 tally-backed and meta-backed repositories behave identically for any operation sequence`(): Unit = runBlocking {
        val pins = Arb.element("123456", "222222")
        val tries = Arb.element("123456", "222222", "000000")
        val op: Arb<Op> = Arb.choice(
            pins.map { Op.SetPin(it) },
            tries.map { Op.Attempt(it) },
            tries.map { Op.Verify(it) },
            Arb.element(Op.Disable, Op.ClearLockout, Op.Reboot),
            Arb.element(1L, 29_999L, 30_000L, 900_000L).map { Op.Advance(it) },
        )
        checkAll(PropTestConfig(iterations = 20), Arb.list(op, 1..15)) { ops ->
            val ledger = newLedger()
            val m = newMeta()
            val legacy = Side(ledger) { clock -> LockSettingsRepository(ledger, hasher, bootClock = clock) }
            val onMeta = Side(m) { clock -> LockSettingsRepository(m, m.settingDao(), hasher, clock) }
            val a = ops.map { legacy.run(it) }
            val b = ops.map { onMeta.run(it) }
            assertEquals("ops=$ops", a, b)
            assertEquals("ops=$ops", lockKeys(ledger), lockKeys(m))
            val l = legacy.repo()
            val r = onMeta.repo()
            assertEquals("ops=$ops", l.isEnabled(), r.isEnabled())
            assertEquals("ops=$ops", l.failureCount(), r.failureCount())
            assertEquals("ops=$ops", l.lockoutRemainingMs(), r.lockoutRemainingMs())
        }
    }

    @Test
    fun `M6-4_07 a meta-backed repository ignores lock rows planted in a ledger database`(): Unit = runBlocking {
        val ledger = newLedger()
        val planted = LockSettingsRepository(ledger, hasher, bootClock = { boot })
        planted.setPin("123456")
        repeat(5) { assertEquals(PinAttempt.Wrong, planted.attemptPin("000000")) }
        assertEquals(setOf("lock.enabled", "lock.pinHash", "lock.lockout"), lockKeys(ledger))

        val repo = metaRepo()
        assertFalse(repo.isEnabled())
        assertEquals(0, repo.failureCount())
        assertFalse(repo.verifyPin("123456"))
    }
}
