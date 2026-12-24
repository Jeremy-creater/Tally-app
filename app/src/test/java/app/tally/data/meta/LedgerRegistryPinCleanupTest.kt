package app.tally.data.meta

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.core.lock.BootTime
import app.tally.core.lock.PinHasher
import app.tally.security.LedgerPinStore
import app.tally.security.LockSettingsRepository
import app.tally.security.PinAttempt
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 删账本、整机恢复提交时，投资账本密码（meta.db 里的 `ledgerLock.<id>.*`）跟着一起删，在同一个事务里（F22-7，WI-11）。
 * 全部假数据。
 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class LedgerRegistryPinCleanupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "ledger-registry-pin-test.db"
    private val opened = mutableListOf<MetaDatabase>()
    private val hasher = PinHasher(1000)
    private val boot = BootTime("1", 10_000)
    private val green = LedgerPalette.colors[0].key

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
    }

    private fun memory(): MetaDatabase = MetaDatabase.builder(context, name = null).build().also { opened += it }
    private fun file(): MetaDatabase = MetaDatabase.builder(context, name).build().also { opened += it }

    private fun pins(db: MetaDatabase) = LedgerPinStore(db, hasher) { boot }

    private suspend fun LedgerRegistry.add(ledgerName: String, type: LedgerType = LedgerType.INVESTMENT): Long =
        when (val r = create(type, ledgerName, "book", green)) {
            is LedgerCreateResult.Created -> r.id
            is LedgerCreateResult.Rejected -> throw AssertionError("create $ledgerName rejected: ${r.reason}")
        }

    private fun settingRows(db: MetaDatabase): List<Pair<String, String>> =
        db.openHelper.readableDatabase.query("SELECT `key`, value FROM setting ORDER BY `key`").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }

    private fun rowsOf(db: MetaDatabase, prefix: String) = settingRows(db).filter { it.first.startsWith(prefix) }

    private fun ledgerLockRows(db: MetaDatabase) = rowsOf(db, "ledgerLock.")

    private fun deletingOf(db: MetaDatabase, id: Long): Int? =
        db.openHelper.readableDatabase.query("SELECT deleting FROM ledger WHERE id = ?", arrayOf<Any>(id)).use { c ->
            if (c.moveToFirst()) c.getInt(0) else null
        }

    private fun trigger(db: MetaDatabase, sql: String) = db.openHelper.writableDatabase.execSQL(sql)

    /** 给 [id] 开锁并输错一次，三个键都在。 */
    private suspend fun lock(db: MetaDatabase, id: Long, pin: String = "246810") {
        pins(db).forLedger(id).setPin(pin)
        assertEquals(PinAttempt.Wrong, pins(db).forLedger(id).attemptPin("000000"))
    }

    private suspend fun appLock(db: MetaDatabase) = LockSettingsRepository(db, db.settingDao(), hasher) { boot }.setPin("123456")

    @Test
    fun `R-01 delete of a live ledger removes only its lock rows`(): Unit = runBlocking {
        val db = memory()
        val registry = LedgerRegistry(db)
        var id = 1L
        while (id < 12L) id = registry.add("示例投资$id")
        assertEquals(12L, id)
        lock(db, 2)
        lock(db, 12, "112233")
        appLock(db)
        val kept12 = rowsOf(db, "ledgerLock.12.")
        val keptApp = rowsOf(db, "lock.")
        assertEquals(3, rowsOf(db, "ledgerLock.2.").size)

        val result = registry.delete(2)

        assertTrue("$result", result is LedgerDeleteResult.Deleted)
        assertEquals(emptyList<Pair<String, String>>(), rowsOf(db, "ledgerLock.2."))
        assertEquals(kept12, rowsOf(db, "ledgerLock.12."))
        assertEquals(keptApp, rowsOf(db, "lock."))
        assertEquals(3, kept12.size)
    }

    @Test
    fun `R-02 deleting a row marked for deletion removes its lock rows`(): Unit = runBlocking {
        val db = memory()
        val registry = LedgerRegistry(db)
        assertEquals(2L, registry.add("我的投资"))
        assertEquals(3L, registry.add("示例投资"))
        lock(db, 2)
        lock(db, 3, "112233")
        val kept3 = rowsOf(db, "ledgerLock.3.")
        assertTrue(registry.markDeleting(2) is LedgerDeleteResult.Deleted)
        assertEquals(listOf(2L), registry.markedForDeletion())

        registry.delete(2)

        assertEquals(emptyList<Pair<String, String>>(), rowsOf(db, "ledgerLock.2."))
        assertEquals(kept3, rowsOf(db, "ledgerLock.3."))
        assertEquals(emptyList<Long>(), registry.markedForDeletion())
    }

    @Test
    fun `R-03 a refused delete keeps the rows`(): Unit = runBlocking {
        val db = memory()
        val registry = LedgerRegistry(db)
        lock(db, 1)
        val before = settingRows(db)
        assertEquals(LedgerDeleteResult.LastLedger, registry.delete(1))
        assertEquals(before, settingRows(db))

        assertEquals(2L, registry.add("我的投资"))
        lock(db, 2, "112233")
        val before2 = settingRows(db)
        assertEquals(LedgerDeleteResult.NotFound, registry.delete(999))
        assertEquals(before2, settingRows(db))
    }

    @Test
    fun `R-04 a delete that fails inside its transaction keeps the lock rows`(): Unit = runBlocking {
        val db = file()
        val registry = LedgerRegistry(db)
        assertEquals(2L, registry.add("我的投资"))
        lock(db, 2)
        val before = settingRows(db)
        trigger(db, "CREATE TRIGGER t BEFORE DELETE ON ledger BEGIN SELECT RAISE(ABORT, 'x'); END")

        assertThrows(SQLiteException::class.java) { runBlocking { registry.delete(2) } }

        assertEquals(before, settingRows(db))
        assertEquals(3, rowsOf(db, "ledgerLock.2.").size)
        assertEquals(0, deletingOf(db, 2))
    }

    private suspend fun stageOne(registry: LedgerRegistry): List<Long> =
        registry.stage(listOf(NewLedgerRow("示例投资", LedgerType.INVESTMENT, green, "book")))

    @Test
    fun `R-05 commitReplace clears every ledger lock`(): Unit = runBlocking {
        val db = memory()
        val registry = LedgerRegistry(db)
        assertEquals(2L, registry.add("我的投资"))
        assertEquals(3L, registry.add("示例投资2"))
        lock(db, 2)
        lock(db, 3, "112233")
        appLock(db)
        // 应用锁也输错一次，三行都在，提交后要原样留着
        assertEquals(PinAttempt.Wrong, LockSettingsRepository(db, db.settingDao(), hasher) { boot }.attemptPin("000000"))
        val keptApp = rowsOf(db, "lock.")
        val staged = stageOne(registry)

        registry.commitReplace(staged, staged[0], null)

        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows(db))
        assertEquals(keptApp, rowsOf(db, "lock."))
        assertEquals(3, keptApp.size)
    }

    @Test
    fun `R-06 a failed commitReplace keeps the locks`(): Unit = runBlocking {
        val db = file()
        val registry = LedgerRegistry(db)
        assertEquals(2L, registry.add("我的投资"))
        assertEquals(3L, registry.add("示例投资2"))
        lock(db, 2)
        lock(db, 3, "112233")
        appLock(db)
        val staged = stageOne(registry)
        val before = settingRows(db)
        trigger(db, "CREATE TRIGGER t BEFORE UPDATE ON ledger WHEN NEW.deleting = 1 BEGIN SELECT RAISE(ABORT, 'x'); END")

        assertThrows(SQLiteException::class.java) { runBlocking { registry.commitReplace(staged, staged[0], null) } }

        assertEquals(before, settingRows(db))
        assertEquals(6, ledgerLockRows(db).size)
        assertEquals(1, deletingOf(db, staged[0]))
    }

    @Test
    fun `R-07 commitAppend clears every ledger lock and a failed one keeps them`(): Unit = runBlocking {
        val db = file()
        val registry = LedgerRegistry(db)
        assertEquals(2L, registry.add("我的投资"))
        assertEquals(3L, registry.add("示例投资2"))
        lock(db, 2)
        lock(db, 3, "112233")
        appLock(db)
        val keptApp = rowsOf(db, "lock.")

        // (b) 先试失败的：提交时转正被拒，锁都还在
        val failing = stageOne(registry).single()
        val before = settingRows(db)
        trigger(db, "CREATE TRIGGER t BEFORE UPDATE ON ledger WHEN NEW.deleting = 0 BEGIN SELECT RAISE(ABORT, 'x'); END")
        assertThrows(SQLiteException::class.java) { runBlocking { registry.commitAppend(failing) } }
        assertEquals(before, settingRows(db))
        assertEquals(6, ledgerLockRows(db).size)
        assertEquals(1, deletingOf(db, failing))
        trigger(db, "DROP TRIGGER t")
        registry.discard(failing)

        // (a) 成功的追加恢复：账本密码全清，应用锁不动
        registry.commitAppend(stageOne(registry).single())
        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows(db))
        assertEquals(keptApp, rowsOf(db, "lock."))
    }

    @Test
    fun `R-08 property no orphan lock rows after any registry sequence`(): Unit = runBlocking {
        val hit = mutableMapOf("created" to 0, "deleted" to 0, "marked+deleted" to 0, "locked" to 0, "moved" to 0, "refused" to 0)
        fun count(k: String) {
            hit[k] = hit.getValue(k) + 1
        }
        checkAll(PropTestConfig(seed = 20261222, iterations = 30), Arb.long()) { seed ->
            val r = Random(seed)
            val db = memory()
            val registry = LedgerRegistry(db)
            val expected = mutableMapOf<Long, List<Pair<String, String>>>()
            var names = 0
            repeat(r.nextInt(1, 31)) { step ->
                val where = "seed $seed step $step"
                val live = registry.list().map { it.id }
                val pickId = { if (r.nextInt(6) == 0) 900L + r.nextInt(3) else live.random(r) }
                when (r.nextInt(5)) {
                    0 -> {
                        registry.add("L${names++}")
                        count("created")
                    }
                    1 -> {
                        val id = pickId()
                        if (registry.delete(id) is LedgerDeleteResult.Deleted) {
                            expected.remove(id)
                            count("deleted")
                        } else {
                            count("refused")
                        }
                    }
                    2 -> {
                        val id = pickId()
                        if (registry.markDeleting(id) is LedgerDeleteResult.Deleted) {
                            registry.delete(id)
                            expected.remove(id)
                            count("marked+deleted")
                        } else {
                            count("refused")
                        }
                    }
                    3 -> {
                        val id = live.random(r)
                        pins(db).forLedger(id).setPin(if (r.nextBoolean()) "246810" else "112233")
                        expected[id] = rowsOf(db, "ledgerLock.$id.")
                        count("locked")
                    }
                    else -> {
                        registry.move(live.random(r), r.nextInt(0, live.size))
                        count("moved")
                    }
                }
                val registered = db.ledgerDao().all().map { it.id }.toSet()
                val lockIds = ledgerLockRows(db).map { it.first.removePrefix("ledgerLock.").substringBefore('.').toLong() }.toSet()
                assertTrue("$where: orphan lock rows for ${lockIds - registered}", registered.containsAll(lockIds))
                assertEquals(where, expected.keys, lockIds)
                for ((id, rows) in expected) assertEquals("$where id=$id", rows, rowsOf(db, "ledgerLock.$id."))
            }
            db.close()
        }
        for ((branch, times) in hit) assertTrue("random sequences never reached: $branch", times > 0)
    }
}
