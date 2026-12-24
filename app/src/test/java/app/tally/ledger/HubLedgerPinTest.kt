package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.BackupSnapshot
import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerNameResult
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.core.lock.LedgerGate
import app.tally.data.BackupRepository
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.security.LedgerPinOutcome
import app.tally.security.PinAttempt
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 删账本要账本密码、恢复备份清掉全部账本密码（F22，WI-13）。真 hub、真文件、假开机时钟、全部假数据。
 * 应用锁密码 123456；“我的投资”(A) 密码 246810；“示例投资”(B) 不开密码；生活账本 id 1。
 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class HubLedgerPinTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private lateinit var c: AppContainer
    private lateinit var hub: LedgerHub
    private var a = 0L
    private var b = 0L
    private val lock get() = hub.ledgerLock
    private val pins get() = checkNotNull(hub.ledgerPins)

    @Before
    fun setUp() {
        files.cleanUp()
        timed { start() }
    }

    @After
    fun tearDown() = files.cleanUp()

    private suspend fun start() {
        c = files.start()
        hub = c.hub
        hub.lockSettings.setPin("123456")
        a = created(hub.create(LedgerType.INVESTMENT, "我的投资"))
        b = created(hub.create(LedgerType.INVESTMENT, "示例投资"))
        seedInvest(hub.book(a), "示例")
        lock.load()
        assertEquals(LedgerPinOutcome.Done, lock.enable(a, "246810", "246810"))
    }

    private fun settings() = files.settings(META)
    private fun ledgerLockRows() = settings().filter { it.first.startsWith("ledgerLock.") }
    private fun rowsOf(id: Long) = settings().filter { it.first.startsWith("ledgerLock.$id.") }
    private fun appLockRows() = files.lockRows(META)
    private fun gate() = lock.gate.value
    private suspend fun counter(id: Long) = pins.forLedger(id).failureCount()
    private fun fileOf(id: Long) = files.exists(LedgerHub.fileName(id))

    /** 当前切到 A，A 锁着。 */
    private suspend fun lockedOnA() {
        hub.switchTo(a)
        assertEquals(LedgerGate.Locked(a), gate())
    }

    /** 一份小的旧版备份：生活账本里一笔 [cents] 分。 */
    private suspend fun smallSnapshot(cents: Long = 777): BackupSnapshot {
        val db = inMemoryDb()
        try {
            val single = LedgerHub.single(db, clock = { files.now }, zone = UiFixture.zone)
            addEntry(single.current.value, cents, "旧备份里的")
            return BackupRepository(db, app.contentResolver, { files.now }).snapshot()
        } finally {
            db.close()
        }
    }

    // ---------- delete ----------

    @Test
    fun `D-01 no PIN gives PinRequired, nothing deleted, no attempt counted`(): Unit = timed {
        val before = settings()

        assertEquals(LedgerDeleteResult.PinRequired, hub.delete(a))

        assertTrue(a in files.ledgerIds())
        assertTrue(fileOf(a))
        assertEquals(before, settings())
        assertEquals(0, counter(a))
    }

    @Test
    fun `D-02 wrong PIN gives WrongPin, nothing deleted, attempt counted`(): Unit = timed {
        assertEquals(LedgerDeleteResult.WrongPin, hub.delete(a, "000000"))

        assertTrue(a in files.ledgerIds())
        assertTrue(fileOf(a))
        assertEquals(1, counter(a))
        assertTrue(hub.ledgerList.value.any { it.id == a })
    }

    @Test
    fun `D-03 while waiting the right PIN still deletes nothing`(): Unit = timed {
        repeat(5) { assertEquals("try ${it + 1}", LedgerDeleteResult.WrongPin, hub.delete(a, "000000")) }

        assertEquals(LedgerDeleteResult.Waiting(30_000), hub.delete(a, "246810"))

        assertTrue(a in files.ledgerIds())
        assertTrue(fileOf(a))
        assertEquals(5, counter(a))
    }

    @Test
    fun `D-04 right PIN deletes the ledger with its lock rows only`(): Unit = timed {
        val other = created(hub.create(LedgerType.INVESTMENT, "另一投资"))
        assertEquals(LedgerPinOutcome.Done, lock.enable(other, "135790", "135790"))
        hub.switchTo(a)
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        val otherRows = rowsOf(other)
        val appRows = appLockRows()

        val result = hub.delete(a, "246810")

        assertTrue("$result", result is LedgerDeleteResult.Deleted)
        assertFalse(a in files.ledgerIds())
        assertFalse(fileOf(a))
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(a))
        assertEquals(2, otherRows.size) // enabled + pinHash
        assertEquals(otherRows, rowsOf(other))
        assertEquals(appRows, appLockRows())
        assertEquals(b, hub.current.value.id)
        assertEquals(LedgerGate.Unlocked(b), gate())
    }

    @Test
    fun `D-05 lock-off ledgers delete as before, also with a stray PIN`(): Unit = timed {
        val third = created(hub.create(LedgerType.INVESTMENT, "示例投资3"))
        val aRows = rowsOf(a)

        assertTrue(hub.delete(b) is LedgerDeleteResult.Deleted)
        assertTrue(hub.delete(third, "999999") is LedgerDeleteResult.Deleted)

        assertFalse(fileOf(b))
        assertFalse(fileOf(third))
        assertEquals(listOf(1L, a), files.ledgerIds())
        assertEquals(2, aRows.size) // enabled + pinHash
        assertEquals(aRows, rowsOf(a))
        assertEquals(0, counter(a))
    }

    @Test
    fun `D-06 rename, recolour and reorder of a locked ledger need no PIN`(): Unit = timed {
        val aRows = rowsOf(a)

        assertEquals(
            LedgerNameResult.Ok("我的投资2"),
            hub.edit(a, "我的投资2", LedgerDefaults.icon(LedgerType.INVESTMENT), LedgerPalette.colors[2].key),
        )
        assertTrue(hub.move(a, 0))

        assertTrue("我的投资2" in files.ledgerNames())
        assertEquals(a, files.ledgerIds().first())
        assertEquals(aRows, rowsOf(a))
        assertEquals(0, counter(a))
    }

    @Test
    fun `D-07 a delete interrupted mid-way finishes at startup and takes the lock rows`(): Unit = timed {
        assertEquals(LedgerPinOutcome.Done, lock.enable(b, "112233", "112233"))
        val bRows = rowsOf(b)
        checkNotNull(hub.registry).markDeleting(a)

        files.stop(c)
        c = files.start()
        hub = c.hub

        assertFalse(a in files.ledgerIds())
        assertFalse(fileOf(a))
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(a))
        assertEquals(2, bRows.size) // enabled + pinHash
        assertEquals(bRows, rowsOf(b))
    }

    @Test
    fun `D-08 the last ledger gives LastLedger before the PIN is checked`(): Unit = timed {
        assertTrue(hub.delete(1) is LedgerDeleteResult.Deleted)
        assertTrue(hub.delete(b) is LedgerDeleteResult.Deleted)
        val before = settings()

        assertEquals(LedgerDeleteResult.LastLedger, hub.delete(a, "246810"))
        assertEquals(LedgerDeleteResult.LastLedger, hub.delete(a, "000000"))

        assertEquals(0, counter(a))
        assertEquals(before, settings())
        assertEquals(listOf(a), files.ledgerIds())
    }

    private data class Attempt(val pick: Int, val pin: String)

    @Test
    fun `D-09 property refused deletes conserve everything, accepted deletes remove exactly the target`(): Unit = timed(300_000) {
        val attempt = Arb.bind(Arb.int(0..3), Arb.element("right", "wrong", "none")) { pick, pin -> Attempt(pick, pin) }
        checkAll(PropTestConfig(seed = 20261222, iterations = 10), Arb.list(attempt, 1..8)) { attempts ->
            files.cleanUp()
            start()
            val cc = created(hub.create(LedgerType.INVESTMENT, "另一投资"))
            assertEquals(LedgerPinOutcome.Done, lock.enable(cc, "135790", "135790"))
            val right = mapOf(a to "246810", cc to "135790")
            val failures = mutableMapOf<Long, Int>()

            for ((step, t) in attempts.withIndex()) {
                val live = files.liveIds()
                val target = live[t.pick % live.size]
                val locked = target in right
                val pin = when (t.pin) {
                    "right" -> right[target] ?: "246810"
                    "wrong" -> "000000"
                    else -> null
                }
                val waiting = (failures[target] ?: 0) >= 5
                val expected: LedgerDeleteResult? = when {
                    live.size == 1 -> LedgerDeleteResult.LastLedger
                    !locked -> null
                    pin == null -> LedgerDeleteResult.PinRequired
                    waiting -> LedgerDeleteResult.Waiting(30_000)
                    pin == right[target] -> null
                    else -> LedgerDeleteResult.WrongPin
                }
                val where = "$attempts step $step target $target pin $pin"
                val snap = files.snap()
                val others = live.filter { it != target }.associateWith { rowsOf(it) }

                val result = hub.delete(target, pin)

                if (expected == null) {
                    assertTrue("$where: $result", result is LedgerDeleteResult.Deleted)
                    assertFalse(where, target in files.liveIds())
                    assertFalse(where, fileOf(target))
                    assertEquals(where, emptyList<Pair<String, String>>(), rowsOf(target))
                    for ((id, rows) in others) assertEquals("$where: rows of $id", rows, rowsOf(id))
                } else {
                    assertEquals(where, expected, result)
                    val lockout = "setting: ledgerLock.$target.lockout|"
                    val strip = { dumps: Map<String, List<String>> ->
                        dumps.mapValues { (_, rows) -> rows.filterNot { it.startsWith(lockout) } }
                    }
                    val now = files.snap()
                    assertEquals(where, snap.dbs, now.dbs)
                    assertEquals(where, strip(snap.dumps), strip(now.dumps))
                    if (expected == LedgerDeleteResult.WrongPin) failures[target] = (failures[target] ?: 0) + 1
                    if (locked) assertEquals(where, failures[target] ?: 0, counter(target))
                }
            }
        }
    }

    @Test
    fun `D-10 two concurrent right-PIN deletes delete once`(): Unit = timed {
        val results = coroutineScope {
            listOf(
                async(Dispatchers.Default) { hub.delete(a, "246810") },
                async(Dispatchers.Default) { hub.delete(a, "246810") },
            ).awaitAll()
        }

        assertEquals("$results", 1, results.count { it is LedgerDeleteResult.Deleted })
        assertEquals("$results", 1, results.count { it == LedgerDeleteResult.NotFound })
        assertFalse(fileOf(a))
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(a))
    }

    @Test
    fun `A-7 delete decides by the stored lock, even when the current ledger is unlocked`(): Unit = timed {
        hub.switchTo(a)
        assertEquals(PinAttempt.Accepted, lock.unlockWithPin("246810"))
        assertEquals(LedgerGate.Unlocked(a), gate())
        val before = settings()

        assertEquals(LedgerDeleteResult.PinRequired, hub.delete(a))

        assertTrue(a in files.ledgerIds())
        assertTrue(fileOf(a))
        assertEquals(before, settings())
    }

    // ---------- restore ----------

    @Test
    fun `S-01 replace restore clears every ledger lock`(): Unit = timed {
        assertEquals(LedgerPinOutcome.Done, lock.enable(b, "112233", "112233"))
        lockedOnA()
        val backup = hub.backup()
        val appRows = appLockRows()

        hub.restoreOk(backup)

        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows())
        assertFalse(pins.anyOn())
        assertEquals(LedgerGate.Unlocked(hub.current.value.id), gate())
        assertEquals(appRows, appLockRows())
    }

    @Test
    fun `S-02 legacy restore that creates a new ledger clears locks and the gate`(): Unit = timed {
        // 删掉生活账本：旧版备份只能新建一本
        assertTrue(hub.delete(1) is LedgerDeleteResult.Deleted)
        assertEquals(LedgerGate.Locked(a), gate())

        assertEquals(HubRestore.Ok, hub.restoreLegacy(smallSnapshot()))

        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows())
        assertEquals(a, hub.current.value.id)
        assertNotEquals(LedgerGate.Locked(a), gate())
        assertEquals(LedgerGate.Unlocked(a), gate())
    }

    @Test
    fun `A-5 append restore with locks on clears them and the current ledger opens without a PIN`(): Unit = timed {
        // 追加式恢复：没有可覆盖的收支账本时，旧版备份新建一本（commitAppend）
        assertTrue(hub.delete(1) is LedgerDeleteResult.Deleted)
        lockedOnA()

        assertEquals(HubRestore.Ok, hub.restoreLegacy(smallSnapshot()))

        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows())
        assertFalse(pins.anyOn())
        assertEquals(LedgerGate.Unlocked(a), gate())
        val added = files.liveIds().last()
        assertNotEquals(a, added)
        hub.switchTo(added)
        hub.switchTo(a)
        assertEquals(LedgerGate.Unlocked(a), gate())
    }

    @Test
    fun `S-03 legacy restore that overwrites the cashbook clears locks`(): Unit = timed {
        lockedOnA()

        assertEquals(HubRestore.Ok, hub.restoreLegacy(smallSnapshot()))

        assertEquals(listOf("旧备份里的"), files.notes(TallyDatabase.FILE_NAME))
        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows())
        assertFalse(pins.anyOn())
        assertEquals(LedgerGate.Unlocked(a), gate())
    }

    @Test
    fun `S-04 failure at any stage before the commit keeps every lock`(): Unit = timed(180_000) {
        assertEquals(LedgerPinOutcome.Done, lock.enable(b, "112233", "112233"))
        lockedOnA()
        val backup = hub.backup()
        val rows = ledgerLockRows()
        for (stage in listOf(RestoreStage.RowsStaged, RestoreStage.FileCreated(1), RestoreStage.LedgerWritten(1), RestoreStage.BeforeCommit)) {
            var reached = false
            hub.restoreHook = { if (it == stage) { reached = true; throw IllegalStateException("boom") } }

            assertEquals("$stage", HubRestore.Failed, hub.restoreAll(backup))

            assertTrue("$stage not reached", reached)
            assertEquals("$stage", rows, ledgerLockRows())
            assertTrue("$stage", pins.anyOn())
            assertEquals("$stage", LedgerGate.Locked(a), gate())
        }
    }

    @Test
    fun `S-05 a failing commit keeps every lock`(): Unit = timed {
        lockedOnA()
        val backup = hub.backup()
        val rows = ledgerLockRows()
        files.sql(META, "CREATE TRIGGER t BEFORE UPDATE ON ledger WHEN NEW.deleting = 1 BEGIN SELECT RAISE(ABORT, 'x'); END")

        assertEquals(HubRestore.Failed, hub.restoreAll(backup))

        assertEquals(rows, ledgerLockRows())
        assertEquals(LedgerGate.Locked(a), gate())
    }

    @Test
    fun `S-06 a failing legacy overwrite keeps every lock`(): Unit = timed {
        lockedOnA()
        val snapshot = smallSnapshot()
        assertTrue(snapshot.entries.isNotEmpty())
        val rows = ledgerLockRows()
        files.sql(TallyDatabase.FILE_NAME, "CREATE TRIGGER t BEFORE INSERT ON entry BEGIN SELECT RAISE(ABORT,'x'); END")

        assertEquals(HubRestore.Failed, hub.restoreLegacy(snapshot))

        assertEquals(rows, ledgerLockRows())
        assertEquals(LedgerGate.Locked(a), gate())
    }

    @Test
    fun `S-07 an invalid or cancelled restore keeps every lock`(): Unit = timed {
        lockedOnA()
        val backup = hub.backup()
        val rows = ledgerLockRows()

        assertEquals(HubRestore.Invalid, hub.restoreAll(backup.copy(ledgers = emptyList())))
        assertEquals(rows, ledgerLockRows())

        val reached = CompletableDeferred<Unit>()
        hub.restoreHook = { if (it == RestoreStage.BeforeCommit) { reached.complete(Unit); awaitCancellation() } }
        val job = async(Dispatchers.Default) { hub.restoreAll(backup) }
        withTimeout(20_000) { reached.await() }
        job.cancel()
        var cancelled = false
        try {
            job.await()
        } catch (e: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals(rows, ledgerLockRows())
        assertEquals(LedgerGate.Locked(a), gate())
    }

    @Test
    fun `S-08 a failure after the commit still leaves locks cleared`(): Unit = timed {
        lockedOnA()
        val backup = hub.backup()
        hub.restoreHook = { if (it == RestoreStage.AfterCommit) throw IllegalStateException("late") }

        assertEquals(HubRestore.Ok, hub.restoreAll(backup))

        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows())
        assertEquals(LedgerGate.Unlocked(hub.current.value.id), gate())
    }

    @Test
    fun `S-09 a backup taken while locked restores with no lock, also after a restart`(): Unit = timed {
        lockedOnA()
        val backup = hub.backup()
        hub.restoreOk(backup)

        files.stop(c)
        c = files.start()
        hub = c.hub
        lock.load()
        val restored = hub.ledgerList.value.single { it.name == "我的投资" }.id
        hub.switchTo(restored)

        assertEquals(LedgerGate.Unlocked(restored), gate())
        assertTrue(settings().none { it.first.startsWith("ledgerLock") })
    }
}
