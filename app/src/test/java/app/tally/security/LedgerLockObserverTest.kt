package app.tally.security

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerType
import app.tally.core.lock.LedgerGate
import app.tally.core.lock.LedgerPinSetupResult
import app.tally.core.lock.ledgerContentVisible
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerHub
import app.tally.ledger.addEntry
import app.tally.ledger.book
import app.tally.ledger.created
import app.tally.ledger.seedInvest
import app.tally.security.LedgerPinOutcome.BadPin
import app.tally.security.LedgerPinOutcome.Done
import app.tally.security.LedgerPinOutcome.Rejected
import app.tally.ui.AppContainer
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 投资账本密码的闸门接到 hub 和进程生命周期上（F22，WI-12）。真 hub、真文件、假时钟、全部假数据。
 * 应用锁密码 123456；“我的投资”(A) 密码 246810；“示例投资”(B) 不开密码；生活账本 id 1。
 * 生命周期由测试直接调 onStop / onStart（真进程生命周期见 LedgerLockLifecycleTest）。
 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class LedgerLockObserverTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private lateinit var c: AppContainer
    private lateinit var hub: LedgerHub
    private var a = 0L
    private var b = 0L
    private val lock get() = hub.ledgerLock
    private val pins get() = checkNotNull(hub.ledgerPins)
    private val owner get() = ProcessLifecycleOwner.get()

    @Before
    fun setUp() {
        files.cleanUp()
        runBlocking { start() }
    }

    @After
    fun tearDown() = files.cleanUp()

    private suspend fun start() {
        c = files.start()
        hub = c.hub
        hub.lockSettings.setPin("123456")
        hub.appLock.load()
        assertTrue(hub.appLock.unlockWithPin("123456"))
        a = created(hub.create(LedgerType.INVESTMENT, "我的投资"))
        b = created(hub.create(LedgerType.INVESTMENT, "示例投资"))
        lock.load()
        assertEquals(Done, lock.enable(a, "246810", "246810"))
    }

    /** 像进程结束后重新打开：新的 hub，闸门还没读设置。 */
    private fun restart() {
        files.stop(c)
        c = files.start()
        hub = c.hub
    }

    private fun cycle() {
        lock.onStop(owner)
        lock.onStart(owner)
    }

    private fun meta() = files.settings(LedgerFiles.META)
    private fun rowsOf(id: Long) = meta().filter { it.first.startsWith("ledgerLock.$id.") }
    private fun hashOf(id: Long) = files.setting(LedgerFiles.META, "ledgerLock.$id.pinHash")
    private fun appLockout() = files.setting(LedgerFiles.META, "lock.lockout")
    private fun gate() = lock.gate.value

    // ---------- ways in ----------

    @Test
    fun `O-01 switching in locks, the right PIN opens, leaving and coming back locks again`(): Unit = runBlocking {
        hub.switchTo(a)
        assertEquals(LedgerGate.Locked(a), gate())
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        assertEquals(LedgerGate.Unlocked(a), gate())
        hub.switchTo(1)
        assertEquals(LedgerGate.Unlocked(1), gate())
        hub.switchTo(a)
        assertEquals(LedgerGate.Locked(a), gate())
    }

    @Test
    fun `O-02 share switch and startup also lock`(): Unit = runBlocking {
        // (a) 当前是生活账本，上次用的投资账本是 A
        hub.switchTo(a); hub.switchTo(1)
        assertEquals(a, hub.switchForShare())
        assertEquals(LedgerGate.Locked(a), gate())
        // (b) 当前就是 A、已解锁，进出一次后台后再分享进来
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        cycle()
        assertEquals(a, hub.switchForShare())
        assertEquals(LedgerGate.Locked(a), gate())
        // (b') 当前就是 A、已解锁，没有经过后台直接分享进来：分享也算一次进入
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        assertEquals(a, hub.switchForShare())
        assertEquals(LedgerGate.Locked(a), gate())
        // (c) 上次用的是 A，重新启动
        restart()
        assertEquals(LedgerGate.Loading, gate())
        lock.load()
        assertEquals(LedgerGate.Locked(a), gate())
    }

    @Test
    fun `O-03 a lock-off investment ledger and the cashbook are Unlocked`(): Unit = runBlocking {
        hub.switchTo(b)
        assertEquals(LedgerGate.Unlocked(b), gate())
        hub.switchTo(1)
        assertEquals(LedgerGate.Unlocked(1), gate())
        assertEquals(b, hub.switchForShare())
        assertEquals(LedgerGate.Unlocked(b), gate())
    }

    @Test
    fun `O-04 wrong and waiting PINs stay Locked and report why`(): Unit = runBlocking {
        hub.switchTo(a)
        repeat(5) {
            assertEquals(PinAttempt.Wrong, lock.unlockWithPin("000000"))
            assertEquals(LedgerGate.Locked(a), gate())
        }
        assertEquals(PinAttempt.Waiting(30_000), lock.unlockWithPin("246810"))
        assertEquals(LedgerGate.Locked(a), gate())
        assertTrue(meta().any { it.first == "ledgerLock.$a.lockout" })
        assertEquals(null, appLockout())
        files.boot = files.boot.copy(elapsedMs = files.boot.elapsedMs + 30_000)
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        assertEquals(LedgerGate.Unlocked(a), gate())
    }

    // ---------- background / foreground ----------

    @Test
    fun `O-05 background and foreground with and without the own-launch marker`(): Unit = runBlocking {
        hub.switchTo(a)
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        // (a) 零间隔
        cycle()
        assertEquals(LedgerGate.Locked(a), gate())
        // (b) 离开 10 分钟
        lock.unlockWithPin("246810")
        lock.onStop(owner); files.now += 600_000; lock.onStart(owner)
        assertEquals(LedgerGate.Locked(a), gate())
        // (c) 自家跳转前打了标记
        lock.unlockWithPin("246810")
        lock.markOwnLaunch(); cycle()
        assertEquals(LedgerGate.Unlocked(a), gate())
        // (d) 标记只管一轮
        cycle()
        assertEquals(LedgerGate.Locked(a), gate())
    }

    @Test
    fun `AMD-1 a picker result delivered before the foreground event still spares that cycle`(): Unit = runBlocking {
        hub.switchTo(a)
        lock.unlockWithPin("246810")
        lock.markOwnLaunch(); lock.onStop(owner); lock.ownLaunchReturned(); lock.onStart(owner)
        assertEquals(LedgerGate.Unlocked(a), gate())
        cycle()
        assertEquals(LedgerGate.Locked(a), gate())
        // A-4：结果在离开之前就回来了（取消、没切到后台），下一轮照常上锁
        lock.unlockWithPin("246810")
        lock.markOwnLaunch(); lock.ownLaunchReturned(); cycle()
        assertEquals(LedgerGate.Locked(a), gate())
    }

    // ---------- app lock is independent ----------

    @Test
    fun `O-06 unlocking the app with PIN or biometric never opens the ledger, and the app PIN does not open it`(): Unit = runBlocking {
        hub.switchTo(a)
        for (verified in listOf(false, true)) {
            restart()
            hub.appLock.load(); lock.load()
            hub.appLock.onFreshLaunch(); lock.onFreshLaunch()
            assertEquals(LockGate.Locked, hub.appLock.gate.value)
            assertEquals(LedgerGate.Locked(a), gate())
            if (verified) hub.appLock.unlockVerified() else assertTrue(hub.appLock.unlockWithPin("123456"))
            assertEquals("verified=$verified", LockGate.Unlocked, hub.appLock.gate.value)
            assertEquals("verified=$verified", LedgerGate.Locked(a), gate())
        }
        assertEquals(PinAttempt.Wrong, lock.unlockWithPin("123456"))
        assertEquals(LedgerGate.Locked(a), gate())
        assertEquals(1, pins.forLedger(a).failureCount())
    }

    @Test
    fun `A-1 the ledger gate has no biometric or verified unlock`() {
        val names = LedgerLockObserver::class.java.methods.map { it.name.lowercase() }
        for (word in listOf("verified", "biometric", "fingerprint")) {
            assertTrue("observer exposes $word: $names", names.none { word in it })
        }
    }

    // ---------- enable ----------

    @Test
    fun `O-07 and A-6 enable succeeds with the app lock on and a distinct PIN, without touching the app counter`(): Unit = runBlocking {
        hub.switchTo(b)
        assertEquals(Done, lock.enable(b, "112233", "112233"))
        assertEquals(setOf(a, b), pins.lockedIds())
        assertEquals(setOf("ledgerLock.$b.enabled", "ledgerLock.$b.pinHash"), rowsOf(b).map { it.first }.toSet())
        assertFalse(rowsOf(b).any { "112233" in it.second })
        assertEquals(0, hub.lockSettings.failureCount())
        assertEquals(null, appLockout())
        assertEquals(LedgerGate.Unlocked(b), gate())
        hub.switchTo(1); hub.switchTo(b)
        assertEquals(LedgerGate.Locked(b), gate())
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("112233"))
        assertEquals(LedgerGate.Unlocked(b), gate())
    }

    @Test
    fun `O-08 refused enable stores nothing`(): Unit = runBlocking {
        val cases = listOf(
            Triple("123456", "123456", LedgerPinSetupResult.SameAsAppPin),
            Triple("112233", "112234", LedgerPinSetupResult.Mismatch),
            Triple("11223", "11223", LedgerPinSetupResult.Invalid),
        )
        for ((pin, confirm, reason) in cases) {
            assertEquals("pin=$pin", Rejected(reason), lock.enable(b, pin, confirm))
            assertEquals("pin=$pin", emptyList<Pair<String, String>>(), rowsOf(b))
            assertEquals("pin=$pin", 0, hub.lockSettings.failureCount())
        }
        // (a) 应用锁关着（先关掉全部账本密码）
        assertEquals(Done, lock.disable(a, "246810"))
        assertTrue(hub.appLock.disable())
        assertEquals(Rejected(LedgerPinSetupResult.AppLockOff), lock.enable(b, "112233", "112233"))
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(b))
        assertEquals(0, hub.lockSettings.failureCount())
    }

    // ---------- change / disable ----------

    @Test
    fun `O-09 and A-6 change needs the current PIN and does not touch the app counter`(): Unit = runBlocking {
        val before = hashOf(a)
        // (a) 当前密码错
        assertEquals(BadPin(PinAttempt.Wrong), lock.change(a, "000000", "135790", "135790"))
        assertEquals(1, pins.forLedger(a).failureCount())
        assertEquals(before, hashOf(a))
        assertTrue(pins.forLedger(a).verifyPin("246810"))
        // (b) 新密码和应用锁相同
        assertEquals(Rejected(LedgerPinSetupResult.SameAsAppPin), lock.change(a, "246810", "123456", "123456"))
        assertEquals(before, hashOf(a))
        // (c) 成功
        assertEquals(Done, lock.change(a, "246810", "135790", "135790"))
        assertNotEquals(before, hashOf(a))
        assertEquals(0, pins.forLedger(a).failureCount())
        assertEquals(0, hub.lockSettings.failureCount())
        assertEquals(null, appLockout())
        hub.switchTo(1); hub.switchTo(a)
        assertEquals(PinAttempt.Wrong, lock.unlockWithPin("246810"))
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("135790"))
    }

    @Test
    fun `O-10 change and disable during a wait are refused`(): Unit = runBlocking {
        hub.switchTo(a)
        repeat(5) { lock.unlockWithPin("000000") }
        val rows = rowsOf(a)
        val hash = hashOf(a)
        assertEquals(BadPin(PinAttempt.Waiting(30_000)), lock.change(a, "246810", "135790", "135790"))
        assertEquals(BadPin(PinAttempt.Waiting(30_000)), lock.disable(a, "246810"))
        assertEquals(3, rowsOf(a).size)
        assertEquals(rows, rowsOf(a))
        assertEquals(hash, hashOf(a))
    }

    @Test
    fun `O-11 disable needs the current PIN and then removes the lock for good`(): Unit = runBlocking {
        hub.switchTo(a)
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        assertEquals(BadPin(PinAttempt.Wrong), lock.disable(a, "000000"))
        assertEquals(3, rowsOf(a).size)
        assertEquals(Done, lock.disable(a, "246810"))
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(a))
        assertEquals(emptySet<Long>(), pins.lockedIds())
        cycle()
        assertEquals(LedgerGate.Unlocked(a), gate())
        hub.switchTo(1); hub.switchTo(a)
        assertEquals(LedgerGate.Unlocked(a), gate())
    }

    // ---------- forgotten PIN ----------

    @Test
    fun `O-12 a reset with a wrong app PIN counts only against the app`(): Unit = runBlocking {
        hub.switchTo(a)
        repeat(2) { lock.unlockWithPin("000000") }
        assertEquals(BadPin(PinAttempt.Wrong), lock.resetWithAppPin(a, "000000", "998877", "998877"))
        assertEquals(1, hub.lockSettings.failureCount())
        assertEquals(2, pins.forLedger(a).failureCount())
        assertEquals(LedgerGate.Locked(a), gate())
        assertTrue(appLockout() != null)
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
    }

    @Test
    fun `O-13 a successful reset stores the new PIN, clears the counter and opens the ledger`(): Unit = runBlocking {
        hub.switchTo(a)
        repeat(2) { lock.unlockWithPin("000000") }
        assertFalse(hub.appLock.unlockWithPin("000000"))
        assertEquals(1, hub.lockSettings.failureCount())
        assertEquals(Done, lock.resetWithAppPin(a, "123456", "998877", "998877"))
        assertEquals(LedgerGate.Unlocked(a), gate())
        assertEquals(0, pins.forLedger(a).failureCount())
        assertEquals(0, hub.lockSettings.failureCount())
        hub.switchTo(1); hub.switchTo(a)
        assertEquals(PinAttempt.Wrong, lock.unlockWithPin("246810"))
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("998877"))
    }

    @Test
    fun `O-15a reset is refused while the app PIN is waiting`(): Unit = runBlocking {
        val hash = hashOf(a)
        repeat(5) { hub.lockSettings.attemptPin("000000") }
        assertEquals(BadPin(PinAttempt.Waiting(30_000)), lock.resetWithAppPin(a, "123456", "998877", "998877"))
        assertEquals(hash, hashOf(a))
    }

    @Test
    fun `O-15b reset is refused when the new PIN equals the app PIN`(): Unit = runBlocking {
        val hash = hashOf(a)
        assertEquals(Rejected(LedgerPinSetupResult.SameAsAppPin), lock.resetWithAppPin(a, "123456", "123456", "123456"))
        assertEquals(hash, hashOf(a))
        assertEquals(0, hub.lockSettings.failureCount())
        hub.switchTo(a)
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
    }

    // ---------- app lock switch ----------

    @Test
    fun `O-16 the app lock cannot be turned off while any ledger lock is on`(): Unit = runBlocking {
        assertEquals(Done, lock.enable(b, "112233", "112233"))
        val appRows = files.lockRows(LedgerFiles.META)
        assertFalse(hub.appLock.disable())
        assertEquals(appRows, files.lockRows(LedgerFiles.META))
        assertTrue(hub.appLock.enabled.value)
        assertEquals(Done, lock.disable(a, "246810"))
        assertFalse(hub.appLock.disable())
        assertEquals(appRows, files.lockRows(LedgerFiles.META))
        assertTrue(hub.appLock.enabled.value)
        assertEquals(Done, lock.disable(b, "112233"))
        assertTrue(hub.appLock.disable())
        assertEquals(emptyList<Pair<String, String>>(), files.lockRows(LedgerFiles.META))
    }

    // ---------- guards ----------

    @Test
    fun `O-17 operations on a ledger that is not lock-on, does not exist, or is a cashbook`(): Unit = runBlocking {
        assertEquals(BadPin(PinAttempt.Wrong), lock.change(b, "112233", "135790", "135790"))
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(b))
        assertEquals(BadPin(PinAttempt.Wrong), lock.disable(999, "246810"))
        assertEquals(BadPin(PinAttempt.Wrong), lock.resetWithAppPin(999, "123456", "998877", "998877"))
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(999))
        assertEquals(0, hub.lockSettings.failureCount())
        assertThrows(IllegalArgumentException::class.java) { runBlocking { lock.enable(1, "112233", "112233") } }
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(1))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { lock.enable(999, "112233", "112233") } }
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(999))
    }

    @Test
    fun `O-17b enable on a ledger whose lock is already on is refused and keeps the old PIN`(): Unit = runBlocking {
        val hash = hashOf(a)
        assertThrows(IllegalStateException::class.java) { runBlocking { lock.enable(a, "135790", "135790") } }
        assertEquals(hash, hashOf(a))
        assertTrue(pins.forLedger(a).verifyPin("246810"))
    }

    // ---------- A-2: the UI never sees the locked ledger's content ----------

    @Test
    fun `A-2 no observed (current, gate) pair shows the locked ledger before its PIN is accepted`(): Unit = runBlocking {
        val sampled = Collections.synchronizedList(mutableListOf<Pair<Long, LedgerGate>>())
        val combined = Collections.synchronizedList(mutableListOf<Pair<Long, LedgerGate>>())
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val jobs = listOf(
            scope.launch { hub.current.collect { sampled += it.id to lock.gate.value } },
            scope.launch { lock.gate.collect { sampled += hub.current.value.id to it } },
            scope.launch { combine(hub.current.map { it.id }, lock.gate) { id, g -> id to g }.collect { combined += it } },
        )
        try {
            hub.switchTo(b)
            hub.switchTo(a)
            assertEquals(a, hub.switchForShare())
            for ((name, seen) in listOf("sampled" to sampled, "combined" to combined)) {
                val shown = synchronized(seen) { seen.filter { (id, g) -> id == a && ledgerContentVisible(id, g) } }
                assertEquals("$name: $seen", emptyList<Pair<Long, LedgerGate>>(), shown)
            }
            assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
            assertTrue(synchronized(sampled) { sampled.any { (id, g) -> id == a && ledgerContentVisible(id, g) } })
        } finally {
            jobs.forEach { it.cancel() }
        }
        // 界面规则：只有 Unlocked(当前这本) 才显示
        assertFalse(ledgerContentVisible(a, LedgerGate.Locked(a)))
        assertFalse(ledgerContentVisible(a, LedgerGate.Loading))
        assertFalse(ledgerContentVisible(a, LedgerGate.Unlocked(b)))
        assertTrue(ledgerContentVisible(a, LedgerGate.Unlocked(a)))
    }

    // ---------- properties ----------

    private sealed interface LockOp {
        data class Enable(val target: Int) : LockOp
        data class Change(val target: Int, val right: Boolean, val newPin: String) : LockOp
        data class Disable(val target: Int, val right: Boolean) : LockOp
        data class Reset(val target: Int, val rightApp: Boolean, val newPin: String) : LockOp
        data class Unlock(val right: Boolean) : LockOp
        data class Switch(val target: Int) : LockOp
    }

    private val newPins = listOf("135790", "998877", "112233", "246810")
    private val target = Arb.int(0..2)
    private val lockOp: Arb<LockOp> = Arb.choice(
        target.map { LockOp.Enable(it) },
        Arb.bind(target, Arb.boolean(), Arb.element(newPins)) { t, r, p -> LockOp.Change(t, r, p) },
        Arb.bind(target, Arb.boolean()) { t, r -> LockOp.Disable(t, r) },
        Arb.bind(target, Arb.boolean(), Arb.element(newPins)) { t, r, p -> LockOp.Reset(t, r, p) },
        Arb.boolean().map { LockOp.Unlock(it) },
        target.map { LockOp.Switch(it) },
    )

    @Test
    fun `O-14 property - lock operations never change any ledger's content`(): Unit = runBlocking {
        checkAll(PropTestConfig(seed = 20261222, iterations = 15), Arb.list(lockOp, 1..8)) { ops ->
            files.cleanUp()
            start()
            seedInvest(hub.book(a), "示例")
            addEntry(hub.book(1), 1_234_56, "假早餐")
            addEntry(hub.book(1), 88_00, "假午餐")
            val ids = listOf(1L, a, b)
            val before = ids.associateWith { files.dump(LedgerHub.fileName(it)) }
            val pinOf = mutableMapOf(a to "246810")
            for (op in ops) {
                when (op) {
                    is LockOp.Enable -> {
                        val t = listOf(a, b)[op.target % 2]
                        if (t !in pinOf && lock.enable(t, "112233", "112233") == Done) pinOf[t] = "112233"
                    }
                    is LockOp.Change -> {
                        val t = ids[op.target]
                        val cur = if (op.right) pinOf[t] ?: "000000" else "000000"
                        if (lock.change(t, cur, op.newPin, op.newPin) == Done) pinOf[t] = op.newPin
                    }
                    is LockOp.Disable -> {
                        val t = ids[op.target]
                        val cur = if (op.right) pinOf[t] ?: "000000" else "000000"
                        if (lock.disable(t, cur) == Done) pinOf.remove(t)
                    }
                    is LockOp.Reset -> {
                        val t = ids[op.target]
                        if (lock.resetWithAppPin(t, if (op.rightApp) "123456" else "000000", op.newPin, op.newPin) == Done) pinOf[t] = op.newPin
                    }
                    is LockOp.Unlock -> lock.unlockWithPin(if (op.right) pinOf[hub.current.value.id] ?: "000000" else "000000")
                    is LockOp.Switch -> hub.switchTo(ids[op.target])
                }
            }
            for (id in ids) assertEquals("ops=$ops id=$id", before.getValue(id), files.dump(LedgerHub.fileName(id)))
        }
    }

    private sealed interface GateOp {
        data class Switch(val target: Int) : GateOp
        data object Share : GateOp
        data object Cycle : GateOp
        data object Mark : GateOp
        data object UnlockRight : GateOp
        data object UnlockWrong : GateOp
        data object Advance : GateOp
    }

    /** 参考模型（同测试矩阵的 oracle），只用到这里会发生的事件。 */
    private class Model(val on: Set<Long>, val open: MutableSet<Long>) {
        var marker = false
        var pendingBg = false
        fun enter(id: Long) { open -= id; marker = false }
        fun background() { pendingBg = true }
        fun foreground() { if (pendingBg && !marker) open.clear(); marker = false; pendingBg = false }
        fun mark() { marker = true }
        fun unlock(id: Long) { if (id in on) open += id; marker = false }
        fun locked(id: Long) = id in on && id !in open
    }

    private val gateOp: Arb<GateOp> = Arb.choice(
        Arb.int(0..2).map { GateOp.Switch(it) },
        Arb.constant(GateOp.Share),
        Arb.constant(GateOp.Cycle),
        Arb.constant(GateOp.Mark),
        Arb.constant(GateOp.UnlockRight),
        Arb.constant(GateOp.UnlockWrong),
        Arb.constant(GateOp.Advance),
    )

    @Test
    fun `O-18 property - the observer gate follows the model under hub operations`(): Unit = runBlocking {
        checkAll(PropTestConfig(seed = 20261222, iterations = 20), Arb.list(gateOp, 1..12)) { ops ->
            files.cleanUp()
            start()
            val ids = listOf(1L, a, b)
            // A 是在生活账本里打开的密码：从里面打开，这一本保持打开到下次进入
            val model = Model(on = setOf(a), open = mutableSetOf(a))
            for ((i, op) in ops.withIndex()) {
                when (op) {
                    is GateOp.Switch -> { hub.switchTo(ids[op.target]); model.enter(ids[op.target]) }
                    GateOp.Share -> model.enter(checkNotNull(hub.switchForShare()))
                    GateOp.Cycle -> { cycle(); model.background(); model.foreground() }
                    GateOp.Mark -> { lock.markOwnLaunch(); model.mark() }
                    GateOp.UnlockRight -> {
                        val cur = hub.current.value.id
                        val waitBefore = pins.forLedger(cur).lockoutRemainingMs()
                        val r = lock.unlockWithPin("246810")
                        if (cur == a && waitBefore == 0L) assertEquals("ops=${ops.take(i + 1)}", PinAttempt.Accepted, r)
                        if (r == PinAttempt.Accepted) model.unlock(cur)
                    }
                    GateOp.UnlockWrong -> {
                        val cur = hub.current.value.id
                        if (lock.unlockWithPin("000000") == PinAttempt.Accepted) model.unlock(cur)
                    }
                    GateOp.Advance -> {
                        files.now += 900_000
                        files.boot = files.boot.copy(elapsedMs = files.boot.elapsedMs + 900_000)
                    }
                }
                val cur = hub.current.value.id
                val expected = if (model.locked(cur)) LedgerGate.Locked(cur) else LedgerGate.Unlocked(cur)
                assertEquals("ops=${ops.take(i + 1)}", expected, gate())
            }
        }
    }

    // ---------- WI-18 Fix A：应用锁真的重新锁上时，账本锁也全部重新锁上 ----------

    /** 应用锁和账本锁都收到一轮后台→前台；[appFirst] 决定 ON_START 谁先收到（进程生命周期不保证顺序）。 */
    private fun tripWithPicker(awayMs: Long, appFirst: Boolean) {
        lock.markOwnLaunch()
        hub.appLock.onStop(owner); lock.onStop(owner)
        files.now += awayMs
        lock.ownLaunchReturned()
        if (appFirst) { hub.appLock.onStart(owner); lock.onStart(owner) } else { lock.onStart(owner); hub.appLock.onStart(owner) }
    }

    @Test
    fun `R-06 an app lock timeout during a picker trip re-locks the ledger, in either start order`(): Unit = runBlocking {
        hub.switchTo(a)
        for (appFirst in listOf(true, false)) {
            assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
            assertEquals(LedgerGate.Unlocked(a), gate())
            tripWithPicker(awayMs = 61_000, appFirst = appFirst)
            assertEquals("appFirst=$appFirst", LockGate.Locked, hub.appLock.gate.value)
            assertEquals("appFirst=$appFirst", LedgerGate.Locked(a), gate())
            // 应用锁解开（密码或指纹）以后账本还锁着
            if (appFirst) assertTrue(hub.appLock.unlockWithPin("123456")) else hub.appLock.unlockVerified()
            assertEquals("appFirst=$appFirst", LockGate.Unlocked, hub.appLock.gate.value)
            assertEquals("appFirst=$appFirst", LedgerGate.Locked(a), gate())
            // 下一轮自家跳转（应用锁没超时）照常豁免：标记没有被永久弄坏
            assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
            tripWithPicker(awayMs = 1_000, appFirst = appFirst)
            assertEquals("appFirst=$appFirst", LockGate.Unlocked, hub.appLock.gate.value)
            assertEquals("appFirst=$appFirst", LedgerGate.Unlocked(a), gate())
        }
    }

    @Test
    fun `R-07 a picker trip of exactly 60 s does not re-lock the app, so the ledger stays open`(): Unit = runBlocking {
        hub.switchTo(a)
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        tripWithPicker(awayMs = 60_000, appFirst = true)
        assertEquals(LockGate.Unlocked, hub.appLock.gate.value)
        assertEquals(LedgerGate.Unlocked(a), gate())
    }

    @Test
    fun `R-08 an app fresh launch re-locks the ledger even before the ledger hears about it, a recreate does not`(): Unit = runBlocking {
        hub.switchTo(a)
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        // 像转屏重建：界面重新 load()，不调 onFreshLaunch
        hub.appLock.load(); lock.load()
        assertEquals(LockGate.Unlocked, hub.appLock.gate.value)
        assertEquals(LedgerGate.Unlocked(a), gate())
        // 全新打开：应用锁重新锁上
        lock.markOwnLaunch()
        hub.appLock.onFreshLaunch()
        assertEquals(LockGate.Locked, hub.appLock.gate.value)
        assertEquals(LedgerGate.Locked(a), gate())
        assertTrue(hub.appLock.unlockWithPin("123456"))
        assertEquals(LedgerGate.Locked(a), gate())
        // 标记也作废了：接下来一轮后台→前台照常上锁
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        cycle()
        assertEquals(LedgerGate.Locked(a), gate())
    }

    // ---------- WI-18 Fix C：没有对应投资账本的密码行不算 ----------

    @Test
    fun `R-09 orphan ledger-lock rows do not count and the app lock can be turned off`(): Unit = runBlocking {
        assertEquals(Done, lock.disable(a, "246810"))
        pins.forLedger(999).setPin("135790")
        pins.forLedger(1).setPin("112233")
        assertTrue(rowsOf(999).isNotEmpty())
        assertEquals(emptySet<Long>(), pins.lockedIds())
        assertFalse(pins.anyOn())
        assertTrue(hub.appLock.disable())
        assertFalse(hub.appLock.enabled.value)
        // 重开以后闸门也不把它们当成开着锁
        restart()
        hub.ledgerLock.load()
        assertEquals(emptySet<Long>(), checkNotNull(hub.ledgerPins).lockedIds())
        hub.switchTo(a)
        assertEquals(LedgerGate.Unlocked(a), hub.ledgerLock.gate.value)
    }
}
