package app.tally.ledger

import app.tally.core.entry.EntryType
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency
import app.tally.data.category
import app.tally.data.invest.ExchangeSaveResult
import app.tally.data.TagIdResult
import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackup
import app.tally.core.backup.BackupTrade
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.at
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ui.AppContainer
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 整机恢复要么全旧要么全新（M8 WI-7，7.8～7.21、A2、A5、A9）。全部假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class HubRestoreAtomicityTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val copies = mutableListOf<File>()

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() {
        files.cleanUp()
        files.databases().listFiles().orEmpty().filter { it.isDirectory }.forEach { it.deleteRecursively() }
        copies.forEach { it.deleteRecursively() }
    }

    private class Ready(val c: AppContainer, val m: M4, val backup: AppBackup, val original: Phone, val old: Old, val oldIds: List<Long>)

    /** M4 → 备份 → 改得面目全非。 */
    private suspend fun ready(): Ready {
        val c = files.start()
        val m = seedM4(c)
        val original = files.phone()
        val backup = c.hub.backup()
        mutate(c.hub, m)
        c.automation?.awaitIdle()
        return Ready(c, m, backup, original, files.snap(), files.liveIds())
    }

    /** 期望的新状态：本机状态按恢复前实际的手机（旅行被挪到第一位不影响开关和身份）。 */
    private fun Ready.expected() = expectedAfterRestore(original)

    private fun restart(c: AppContainer): AppContainer {
        files.stop(c)
        return files.start()
    }

    @Test
    fun `the restore goes through the stages in order`() = timed {
        val r = ready()
        val seen = mutableListOf<RestoreStage>()
        r.c.hub.restoreHook = { seen += it }

        r.c.hub.restoreOk(r.backup)

        assertEquals(PRE_COMMIT + postCommit(r.oldIds.size), seen)
    }

    @Test
    fun `7_8 an invalid backup is refused before any id is used`() = timed {
        val r = ready()
        val last = r.backup.ledgers.last()
        val oversell = last.copy(
            invest = last.invest!!.copy(trades = last.invest!!.trades + BackupTrade(900, 1, TradeType.SELL, at("2026-10-03 10:00"), 999_900_000_000, 1_000_000, 0, 999_900, "")),
        )
        val bad = listOf(
            r.backup.copy(ledgers = r.backup.ledgers.dropLast(1) + oversell),
            r.backup.copy(ledgers = r.backup.ledgers.map { it.copy(name = "重名") }),
            r.backup.copy(ledgers = emptyList()),
        )
        for (backup in bad) assertEquals(HubRestore.Invalid, r.c.hub.restoreAll(backup))

        files.assertOld(r.old)
        assertEquals(r.oldIds.max() + 1, created(r.c.hub.create(LedgerType.CASHBOOK, "下一本")))
    }

    @Test
    fun `7_9 a ledger file that cannot be created leaves everything as it was`() = timed {
        val r = ready()
        val obstacle = files.path("ledger_${r.oldIds.max() + 2}.db")
        assertTrue(obstacle.mkdirs())
        File(obstacle, "keep").writeText("x")

        assertEquals(HubRestore.Failed, r.c.hub.restoreAll(r.backup))

        files.assertOld(r.old)
        assertEquals("x", File(obstacle, "keep").readText())
        addEntry(r.c.hub.book(1), 4321, "恢复失败后记的")
        val after = files.snap()
        restart(r.c)
        files.assertOld(after, "after restart")
    }

    private suspend fun assertFailedUnchanged(r: Ready, label: String = "") {
        assertEquals(label, HubRestore.Failed, r.c.hub.restoreAll(r.backup))
        files.assertOld(r.old, label)
    }

    @Test
    fun `7_10 a failing commit changes nothing`() = timed {
        val r = ready()
        files.sql(META, "CREATE TRIGGER t BEFORE UPDATE ON ledger WHEN NEW.deleting = 1 BEGIN SELECT RAISE(ABORT, 'x'); END")

        assertFailedUnchanged(r)
        restart(r.c)
        files.assertOld(r.old, "after restart")
    }

    @Test
    fun `7_11 the commit is one transaction`() = timed {
        val r = ready()
        files.sql(META, "CREATE TRIGGER t BEFORE INSERT ON setting WHEN NEW.`key` = 'target.ledgerId' BEGIN SELECT RAISE(ABORT, 'x'); END")

        assertFailedUnchanged(r)
        restart(r.c)
        files.assertOld(r.old, "after restart")
    }

    @Test
    fun `7_12 a failing write into a new ledger changes nothing`() = timed {
        val r = ready()
        for ((stage, index, table) in listOf(Triple(RestoreStage.FileCreated(2), 1, "entry"), Triple(RestoreStage.FileCreated(3), 2, "invest_trade"))) {
            r.c.hub.restoreHook = {
                if (it == stage) {
                    val name = LedgerHub.fileName(files.stagedIds()[index])
                    files.sql(name, "CREATE TRIGGER t BEFORE INSERT ON $table BEGIN SELECT RAISE(ABORT, 'x'); END")
                }
            }
            assertFailedUnchanged(r, table)
        }
    }

    private suspend fun assertTamperFails(r: Ready, n: Int, statement: String) {
        var changed = 0L
        r.c.hub.restoreHook = {
            if (it == RestoreStage.LedgerWritten(n)) {
                val name = LedgerHub.fileName(files.stagedIds()[n - 1])
                files.raw(name) { db ->
                    db.execSQL(statement)
                    changed = db.compileStatement("SELECT changes()").simpleQueryForLong()
                }
            }
        }
        assertFailedUnchanged(r, statement)
        assertEquals("the tampering must touch one row: $statement", 1L, changed)
    }

    @Test
    fun `7_13 A9 reading back compares the full content`() = timed {
        val r = ready()
        assertTamperFails(r, 1, "DELETE FROM entry WHERE id = (SELECT MIN(id) FROM entry)")
        assertTamperFails(r, 3, "DELETE FROM invest_price WHERE id = (SELECT MIN(id) FROM invest_price)")
        assertTamperFails(r, 1, "UPDATE entry SET cnyCents = cnyCents + 1 WHERE id = (SELECT MIN(id) FROM entry)")
        assertTamperFails(r, 3, "UPDATE invest_trade SET fee = fee + 1 WHERE id = (SELECT MIN(id) FROM invest_trade)")
        assertTamperFails(r, 3, "UPDATE invest_exchange SET toE8 = toE8 + 1")
        assertTamperFails(r, 1, "UPDATE setting SET value = '7100001' WHERE `key` = 'budget.total'")
        assertTamperFails(r, 3, "UPDATE setting SET value = '7100001' WHERE `key` = 'invest.rate.USD'")
        assertTamperFails(r, 1, "DELETE FROM seen_notification WHERE identity = 'c2seen0002'")
        assertTamperFails(r, 2, "DELETE FROM unrecognized_notification")
    }

    @Test
    fun `7_14 an error at any stage before the commit changes nothing`() = timed(120_000) {
        val r = ready()
        for (stage in PRE_COMMIT) {
            var reached = false
            r.c.hub.restoreHook = { if (it == stage) { reached = true; throw IllegalStateException("boom at $stage") } }
            assertFailedUnchanged(r, "$stage")
            assertTrue("$stage not reached", reached)
        }
    }

    @Test
    fun `7_15 cancelling before the commit cleans up and frees the lock`() = timed(120_000) {
        val r = ready()
        for (stage in PRE_COMMIT) {
            val reached = CompletableDeferred<Unit>()
            r.c.hub.restoreHook = { if (it == stage) { reached.complete(Unit); awaitCancellation() } }
            val job = async(Dispatchers.Default) { r.c.hub.restoreAll(r.backup) }
            withTimeout(20_000) { reached.await() }
            job.cancel()
            var cancelled = false
            try {
                job.await()
            } catch (e: CancellationException) {
                cancelled = true
            }
            assertTrue("$stage: caller must see the cancellation", cancelled)
            assertEquals("$stage", 4, withTimeout(5_000) { r.c.hub.ledgers() }.size)
            files.assertOld(r.old, "$stage")
        }
    }

    @Test
    fun `7_16 errors after the commit still give a complete new phone`() = timed(180_000) {
        for (stage in postCommit(4)) {
            for (cancel in listOf(false, true)) {
                files.cleanUp()
                val r = ready()
                val label = "$stage cancel=$cancel"
                val reached = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                r.c.hub.restoreHook = {
                    if (it == stage) {
                        reached.complete(Unit)
                        if (cancel) release.await() else throw IllegalStateException("boom at $label")
                    }
                }
                val job = async(Dispatchers.Default) { r.c.hub.restoreAll(r.backup) }
                if (cancel) {
                    withTimeout(20_000) { reached.await() }
                    job.cancel()
                    release.complete(Unit)
                    job.join()
                } else {
                    assertEquals(label, HubRestore.Ok, job.await())
                }
                assertTrue("$label not reached", reached.isCompleted)
                assertEquals(label, listOf("生活账本", "旅行", "A股", "港美股"), r.c.hub.ledgers().map { it.name })
                assertEquals(label, files.liveIds()[2], r.c.hub.current.value.id)
                addEntry(r.c.hub.book(files.liveIds()[0]), 5, "恢复后记的")
                r.c.hub.book(files.liveIds()[0]).db.openHelper.writableDatabase.execSQL("DELETE FROM entry WHERE note = '恢复后记的'")
                r.c.automation?.awaitIdle()
                restart(r.c)
                files.assertNew(r.expected(), r.oldIds, label)
            }
        }
    }

    private fun startCopy(copy: File): AppContainer {
        files.install(copy)
        return files.start()
    }

    @Test
    fun `7_17 A2 killed at any stage, the next start sees all old or all new`() = timed(180_000) {
        val r = ready()
        val kills = mutableListOf<Pair<RestoreStage, File>>()
        r.c.hub.restoreHook = { stage -> kills += stage to files.copyDatabases().also { copies += it } }
        r.c.hub.restoreOk(r.backup)
        r.c.automation?.awaitIdle()
        assertEquals(PRE_COMMIT + postCommit(r.oldIds.size), kills.map { it.first })

        for ((stage, copy) in kills) {
            val committed = stage !in PRE_COMMIT
            val first = startCopy(copy)
            if (committed) files.assertNew(r.expected(), r.oldIds, "$stage") else files.assertOld(r.old, "$stage")
            files.stop(first)
            val once = files.snap()
            val second = files.start()
            files.assertOld(once, "$stage second start")
            files.stop(second)
        }
    }

    private fun isMainFile(name: String) = name.endsWith(".db")

    @Test
    fun `7_18 the commit is checkpointed before any old file goes`() = timed {
        val r = ready()
        var copy: File? = null
        var mode = ""
        r.c.hub.restoreHook = { stage ->
            if (stage == RestoreStage.Checkpointed) {
                mode = files.rows(META, "PRAGMA journal_mode").single()
                val newNames = files.liveIds().map { LedgerHub.fileName(it) } + META
                val oldNames = files.stagedIds().map { LedgerHub.fileName(it) }
                copy = files.copyDatabases { name ->
                    val base = name.removeSuffix("-wal").removeSuffix("-shm").removeSuffix("-journal")
                    if (base in newNames) isMainFile(name) else base in oldNames
                }.also { copies += it }
            }
        }
        r.c.hub.restoreOk(r.backup)
        r.c.automation?.awaitIdle()

        assertEquals("wal", mode.lowercase())
        startCopy(copy!!)
        files.assertNew(r.expected(), r.oldIds)
    }

    @Test
    fun `A5 a reader blocking the checkpoint keeps the old files`() = timed {
        val r = ready()
        var reader: SQLiteDatabase? = null
        r.c.hub.restoreHook = { stage ->
            if (stage == RestoreStage.BeforeCommit) {
                reader = SQLiteDatabase.openDatabase(files.path(META).path, null, SQLiteDatabase.OPEN_READWRITE).also { db ->
                    db.beginTransactionReadOnly()
                    db.rawQuery("SELECT COUNT(*) FROM ledger", null).use { it.moveToNext(); it.getInt(0) }
                }
            }
        }
        r.c.hub.restoreOk(r.backup)

        val oldFiles = r.old.dbs.filter { it != META }
        val allOldPresent = oldFiles.all { files.exists(it) }
        val withoutWal = files.copyDatabases { it.endsWith(".db") }.also { copies += it }
        // 读者确实挡住了落盘（否则这个用例什么也没测到）：旧文件一个都没删
        assertTrue("old files must be kept while the checkpoint is blocked", allOldPresent)
        reader!!.endTransaction()
        reader!!.close()
        r.c.automation?.awaitIdle()
        files.stop(r.c)

        val again = files.start()
        files.assertNew(r.expected(), r.oldIds, "after release")
        files.stop(again)
        if (!allOldPresent) {
            startCopy(withoutWal)
            files.assertNew(r.expected(), r.oldIds, "without wal")
        }
    }

    @Test
    fun `7_19 restoring the same file twice does not pile anything up`() = timed {
        val r = ready()
        r.c.hub.restoreOk(r.backup)
        val first = files.phone()
        val ids = files.liveIds()

        r.c.hub.restoreOk(r.backup)

        r.c.automation?.awaitIdle()
        files.assertNew(first, ids)
        assertEquals(r.expected(), first)
    }

    @Test
    fun `7_20 two restores at once leave exactly one of them`() = timed(120_000) {
        val r = ready()
        val other = r.c.hub.backup()
        val results = coroutineScope {
            listOf(r.backup, other).map { async(Dispatchers.Default) { r.c.hub.restoreAll(it) } }.awaitAll()
        }
        assertEquals(listOf(HubRestore.Ok, HubRestore.Ok), results)
        val names = files.liveNames()
        assertTrue("$names", names == r.backup.ledgers.map { it.name } || names == other.ledgers.map { it.name })
        assertEquals(files.liveIds().map { LedgerHub.fileName(it) }.plus(META).sorted(), files.dbFiles())
        assertEquals(names.size, files.count(META, "ledger"))
    }

    @Test
    fun `7_21 A12 writes after a restore take ids above the restored ones`() = timed {
        val r = ready()
        r.c.hub.restoreOk(r.backup)
        val ids = files.liveIds()
        val cash = r.c.hub.book(ids[0])
        val invest = r.c.hub.book(ids[2])
        val snapshot = r.backup.ledgers[0].cashbook!!
        val data = r.backup.ledgers[2].invest!!

        assertTrue(addEntry(cash, 1, "新的") > snapshot.entries.maxOf { it.id })
        val tag = (cash.tags.getOrCreate("新标签") as TagIdResult.Ok).id
        assertTrue(tag > snapshot.tags.maxOf { it.id })
        val security = data.securities.first { it.portfolioId == data.portfolios.first().id }.id
        assertTrue(savedId(invest.invest.saveTrade(draft(TradeType.BUY, security, "1", "1", time = "2026-10-05 10:00"))) > data.trades.maxOf { it.id })
        assertTrue(okId(invest.invest.createSecurity(data.portfolios.first().id, "新标的")) > data.securities.maxOf { it.id })
        val exchange = invest.invest.saveExchange(ExchangeDraft(InvestCurrency.CNY, InvestCurrency.USD, "7", "1", at("2026-11-02 09:00")))
        assertTrue("$exchange", exchange is ExchangeSaveResult.Saved && exchange.id > data.exchanges.maxOf { it.id })
        val category = cash.categories.add(EntryType.EXPENSE, null, "恢复后新类")
        assertTrue("$category", cash.db.category("恢复后新类").id > snapshot.categories.maxOf { it.id })
        val next = created(r.c.hub.create(LedgerType.CASHBOOK, "再一本"))
        assertTrue(next > ids.max())
        assertEquals(next, r.c.hub.ledgers().last().id)
    }
}
