package app.tally.security

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.lock.BootTime
import app.tally.core.lock.PinHasher
import app.tally.data.meta.MetaDatabase
import app.tally.core.ledger.LedgerType
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.data.meta.LedgerCreateResult
import app.tally.data.meta.LedgerRegistry
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.stringPattern
import io.kotest.property.checkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 投资账本密码的存储（F22-7，WI-11）：存在 meta.db 的 setting 表，每本账本一组 `ledgerLock.<id>.*` 键，
 * 只存加盐哈希；输错计数每本账本各自一份，和应用锁也分开。全部假数据。
 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class LedgerPinStoreTest {
    private val hasher = PinHasher(1000)
    private var boot = BootTime("1", 10_000)
    private val opened = mutableListOf<RoomDatabase>()
    private val meta = newMeta()

    private fun newMeta(): MetaDatabase =
        MetaDatabase.builder(ApplicationProvider.getApplicationContext(), null).build().also { opened += it }

    private fun store(db: MetaDatabase = meta, clock: () -> BootTime = { boot }) = LedgerPinStore(db, hasher, clock)

    private fun appRepo(db: MetaDatabase = meta, clock: () -> BootTime = { boot }) =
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

    private fun ledgerLockRows(db: RoomDatabase) = settingRows(db).filter { it.first.startsWith("ledgerLock.") }

    private fun put(db: RoomDatabase, key: String, value: String) =
        db.openHelper.writableDatabase.execSQL("INSERT OR REPLACE INTO setting (`key`, value) VALUES (?, ?)", arrayOf(key, value))

    // ---------- LockSettingsRepository with a key set ----------

    @Test
    fun `K-01 the default constructor still writes exactly the three app-lock keys`(): Unit = runBlocking {
        val repo = appRepo()
        repo.setPin("123456")
        repeat(5) { repo.attemptPin("000000") }
        assertEquals(setOf("lock.enabled", "lock.pinHash", "lock.lockout"), settingRows(meta).map { it.first }.toSet())
        assertEquals(listOf("lock.enabled", "lock.pinHash", "lock.lockout"), LockSettingsRepository.KEYS)
        assertEquals(LockSettingsRepository.KEYS, repo.keys.all)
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

    private class Side(val newRepo: (() -> BootTime) -> LockSettingsRepository) {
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
    fun `K-02 property ledger-key and app-key repositories behave identically`(): Unit = runBlocking {
        val pins = Arb.element("123456", "222222")
        val tries = Arb.element("123456", "222222", "000000")
        val op: Arb<Op> = Arb.choice(
            pins.map { Op.SetPin(it) },
            tries.map { Op.Attempt(it) },
            tries.map { Op.Verify(it) },
            Arb.element(Op.Disable, Op.ClearLockout, Op.Reboot),
            Arb.element(1L, 29_999L, 30_000L, 900_000L).map { Op.Advance(it) },
        )
        checkAll(PropTestConfig(seed = 20261222, iterations = 20), Arb.list(op, 1..15)) { ops ->
            val m1 = newMeta()
            val m2 = newMeta()
            val app = Side { clock -> LockSettingsRepository(m1, m1.settingDao(), hasher, clock) }
            val ledger = Side { clock -> LedgerPinStore(m2, hasher, clock).forLedger(7) }
            val a = ops.map { app.run(it) }
            val b = ops.map { ledger.run(it) }
            assertEquals("ops=$ops", a, b)
            val l = app.repo()
            val r = ledger.repo()
            assertEquals("ops=$ops", l.isEnabled(), r.isEnabled())
            assertEquals("ops=$ops", l.failureCount(), r.failureCount())
            assertEquals("ops=$ops", l.lockoutRemainingMs(), r.lockoutRemainingMs())
            val appSuffixes = settingRows(m1).map { it.first }.filter { it.startsWith("lock.") }.map { it.removePrefix("lock.") }.toSet()
            val ledgerSuffixes = settingRows(m2).map { it.first }.filter { it.startsWith("ledgerLock.7.") }.map { it.removePrefix("ledgerLock.7.") }.toSet()
            assertEquals("ops=$ops", appSuffixes, ledgerSuffixes)
            assertTrue("ops=$ops", settingRows(m2).none { it.first.startsWith("lock.") })
        }
    }

    // ---------- LedgerPinStore ----------

    @Test
    fun `P-01 only a well-formed salted hash is stored`(): Unit = runBlocking {
        store().forLedger(2).setPin("246810")
        val rows = settingRows(meta)
        assertEquals("true", rows.single { it.first == "ledgerLock.2.enabled" }.second)
        val hash = rows.single { it.first == "ledgerLock.2.pinHash" }.second
        assertTrue(hash, PinHasher.isWellFormed(hash))
        assertTrue(hash, hash.startsWith("pbkdf2-sha256$"))
        assertTrue(rows.toString(), rows.none { (_, v) -> v.contains("246810") })
        assertTrue(rows.toString(), rows.none { it.first.startsWith("lock.") })
        assertTrue(store().forLedger(2).isEnabled())
    }

    @Test
    fun `P-02 property setPin then attemptPin round trip`(): Unit = runBlocking {
        val pin = Arb.stringPattern("[0-9]{6}")
        checkAll(PropTestConfig(seed = 20261222, iterations = 30), pin, pin, Arb.long(1L..50L)) { p, q0, id ->
            val q = if (q0 == p) (if (p == "000000") "000001" else "000000") else q0
            val db = newMeta()
            val s = store(db)
            s.forLedger(id).setPin(p)
            assertEquals("p=$p q=$q id=$id", PinAttempt.Wrong, s.forLedger(id).attemptPin(q))
            assertEquals(1, s.forLedger(id).failureCount())
            assertTrue(settingRows(db).any { it.first == "ledgerLock.$id.lockout" })
            assertEquals("p=$p q=$q id=$id", PinAttempt.Accepted, s.forLedger(id).attemptPin(p))
            assertEquals(0, s.forLedger(id).failureCount())
            assertTrue(settingRows(db).none { it.first == "ledgerLock.$id.lockout" })
        }
    }

    @Test
    fun `P-03 five wrong tries on A put only A into waiting`(): Unit = runBlocking {
        appRepo().setPin("123456")
        store().forLedger(2).setPin("246810")
        store().forLedger(3).setPin("112233")
        repeat(5) {
            assertEquals(PinAttempt.Wrong, store().forLedger(2).attemptPin("000000"))
            assertTrue(settingRows(meta).none { it.first == "lock.lockout" })
        }
        assertEquals(PinAttempt.Waiting(30_000), store().forLedger(2).attemptPin("246810"))
        assertEquals(0, store().forLedger(3).failureCount())
        assertEquals(PinAttempt.Accepted, store().forLedger(3).attemptPin("112233"))
        assertEquals(PinAttempt.Accepted, appRepo().attemptPin("123456"))
        assertTrue(settingRows(meta).none { it.first == "lock.lockout" })
        assertTrue(settingRows(meta).any { it.first == "ledgerLock.2.lockout" })
        assertTrue(settingRows(meta).none { it.first == "ledgerLock.3.lockout" })
    }

    private sealed interface Target {
        data class Ledger(val id: Long) : Target
        data object App : Target
    }

    private sealed interface Mix {
        data class Attempt(val target: Target, val right: Boolean) : Mix
        data class SetPin(val target: Target) : Mix
        data class Advance(val ms: Long) : Mix
    }

    private fun rightPin(t: Target) = when (t) {
        Target.App -> "123456"
        is Target.Ledger -> if (t.id == 2L) "246810" else "112233"
    }

    /** 在一个库上把 [ops] 依次做完，按目标分开记下每次试密码的结果。 */
    private suspend fun runMix(ops: List<Mix>): Map<Target, List<Any>> {
        val db = newMeta()
        var clock = BootTime("1", 10_000)
        val repoOf = { t: Target ->
            when (t) {
                Target.App -> LockSettingsRepository(db, db.settingDao(), hasher) { clock }
                is Target.Ledger -> LedgerPinStore(db, hasher) { clock }.forLedger(t.id)
            }
        }
        val results = mutableMapOf<Target, MutableList<Any>>()
        for (op in ops) {
            when (op) {
                is Mix.Advance -> clock = clock.copy(elapsedMs = clock.elapsedMs + op.ms)
                is Mix.SetPin -> repoOf(op.target).setPin(rightPin(op.target))
                is Mix.Attempt -> results.getOrPut(op.target) { mutableListOf() }
                    .add(repoOf(op.target).attemptPin(if (op.right) rightPin(op.target) else "000000"))
            }
        }
        for (t in TARGETS) {
            val repo = repoOf(t)
            results.getOrPut(t) { mutableListOf() }.add(listOf("final", repo.failureCount(), repo.lockoutRemainingMs()))
        }
        return results
    }

    private val TARGETS = listOf(Target.Ledger(2), Target.Ledger(3), Target.App)

    @Test
    fun `P-04 property interleaving does not change any target's results`(): Unit = runBlocking {
        val target = Arb.element(TARGETS)
        val mix: Arb<Mix> = Arb.choice(
            target.map { Mix.Attempt(it, true) },
            target.map { Mix.Attempt(it, false) },
            target.map { Mix.Attempt(it, false) },
            target.map { Mix.SetPin(it) },
            Arb.element(0L, 29_999L, 30_000L, 900_000L).map { Mix.Advance(it) },
        )
        checkAll(PropTestConfig(seed = 20261222, iterations = 20), Arb.list(mix, 1..25)) { ops ->
            val together = runMix(ops)
            for (t in TARGETS) {
                val solo = runMix(ops.filter { it is Mix.Advance || (it is Mix.Attempt && it.target == t) || (it is Mix.SetPin && it.target == t) })
                assertEquals("target=$t ops=$ops", solo.getValue(t), together.getValue(t))
            }
        }
    }

    @Test
    fun `P-05 setting a new PIN resets that ledger's counter`(): Unit = runBlocking {
        val repo = store().forLedger(2)
        repo.setPin("246810")
        repeat(3) { assertEquals(PinAttempt.Wrong, repo.attemptPin("000000")) }
        assertEquals(3, repo.failureCount())
        repo.setPin("135790")
        assertEquals(0, repo.failureCount())
        assertTrue(settingRows(meta).none { it.first == "ledgerLock.2.lockout" })
        assertEquals(PinAttempt.Wrong, repo.attemptPin("246810"))
        assertEquals(PinAttempt.Accepted, repo.attemptPin("135790"))
    }

    @Test
    fun `P-06 clear(id) removes exactly that id's three rows`(): Unit = runBlocking {
        val s = store()
        for (id in listOf(2L, 12L, 21L)) {
            s.forLedger(id).setPin("246810")
            assertEquals(PinAttempt.Wrong, s.forLedger(id).attemptPin("000000"))
        }
        appRepo().setPin("123456")
        val before = settingRows(meta)
        assertEquals(3, before.count { it.first.startsWith("ledgerLock.2.") })
        s.clear(2)
        val after = settingRows(meta)
        assertTrue(after.toString(), after.none { it.first.startsWith("ledgerLock.2.") })
        assertEquals(before.filterNot { it.first.startsWith("ledgerLock.2.") }, after)
        assertEquals(setOf(12L, 21L), s.lockedIds())
        assertFalse(s.forLedger(2).isEnabled())
    }

    @Test
    fun `P-07 lockedIds and anyOn only count well-formed enabled locks`(): Unit = runBlocking {
        val s = store()
        assertEquals(emptySet<Long>(), s.lockedIds())
        assertFalse(s.anyOn())
        s.forLedger(2).setPin("246810")
        s.forLedger(3).setPin("112233")
        put(meta, "ledgerLock.4.enabled", "true")
        put(meta, "ledgerLock.4.pinHash", "garbage")
        put(meta, "ledgerLock.5.pinHash", hasher.hash("135790"))
        put(meta, "ledgerLock.x.enabled", "true")
        put(meta, "ledgerLockNote", "1")
        assertEquals(setOf(2L, 3L), s.lockedIds())
        assertTrue(s.anyOn())
    }

    @Test
    fun `P-08 clearAll removes every ledger lock and nothing else`(): Unit = runBlocking {
        val s = store()
        s.forLedger(2).setPin("246810")
        s.forLedger(3).setPin("112233")
        s.forLedger(2).attemptPin("000000")
        s.forLedger(3).attemptPin("000000")
        appRepo().setPin("123456")
        put(meta, "ledger.lastId", "2")
        put(meta, "ledgerLockNote", "1")
        val before = settingRows(meta)
        assertEquals(6, before.count { it.first.startsWith("ledgerLock.") })
        s.clearAll()
        val after = settingRows(meta)
        assertTrue(after.toString(), after.none { it.first.startsWith("ledgerLock.") })
        assertEquals(before.filterNot { it.first.startsWith("ledgerLock.") }, after)
        assertTrue(after.any { it.first == "ledgerLockNote" })
        assertFalse(s.anyOn())
    }

    @Test
    fun `P-09 property simultaneous wrong guesses on a ledger are counted exactly`(): Unit = runBlocking {
        checkAll(PropTestConfig(seed = 20261222, iterations = 12), Arb.int(1..20)) { n ->
            val db = newMeta()
            store(db).forLedger(2).setPin("246810")
            val results = coroutineScope {
                (1..n).map { async(Dispatchers.Default) { store(db).forLedger(2).attemptPin("000000") } }.awaitAll()
            }
            val evaluated = minOf(n, 5)
            assertEquals("n=$n", evaluated, results.count { it == PinAttempt.Wrong })
            assertEquals("n=$n", n - evaluated, results.count { it is PinAttempt.Waiting })
            assertEquals("n=$n", evaluated, store(db).forLedger(2).failureCount())
            assertTrue("n=$n", settingRows(db).any { it.first == "ledgerLock.2.lockout" })
        }
    }

    @Test
    fun `P-10 an invalid PIN is rejected and nothing is stored`(): Unit = runBlocking {
        for (bad in listOf("24681", "２４６８１０", "")) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store().forLedger(2).setPin(bad) } }
        }
        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows(meta))
        assertEquals(emptyList<Pair<String, String>>(), settingRows(meta))
    }

    // ---------- WI-18 Fix C：只算登记表里活着的投资账本 ----------

    private fun registered(db: MetaDatabase = meta) = LedgerRegistry(db)

    private suspend fun LedgerRegistry.make(type: LedgerType, name: String): Long =
        (create(type, name, "icon", "color") as LedgerCreateResult.Created).id

    @Test
    fun `P-10 with the registry, lockedIds and anyOn ignore orphan, cashbook and deleting ids`(): Unit = runBlocking {
        val reg = registered()
        val cash = reg.make(LedgerType.CASHBOOK, "生活")
        val inv = reg.make(LedgerType.INVESTMENT, "示例投资")
        val gone = reg.make(LedgerType.INVESTMENT, "要删的投资")
        val s = LedgerPinStore(meta, hasher, reg) { boot }
        for (id in listOf(cash, inv, gone, 999L)) s.forLedger(id).setPin("246810")
        // 孤儿也输错一次，三行（含 lockout）都有，后面核对三行原样留着
        assertEquals(PinAttempt.Wrong, s.forLedger(999L).attemptPin("000000"))
        assertEquals(setOf(inv, gone), s.lockedIds())
        assertTrue(s.anyOn())

        assertTrue(reg.markDeleting(gone) is LedgerDeleteResult.Deleted)
        assertEquals(setOf(inv), s.lockedIds())

        s.clear(inv)
        assertEquals(emptySet<Long>(), s.lockedIds())
        assertFalse(s.anyOn())
        // 孤儿行原样留着（只是不算），没被顺手删掉
        assertEquals(3, ledgerLockRows(meta).count { it.first.startsWith("ledgerLock.999.") })
    }

    // 规律：开着锁的 id 永远等于“设了密码的 id ∩ 活着的投资账本”
    @Test
    fun `P-11 property - lockedIds is exactly the pinned live investment ledgers`(): Unit = runBlocking {
        checkAll(PropTestConfig(seed = 20261222, iterations = 15), Arb.list(Arb.long(0L..7L), 0..8)) { picks ->
            val db = newMeta()
            val reg = registered(db)
            val cash = reg.make(LedgerType.CASHBOOK, "生活")
            val invA = reg.make(LedgerType.INVESTMENT, "投资甲")
            val invB = reg.make(LedgerType.INVESTMENT, "投资乙")
            val pool = listOf(cash, invA, invB, 900L, 901L, 902L, 903L, 904L)
            val pinned = picks.map { pool[it.toInt()] }.toSet()
            val s = LedgerPinStore(db, hasher, reg) { boot }
            pinned.forEach { s.forLedger(it).setPin("246810") }
            val expected = pinned intersect setOf(invA, invB)
            assertEquals("pinned=$pinned", expected, s.lockedIds())
            assertEquals("pinned=$pinned", expected.isNotEmpty(), s.anyOn())
        }
    }
}
