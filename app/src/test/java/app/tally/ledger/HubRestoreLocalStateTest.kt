package app.tally.ledger

import app.tally.data.entity.SeenNotificationEntity
import app.tally.data.IncomingNotification
import app.tally.data.Confirmation
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackup
import app.tally.core.ledger.LedgerType
import app.tally.data.IngestResult
import app.tally.data.entity.UnrecognizedNotificationEntity
import app.tally.ledger.LedgerFiles.Companion.MARKER
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.security.PinAttempt
import app.tally.ui.AppContainer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 整机恢复时只属于这台手机的东西：应用锁、自动记账开关、处理过的通知（M8 WI-7，7.22～7.25、A1、A3、A4）。 */
@RunWith(AndroidJUnit4::class)
class HubRestoreLocalStateTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private fun name(id: Long) = LedgerHub.fileName(id)

    private fun lockState() = files.lockRows(META) to files.setting(META, MARKER)

    @Test
    fun `7_22 the app lock and its lockout survive a restore`() = timed {
        val c = files.start()
        val m = seedM4(c)
        repeat(5) { assertEquals(PinAttempt.Wrong, c.lockSettings.attemptPin("000000")) }
        val before = lockState()
        // 锁一共三行：开关、密码摘要、输错记录（含锁定时间）
        assertEquals(3, before.first.size)
        val backup = c.hub.backup()

        c.hub.restoreOk(backup)

        assertEquals(before, lockState())
        files.stop(c)
        files.start()
        assertEquals(before, lockState())
        assertTrue(m.c2 !in files.liveIds())
    }

    /** 库打得开、但少了一张表（查它抛普通的 SQLiteException）：这本本来就要被整本换掉，不能挡住整机恢复。 */
    @Test
    fun `7_22b a ledger whose tables are broken does not block the restore`() = timed {
        val c = files.start()
        val m = seedM4(c)
        val backup = c.hub.backup()
        files.stop(c)
        files.sql(name(1), "DROP TABLE unrecognized_notification")
        val again = files.start()

        again.hub.restoreOk(backup)

        assertTrue(1L !in files.liveIds() && m.c2 !in files.liveIds())
    }

    @Test
    fun `7_23 lock and auto keys in a file are not imported`() = timed {
        val c = files.start()
        seedM4(c)
        c.hub.book(c.hub.targetId()!!).db.settingDao().delete("auto.enabled")
        c.hub.book(c.hub.targetId()!!).db.settingDao().delete("auto.enabledAt")
        val backup = c.hub.backup()
        val planted = mapOf("lock.pinHash" to "假的", "lock.enabled" to "false", "auto.enabled" to "true", "auto.enabledAt" to "1")
        val edited = backup.copy(
            ledgers = backup.ledgers.map { l ->
                l.copy(
                    cashbook = l.cashbook?.let { it.copy(settings = it.settings + planted) },
                    invest = l.invest?.let { it.copy(settings = it.settings + planted) },
                )
            },
        )
        val lock = lockState()

        c.hub.restoreOk(edited)

        for (id in files.liveIds()) {
            val keys = files.settings(name(id)).map { it.first }
            assertTrue("$id: $keys", keys.isNotEmpty() && keys.none { it.startsWith("lock.") || it.startsWith("auto.") })
        }
        assertEquals(lock, lockState())
    }

    private fun auto(at: Long) = listOf("auto.enabled|true", "auto.enabledAt|$at")

    private suspend fun names(c: AppContainer, backup: AppBackup, rename: Map<String, String>) =
        backup.copy(ledgers = backup.ledgers.map { it.copy(name = rename[it.name] ?: it.name) })

    @Test
    fun `7_24 switches follow the ledger by name and the target keeps the old target's`() = timed {
        val c = files.start()
        val m = seedM4(c)
        // 生活账本也开着，开启时间和目标不一样
        files.now += 60_000
        c.hub.book(1).notifications.setEnabled(true)
        files.now -= 60_000
        c.hub.book(1).db.notificationDao().insertUnrecognized(
            UnrecognizedNotificationEntity(source = "假应用", title = "旧的非目标", text = "丢掉", postedAt = 1),
        )
        val targetAuto = files.local(name(m.c2))
        val backup = c.hub.backup()

        c.hub.restoreOk(backup)

        val ids = files.liveIds()
        assertEquals(auto(files.now + 60_000), files.local(name(ids[0])).auto)
        assertEquals(targetAuto.auto, files.local(name(ids[1])).auto)
        assertEquals(auto(files.now), targetAuto.auto)
        assertEquals(targetAuto.unrecognized, files.local(name(ids[1])).unrecognized)
        assertEquals(emptyList<String>(), files.local(name(ids[0])).unrecognized)

        // 改过名：新目标叫别的名字，照样拿到旧目标的开关和没认出的通知
        val renamed = names(c, backup, mapOf("旅行" to "出差", "生活账本" to "旅行"))
        c.hub.restoreOk(renamed)

        val after = files.liveIds()
        assertEquals(listOf("旅行", "出差"), files.liveNames().take(2))
        assertEquals(targetAuto.auto, files.local(name(after[1])).auto)
        assertEquals(targetAuto.unrecognized, files.local(name(after[1])).unrecognized)
        assertEquals("名字对上旧目标“旅行”", auto(files.now), files.local(name(after[0])).auto)
    }

    @Test
    fun `7_25 a notification handled before the restore is never recorded again`() = timed {
        val c = files.start()
        val c2 = created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        c.hub.book(1).notifications.setEnabled(true)
        c.hub.book(c2).notifications.setEnabled(true)
        val old = listOf(payment(100, files.now - 3000), payment(200, files.now - 2000), payment(300, files.now - 1000))
        c.hub.setTarget(1)
        assertEquals(IngestResult.Pending, c.hub.ingest(old[0]))
        assertEquals(IngestResult.Pending, c.hub.ingest(old[1]))
        val first = c.hub.book(1)
        val confirmed = first.notifications.pending().single { it.cents == 200L }
        first.notifications.confirm(confirmed.id, Confirmation(first.db.categoryDao().getAll().first { it.name == "三餐" }.id, 200, "", false))
        c.hub.setTarget(c2)
        assertEquals(IngestResult.Pending, c.hub.ingest(old[2]))
        val second = c.hub.book(c2)
        second.notifications.ignore(second.notifications.pending().single().id)
        val backup = c.hub.backup()

        c.hub.restoreOk(backup)

        val ids = files.liveIds()
        val identities = files.rows(name(ids[0]), "SELECT identity FROM seen_notification ORDER BY identity")
        assertEquals(3, identities.size)
        for (id in ids) {
            assertEquals(identities, files.rows(name(id), "SELECT identity FROM seen_notification ORDER BY identity"))
            assertEquals(listOf("0"), files.rows(name(id), "SELECT COUNT(entryId) FROM seen_notification"))
        }
        val counts = ids.map { files.count(name(it), "entry") to files.count(name(it), "pending_payment") }
        for (n in old) assertEquals(IngestResult.AlreadySeen, c.hub.ingest(n))
        assertEquals(counts, ids.map { files.count(name(it), "entry") to files.count(name(it), "pending_payment") })

        assertEquals(IngestResult.Pending, c.hub.ingest(payment(999, files.now)))
        assertEquals(counts[1].second + 1, files.count(name(ids[1]), "pending_payment"))
        assertEquals(counts[0].second, files.count(name(ids[0]), "pending_payment"))
    }

    /** 两本收支账本各有一笔待确认；返回备份和两条通知。 */
    private suspend fun pendingBackup(): Pair<AppBackup, List<IncomingNotification>> {
        val c = files.start()
        val c2 = created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        c.hub.book(1).notifications.setEnabled(true)
        c.hub.book(c2).notifications.setEnabled(true)
        val held = listOf(payment(111), payment(222))
        c.hub.setTarget(1)
        assertEquals(IngestResult.Pending, c.hub.ingest(held[0]))
        c.hub.setTarget(c2)
        assertEquals(IngestResult.Pending, c.hub.ingest(held[1]))
        val backup = c.hub.backup()
        files.cleanUp()
        return backup to held
    }

    private suspend fun assertAlreadySeen(c: AppContainer, held: List<IncomingNotification>) {
        c.hub.book(c.hub.targetId()!!).notifications.setEnabled(true)
        val pending = files.liveIds().filter { files.exists(name(it)) }.sumOf { files.count(name(it), "pending_payment") }
        for (n in held) assertEquals(IngestResult.AlreadySeen, c.hub.ingest(n))
        assertEquals(pending, files.liveIds().filter { files.exists(name(it)) }.sumOf { files.count(name(it), "pending_payment") })
    }

    @Test
    fun `A1 pending payments in a backup are not recorded again on a fresh phone`() = timed {
        val (backup, held) = pendingBackup()
        val c = files.start()

        c.hub.restoreOk(backup)

        for (id in files.liveIds()) assertEquals(2, files.count(name(id), "seen_notification"))
        assertAlreadySeen(c, held)
    }

    @Test
    fun `A1 legacy overwrite marks the pending payments seen where notifications go`() = timed {
        val (backup, held) = pendingBackup()
        val snapshot = backup.ledgers[0].cashbook!!
        val c = files.start()
        val other = created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        c.hub.setTarget(other)

        assertEquals(HubRestore.Ok, c.hub.restoreLegacy(snapshot))

        assertEquals(other, c.hub.targetId())
        assertAlreadySeen(c, listOf(held[0]))
        c.hub.setTarget(1)
        assertAlreadySeen(c, listOf(held[0]))
    }

    @Test
    fun `A1 legacy create marks the pending payments seen where notifications go`() = timed {
        val (backup, held) = pendingBackup()
        val snapshot = backup.ledgers[0].cashbook!!
        val c = files.start()
        val other = created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        c.hub.book(other).db.notificationDao().insertSeenIfNew(SeenNotificationEntity("phone-old", files.now, null))
        c.hub.delete(1)

        assertEquals(HubRestore.Ok, c.hub.restoreLegacy(snapshot))

        val new = files.liveIds().last()
        assertTrue("phone-old" in files.local(name(new)).seen)
        assertEquals(other, c.hub.targetId())
        assertAlreadySeen(c, listOf(held[0]))
        c.hub.setTarget(new)
        assertAlreadySeen(c, listOf(held[0]))
    }

    @Test
    fun `A3 the effective target is what carries over, not the stored one`() = timed {
        for (stored in listOf<Long?>(null, 99L)) {
            files.cleanUp()
            val c = files.start()
            created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
            c.hub.book(1).notifications.setEnabled(true)
            if (stored != null) requireNotNull(c.hub.registry).setTarget(stored)
            val before = files.local(name(1)).auto
            val backup = c.hub.backup()
            val renamed = backup.copy(ledgers = backup.ledgers.map { it.copy(name = if (it.id == 1L) "改过名" else it.name) })

            c.hub.restoreOk(renamed)

            val target = c.hub.targetContainer()!!
            assertEquals("stored=$stored", before, files.local(name(target.id)).auto)
            assertEquals("stored=$stored", IngestResult.Pending, c.hub.ingest(payment(500)))
        }
    }

    @Test
    fun `A4 the new target's switches are replaced, never merged`() = timed {
        val c = files.start()
        val b = created(c.hub.create(LedgerType.CASHBOOK, "乙"))
        c.hub.book(b).notifications.setEnabled(true)
        c.hub.setTarget(1)
        val backup = c.hub.backup()

        // 备份里的目标改指向“乙”：它的同名旧账本开着，但旧的生效目标没开
        c.hub.restoreOk(backup.copy(targetLedgerId = b))

        val target = c.hub.targetContainer()!!
        assertEquals(files.liveIds()[1], target.id)
        assertEquals(emptyList<String>(), files.local(name(target.id)).auto)
        assertEquals(IngestResult.Off, c.hub.ingest(payment(500)))
    }
}
