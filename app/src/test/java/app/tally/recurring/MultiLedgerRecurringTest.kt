package app.tally.recurring

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.core.recurring.AlarmPlanner
import app.tally.core.recurring.Frequency
import app.tally.core.recurring.RecurringTemplate
import app.tally.core.recurring.RuleDraft
import app.tally.data.BackupRepository
import app.tally.data.RestoreResult
import app.tally.data.RuleSaveResult
import app.tally.data.TallyDatabase
import app.tally.data.category
import app.tally.data.entity.CategoryEntity
import app.tally.data.entryDays
import app.tally.data.inMemoryDb
import app.tally.data.insertRule
import app.tally.data.state
import app.tally.ledger.LedgerContainer
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerHub
import app.tally.data.meta.LedgerCreateResult
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 几本收支账本共用一个周期账闹钟（M6-10.07～10.12、10.21、10.22，外加 WI-6 留下的“删账本后重排闹钟”）：
 * 闹钟永远是全部收支账本的周期账合起来算的下一次（投资账本不算），不管是哪本、哪种操作触发的重排；
 * 补记把每本到期的记进它自己，只发一条“记了几笔”通知。真文件（正式接线），闹钟和通知用 Robolectric 的影子。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class MultiLedgerRecurringTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val defaultOpen = AppContainer.openHub

    private val actions = listOf(
        "app.tally.action.RECURRING_ALARM",
        "android.intent.action.BOOT_COMPLETED",
        "android.intent.action.MY_PACKAGE_REPLACED",
        "android.intent.action.TIME_SET",
        "android.intent.action.TIMEZONE_CHANGED",
    )

    @Before
    fun setUp() {
        files.cleanUp()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        AppContainer.openHub = defaultOpen
        files.cleanUp()
    }

    /** 等广播送达、后台补记做完。 */
    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        runBlocking { AppContainer.get(app).automation?.awaitIdle() }
    }

    private fun broadcast(action: String) {
        app.sendBroadcast(Intent(action).setPackage(app.packageName))
        settle()
    }

    private fun alarms(): List<Long> =
        shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.map { it.triggerAtMs }

    private fun texts(): List<String> = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        .map { it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() }

    private fun nineOn(date: String): Long = LocalDateTime.parse("${date}T09:00").atZone(UiFixture.zone).toInstant().toEpochMilli()

    private suspend fun create(hub: LedgerHub, name: String, type: LedgerType = LedgerType.CASHBOOK): Long =
        (hub.create(type, name) as LedgerCreateResult.Created).id

    /** 账本 [id] 的容器（像界面一样拿到后在外面用，不在 hub 的锁里调仓库）。 */
    private suspend fun ledger(hub: LedgerHub, id: Long): LedgerContainer = checkNotNull(hub.withLedger(id) { it }) { "ledger $id not obtainable" }

    private suspend fun notes(c: LedgerContainer): List<String> = c.db.entryDao().getAll().map { it.note }.sorted()

    /** 投资账本里硬塞一条（更早的）周期账：它不该被算进闹钟，也不该被补记。 */
    private suspend fun ruleInInvestment(hub: LedgerHub, id: Long, start: String) {
        val db = ledger(hub, id).db
        db.categoryDao().insert(CategoryEntity(parentId = null, type = EntryType.EXPENSE, name = "三餐", sortOrder = 0))
        db.insertRule(start, note = "投资里的")
    }

    /** 1 号（生活账本）、2 号（收支）、3 号（投资）三本，当前是 1 号。 */
    private suspend fun threeLedgers(): Pair<AppContainer, LedgerHub> {
        val container = files.start()
        val hub = container.hub
        assertEquals(2L, create(hub, "旅行"))
        assertEquals(3L, create(hub, "股票", LedgerType.INVESTMENT))
        return container to hub
    }

    @Test
    fun `M6-10_07 one alarm at the earliest due date across cashbook ledgers`() = runBlocking {
        val (container, hub) = threeLedgers()
        ledger(hub, 1).db.insertRule("2026-12-20")
        ledger(hub, 2).db.insertRule("2026-12-12")
        ruleInInvestment(hub, 3, "2026-12-10")

        requireNotNull(container.automation).reschedule()

        assertEquals(listOf(nineOn("2026-12-12")), alarms())
    }

    @Test
    fun `M6-10_08 a rule change in either ledger re-plans over all ledgers`(): Unit = runBlocking {
        val (_, hub) = threeLedgers()
        val books = listOf(ledger(hub, 1), ledger(hub, 2))
        val first = LocalDate.parse("2026-12-09")
        val day = Arb.long(0L, LocalDate.parse("2027-03-01").toEpochDay() - first.toEpochDay()).map { first.plusDays(it).toString() }
        checkAll(10, Arb.list(day, 1..3), Arb.list(day, 1..3), Arb.int(0, 1), Arb.int(0, 2), day) { days1, days2, which, op, added ->
            for (b in books) b.db.recurringDao().getAll().forEach { b.db.recurringDao().deleteById(it.id) }
            val ids1 = days1.map { books[0].db.insertRule(it) }
            val ids2 = days2.map { books[1].db.insertRule(it) }
            val book = books[which]
            val target = (if (which == 0) ids1 else ids2).first()
            when (op) {
                0 -> {
                    val draft = RuleDraft(
                        RecurringTemplate(EntryType.EXPENSE, book.db.category("车贷").id, Currency.CNY, 300_000, ""),
                        Frequency.MONTHLY,
                        LocalDate.parse(added),
                        null,
                    )
                    assertTrue(book.recurring.save(draft) is RuleSaveResult.Ok)
                }
                1 -> assertTrue(book.recurring.pause(target) is RuleSaveResult.Ok)
                else -> book.recurring.delete(target)
            }
            val all = books.flatMap { b -> b.db.recurringDao().getAll().map { it.state() } }
            val expected = listOfNotNull(AlarmPlanner.next(all, Instant.ofEpochMilli(files.now), UiFixture.zone)).map { it.toEpochMilli() }
            assertEquals("ledger ${which + 1} op $op: $days1 | $days2 | $added", expected, alarms())
        }
    }

    /** 1 号一条今天到期，2 号两条今天到期（备注各不相同），还有一本投资账本。 */
    private suspend fun dueInBoth(): LedgerHub {
        val (_, hub) = threeLedgers()
        ledger(hub, 1).db.insertRule("2026-12-08", note = "一号房租")
        ledger(hub, 2).db.insertRule("2026-12-08", note = "二号订阅")
        ledger(hub, 2).db.insertRule("2026-12-08", note = "二号保险", category = "车贷")
        ruleInInvestment(hub, 3, "2026-12-08")
        return hub
    }

    private suspend fun assertEachLedgerGotItsOwn(hub: LedgerHub) {
        assertEquals(listOf("2026-12-08"), ledger(hub, 1).db.entryDays())
        assertEquals(listOf("一号房租"), notes(ledger(hub, 1)))
        assertEquals(listOf("2026-12-08", "2026-12-08"), ledger(hub, 2).db.entryDays())
        assertEquals(listOf("二号保险", "二号订阅"), notes(ledger(hub, 2)))
        assertEquals(emptyList<String>(), notes(ledger(hub, 3)))
    }

    @Test
    fun `M6-10_09 catch-up records each ledger's due rules into that ledger with one notification for the total`() = runBlocking {
        val hub = dueInBoth()
        broadcast(actions[0])
        assertEachLedgerGotItsOwn(hub)
        assertEquals(listOf("已自动记 3 笔周期账"), texts())
    }

    @Test
    fun `M6-10_10 all five triggers in a row still give one plus two entries, one alarm and one notification`() = runBlocking {
        val hub = dueInBoth()
        actions.forEach(::broadcast)
        assertEachLedgerGotItsOwn(hub)
        assertEquals(listOf(nineOn("2027-01-08")), alarms())
        assertEquals(listOf("已自动记 3 笔周期账"), texts())
    }

    @Test
    fun `M6-10_11 a ledger deleted before the alarm rings is skipped`() = runBlocking {
        val (container, hub) = threeLedgers()
        ledger(hub, 1).db.insertRule("2026-12-08", note = "一号房租")
        ledger(hub, 2).db.insertRule("2026-12-08", note = "二号订阅")
        requireNotNull(container.automation).reschedule()
        assertTrue(hub.delete(2) is LedgerDeleteResult.Deleted)

        broadcast(actions[0])

        assertEquals(listOf("一号房租"), notes(ledger(hub, 1)))
        assertEquals(listOf("已自动记 1 笔周期账"), texts())
        assertFalse(files.exists(LedgerHub.fileName(2)))
        assertEquals(listOf(nineOn("2027-01-08")), alarms())
    }

    @Test
    fun `M6-10_12 a missing rate in any ledger posts the missing-rate notice once and the other ledger is still recorded`() = runBlocking {
        val (_, hub) = threeLedgers()
        ledger(hub, 1).db.insertRule("2026-12-08", note = "一号房租")
        ledger(hub, 2).db.insertRule("2026-12-08", currency = Currency.USD, note = "二号美元")

        broadcast(actions[0])

        assertEquals(1, texts().count { it == "有周期账缺汇率" })
        assertTrue(texts().contains("已自动记 1 笔周期账"))
        assertEquals(listOf("一号房租"), notes(ledger(hub, 1)))
        assertEquals(emptyList<String>(), notes(ledger(hub, 2)))
    }

    @Test
    fun `M6-10_21 wipe or restore in ledger B re-plans over all ledgers, not B alone`() = runBlocking {
        val (_, hub) = threeLedgers()
        ledger(hub, 1).db.insertRule("2026-12-12", note = "一号")
        ledger(hub, 2).db.insertRule("2026-12-30", note = "二号")
        hub.switchTo(2)
        val a = ledger(hub, 1)
        val b = ledger(hub, 2)
        val aRules = a.db.recurringDao().getAll()

        b.wipe.clearEntries()
        assertEquals(listOf(nineOn("2026-12-12")), alarms())

        val fresh = inMemoryDb()
        val empty = try {
            BackupRepository(fresh, app.contentResolver, { files.now }).snapshot()
        } finally {
            fresh.close()
        }
        assertEquals(emptyList<Any>(), empty.recurringRules)
        assertEquals(RestoreResult.Ok, BackupRepository(b.db, app.contentResolver, { files.now }, b.onRulesChanged).restore(empty))
        assertEquals(emptyList<Any>(), b.db.recurringDao().getAll())
        assertEquals(listOf(nineOn("2026-12-12")), alarms())
        assertEquals(aRules, a.db.recurringDao().getAll())
    }

    @Test
    fun `deleting a ledger re-plans the alarm over the ledgers that remain`() = runBlocking {
        val (_, hub) = threeLedgers()
        ledger(hub, 1).db.insertRule("2026-12-20")
        val draft = RuleDraft(
            RecurringTemplate(EntryType.EXPENSE, ledger(hub, 2).db.category("车贷").id, Currency.CNY, 300_000, ""),
            Frequency.MONTHLY,
            LocalDate.parse("2026-12-12"),
            null,
        )
        assertTrue(ledger(hub, 2).recurring.save(draft) is RuleSaveResult.Ok)
        assertEquals(listOf(nineOn("2026-12-12")), alarms())

        assertTrue(hub.delete(2) is LedgerDeleteResult.Deleted)
        assertEquals(listOf(nineOn("2026-12-20")), alarms())

        assertTrue(hub.delete(1) is LedgerDeleteResult.Deleted)
        assertEquals(emptyList<Long>(), alarms())
    }

    /** 冷启动：两本账本的真文件事先写好并关掉，进程里还没有容器；接下来由广播第一次打开。 */
    private fun coldStart(action: String) = runBlocking {
        val container = files.start()
        assertEquals(2L, create(container.hub, "旅行"))
        ledger(container.hub, 1).db.insertRule("2026-12-08", note = "一号房租")
        ledger(container.hub, 2).db.insertRule("2026-12-08", note = "二号订阅")
        files.stop(container)
        AppContainer.install(null)
        AppContainer.openHub = {
            LedgerHub.open(it, clock = { files.now }, zone = UiFixture.zone, pinHasher = files.hasher, alarmZone = { UiFixture.zone }, bootClock = { files.boot })
        }

        broadcast(action)
        files.stop(files.track(AppContainer.get(app)))

        assertEquals(listOf("2026-12-08"), days(LedgerFiles.TALLY))
        assertEquals(listOf("2026-12-08"), days(LedgerHub.fileName(2)))
        assertEquals(listOf("已自动记 2 笔周期账"), texts())
        assertEquals(listOf(nineOn("2027-01-08")), alarms())
    }

    private suspend fun days(file: String): List<String> {
        val db = TallyDatabase.builder(app, file, seed = false).build()
        try {
            return db.entryDays()
        } finally {
            db.close()
        }
    }

    @Test
    fun `M6-10_22 the alarm on a cold start catches up a ledger never opened in this process`() = coldStart(actions[0])

    @Test
    fun `M6-10_22 boot on a cold start catches up a ledger never opened in this process`() = coldStart(actions[1])
}
