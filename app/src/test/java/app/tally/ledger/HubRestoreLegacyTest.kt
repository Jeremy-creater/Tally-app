package app.tally.ledger

import app.tally.core.backup.InvestBackup
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.BackupCodec
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.backup.BackupSnapshot
import app.tally.core.ledger.LedgerType
import app.tally.data.BackupRepository
import app.tally.data.RestoreResult
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 第 1～5 版备份只写进一本收支账本；整机恢复之前的预览；单账本模式（M8 WI-7，7.26～7.33）。 */
@RunWith(AndroidJUnit4::class)
class HubRestoreLegacyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val copies = mutableListOf<File>()
    private val reference = "m8-reference.db"

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() {
        files.cleanUp()
        app.deleteDatabase(reference)
        copies.forEach { it.deleteRecursively() }
    }

    private fun name(id: Long) = LedgerHub.fileName(id)

    private fun sample(n: Int): BackupSnapshot {
        val text = File("../core/src/test/resources/backup/v$n-sample.json").readText()
        return (BackupCodec.decode(text) as BackupDecodeResult.Ok).snapshot
    }

    /** 一份小的旧版备份：生活账本里一笔 [cents] 分。 */
    private suspend fun smallSnapshot(cents: Long = 777): BackupSnapshot {
        val db = inMemoryDb()
        try {
            val hub = LedgerHub.single(db, clock = { files.now }, zone = UiFixture.zone)
            addEntry(hub.current.value, cents, "旧备份里的")
            return BackupRepository(db, app.contentResolver, { files.now }).snapshot()
        } finally {
            db.close()
        }
    }

    private fun metaState() = files.dump(META)

    @Test
    fun `7_26 an old backup overwrites one ledger and nothing else`() = timed {
        val c = files.start()
        val m = seedM4(c)
        val snapshot = c.hub.snapshotOf(files, 1)
        val original = files.backed(TALLY)
        addEntry(c.hub.book(1), 99_999, "备份后记的")
        val others = m.all.drop(1).associateWith { files.dump(name(it)) }
        val meta = metaState()
        val dbs = files.dbFiles()

        assertEquals(HubRestore.Ok, c.hub.restoreLegacy(snapshot))

        c.automation?.awaitIdle()
        assertEquals(original, files.backed(TALLY))
        for (id in listOf(m.i3, m.i4)) assertEquals(others[id], files.dump(name(id)))
        // 旅行是自动记账目标：账目一行没变，只多记了备份里待确认账的身份（A1）
        fun withoutSeen(rows: List<String>) = rows.filterNot { it.startsWith("seen_notification") }
        assertEquals(withoutSeen(others.getValue(m.c2)), withoutSeen(files.dump(name(m.c2))))
        assertTrue("c1pending0001" in files.local(name(m.c2)).seen)
        assertEquals(meta, metaState())
        assertEquals(dbs, files.dbFiles())
        assertEquals(m.i3, c.hub.current.value.id)
        assertEquals(m.c2, c.hub.targetId())
    }

    private suspend fun notesAfterRestore(c: AppContainer, id: Long): List<String> {
        assertEquals(HubRestore.Ok, c.hub.restoreLegacy(smallSnapshot()))
        return files.notes(name(id))
    }

    @Test
    fun `7_27 the seed name wins over id 1, and id 1 wins when no name matches`() = timed {
        var c = files.start()
        assertTrue(c.hub.edit(1, "旧", "wallet", "green") != null)
        val named = created(c.hub.create(LedgerType.CASHBOOK, "生活账本"))
        addEntry(c.hub.book(1), 1, "一号的")
        assertEquals(listOf("旧备份里的"), notesAfterRestore(c, named))
        assertEquals(listOf("一号的"), files.notes(TALLY))

        files.cleanUp()
        c = files.start()
        c.hub.edit(1, "旧", "wallet", "green")
        val other = created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        addEntry(c.hub.book(other), 1, "旅行的")
        assertEquals(listOf("旧备份里的"), notesAfterRestore(c, 1))
        assertEquals(listOf("旅行的"), files.notes(name(other)))
    }

    @Test
    fun `7_28 without a matching cashbook a new ledger is added and none is deleted`() = timed {
        val cases = listOf(
            listOf("股票" to LedgerType.INVESTMENT) to "生活账本",
            listOf("旅行" to LedgerType.CASHBOOK, "股票" to LedgerType.INVESTMENT) to "生活账本",
            listOf("生活账本" to LedgerType.INVESTMENT) to "生活账本-2",
        )
        for ((existing, expected) in cases) {
            files.cleanUp()
            val c = files.start()
            // 先把生活账本挪开名字，建好要的账本，再删掉它
            c.hub.edit(1, "占位", "wallet", "green")
            for ((n, type) in existing) created(c.hub.create(type, n))
            c.hub.delete(1)
            val before = files.liveIds()
            val dumps = before.associateWith { files.dump(name(it)) }
            val current = c.hub.current.value.id

            assertEquals(HubRestore.Ok, c.hub.restoreLegacy(smallSnapshot()))

            val after = files.liveIds()
            assertEquals("$existing", before, after.dropLast(1))
            assertEquals(expected, files.liveNames().last())
            assertEquals(listOf("旧备份里的"), files.notes(name(after.last())))
            for (id in before) assertEquals(dumps[id], files.dump(name(id)))
            assertEquals(current, c.hub.current.value.id)
            assertEquals(expected, c.hub.ledgerList.value.last().name)
            assertEquals(after.size, files.count(META, "ledger"))
            assertEquals(after.indices.toList(), files.sortOrders())
        }
    }

    @Test
    fun `7_29 version 1 to 4 files give what the single-ledger restore gives`() = timed {
        val c = files.start()
        seedM4(c)
        for (version in 1..4) {
            val snapshot = sample(version)
            app.deleteDatabase(reference)
            val db = TallyDatabase.builder(app, reference).build()
            assertEquals(RestoreResult.Ok, BackupRepository(db, app.contentResolver, { files.now }).restore(snapshot))
            db.close()

            assertEquals("v$version", HubRestore.Ok, c.hub.restoreLegacy(snapshot))

            assertEquals("v$version", files.backed(reference), files.backed(TALLY))
        }
    }

    @Test
    fun `7_30 an invalid or unwritable old backup changes nothing`() = timed {
        val c = files.start()
        seedM4(c)
        val good = smallSnapshot()
        val bad = good.copy(entries = good.entries.map { it.copy(categoryId = 987_654) })
        val old = files.snap()

        assertEquals(HubRestore.Invalid, c.hub.restoreLegacy(bad))
        files.assertOld(old, "invalid")

        files.sql(TALLY, "CREATE TRIGGER t BEFORE INSERT ON entry BEGIN SELECT RAISE(ABORT, 'x'); END")
        val withTrigger = files.snap()
        assertEquals(HubRestore.Failed, c.hub.restoreLegacy(good))
        files.assertOld(withTrigger, "trigger")
    }

    @Test
    fun `7_31 creating the ledger for an old backup is all or nothing`() = timed(120_000) {
        val c = files.start()
        c.hub.edit(1, "占位", "wallet", "green")
        created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        c.hub.delete(1)
        val snapshot = smallSnapshot()
        val old = files.snap()
        val oldIds = files.liveIds()

        val pre = listOf(RestoreStage.RowsStaged, RestoreStage.FileCreated(1), RestoreStage.LedgerWritten(1), RestoreStage.BeforeCommit)
        for (stage in pre) {
            c.hub.restoreHook = { if (it == stage) throw IllegalStateException("boom at $stage") }
            assertEquals("$stage", HubRestore.Failed, c.hub.restoreLegacy(snapshot))
            files.assertOld(old, "$stage")
        }

        val kills = mutableListOf<Pair<RestoreStage, File>>()
        c.hub.restoreHook = { stage -> kills += stage to files.copyDatabases().also { copies += it } }
        assertEquals(HubRestore.Ok, c.hub.restoreLegacy(snapshot))
        c.automation?.awaitIdle()
        assertEquals(pre + listOf(RestoreStage.AfterCommit, RestoreStage.Checkpointed), kills.map { it.first })

        for ((stage, copy) in kills) {
            files.install(copy)
            val again = files.start()
            if (stage in pre) {
                files.assertOld(old, "$stage")
            } else {
                assertEquals("$stage", listOf("旅行", "生活账本"), files.liveNames())
                assertEquals("$stage", oldIds, files.liveIds().dropLast(1))
                assertEquals("$stage", listOf("旧备份里的"), files.notes(name(files.liveIds().last())))
                assertEquals("$stage", old.dumps[name(oldIds.single())], files.dump(name(oldIds.single())))
                assertEquals("$stage", files.liveIds().size, files.count(META, "ledger"))
            }
            files.stop(again)
        }
    }

    @Test
    fun `7_32 the preview names what goes and what comes, without writing`() = timed {
        val c = files.start()
        seedM4(c)
        val backup = c.hub.backup()
        c.hub.create(LedgerType.CASHBOOK, "后来建的")
        val old = files.snap()

        assertEquals(
            RestorePreview(listOf("生活账本", "旅行", "A股", "港美股", "后来建的"), listOf("生活账本", "旅行", "A股", "港美股"), null),
            c.hub.previewRestore(AppBackupDecodeResult.Full(backup)),
        )
        val legacy = AppBackupDecodeResult.Legacy(smallSnapshot())
        assertEquals(RestorePreview(emptyList(), emptyList(), "生活账本"), c.hub.previewRestore(legacy))
        files.assertOld(old)

        c.hub.edit(1, "占位", "wallet", "green")
        c.hub.delete(1)
        assertEquals(RestorePreview(emptyList(), emptyList(), "生活账本"), c.hub.previewRestore(legacy))
        c.hub.create(LedgerType.INVESTMENT, "生活账本")
        assertEquals(RestorePreview(emptyList(), emptyList(), "生活账本-2"), c.hub.previewRestore(legacy))
    }

    @Test
    fun `7_33 single-ledger mode restores in place or says unsupported`() = timed {
        val db = inMemoryDb()
        try {
            val hub = LedgerHub.single(db, clock = { files.now }, zone = UiFixture.zone)
            addEntry(hub.current.value, 1, "原来的")
            val one = hub.backup()
            addEntry(hub.current.value, 2, "后记的")
            fun notes() = db.openHelper.writableDatabase.query("SELECT note FROM entry ORDER BY note").use { cur ->
                buildList { while (cur.moveToNext()) add(cur.getString(0)) }
            }

            assertEquals(HubRestore.Ok, hub.restoreAll(one))
            assertEquals(listOf("原来的"), notes())

            assertEquals(HubRestore.Ok, hub.restoreLegacy(smallSnapshot()))
            assertEquals(listOf("旧备份里的"), notes())

            val two = one.copy(ledgers = one.ledgers + one.ledgers.single().copy(id = 2, name = "第二本"))
            assertEquals(HubRestore.Unsupported, hub.restoreAll(two))
            val invest = one.ledgers.single().copy(
                type = LedgerType.INVESTMENT,
                cashbook = null,
                invest = InvestBackup(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyMap()),
            )
            assertEquals(HubRestore.Unsupported, hub.restoreAll(one.copy(ledgers = listOf(invest), targetLedgerId = null)))
            assertEquals(listOf("旧备份里的"), notes())
        } finally {
            db.close()
        }
    }
}
