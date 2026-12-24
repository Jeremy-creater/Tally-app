package app.tally.ledger

import android.Manifest
import android.app.AlarmManager
import android.app.Application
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
import app.tally.data.RuleSaveResult
import app.tally.data.category
import app.tally.data.insertRule
import app.tally.data.meta.LedgerCreateResult
import app.tally.data.state
import app.tally.notify.WECHAT
import app.tally.notify.notification
import app.tally.notify.posted
import app.tally.ui.UiFixture
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 周期账自动处理和账本中心交错进行时不会互相卡死（M6-FIX M2）：补记、两本账本里会触发重排闹钟的操作（存周期账、一键清空）、
 * 通知记到目标账本、新建/切换/删除账本同时跑，全部在限时内做完；做完后闹钟等于剩下的收支账本合起来算的下一次，
 * 磁盘文件和登记表一致。真文件，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class AutomationHubConcurrencyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun setUp() {
        files.cleanUp()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() = files.cleanUp()

    private fun alarms(): List<Long> =
        shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.map { it.triggerAtMs }

    private suspend fun ledger(hub: LedgerHub, id: Long): LedgerContainer = checkNotNull(hub.withLedger(id) { it }) { "ledger $id not obtainable" }

    private fun created(result: LedgerCreateResult): Long = (result as LedgerCreateResult.Created).id

    private suspend fun draft(c: LedgerContainer, start: String) = RuleDraft(
        RecurringTemplate(EntryType.EXPENSE, c.db.category("车贷").id, Currency.CNY, 300_000, ""),
        Frequency.MONTHLY,
        LocalDate.parse(start),
        null,
    )

    @Test
    fun `M6-FIX M2 automation and hub operations interleaved all finish and leave a consistent alarm and disk`() = runBlocking {
        repeat(3) { round ->
            files.cleanUp()
            val c = files.start()
            val hub = c.hub
            val automation = requireNotNull(hub.automation)
            val two = created(hub.create(LedgerType.CASHBOOK, "旅行"))
            val doomed = created(hub.create(LedgerType.CASHBOOK, "装修"))
            val invest = created(hub.create(LedgerType.INVESTMENT, "股票"))
            val a = ledger(hub, 1)
            val b = ledger(hub, two)
            a.db.insertRule("2026-12-08", note = "一号房租")
            b.db.insertRule("2026-12-08", note = "二号订阅")
            ledger(hub, doomed).db.insertRule("2026-12-09", note = "要删的")
            b.notifications.setEnabled(true)
            assertTrue(hub.setTarget(two))

            val finished = withTimeoutOrNull(20_000) {
                coroutineScope {
                    val jobs = listOf(
                        async(Dispatchers.Default) { repeat(3) { automation.catchUpInBackground(announceMissingRate = true).join() } },
                        async(Dispatchers.Default) {
                            repeat(3) { i -> assertTrue(a.recurring.save(draft(a, "2026-12-${15 + i}")) is RuleSaveResult.Ok) }
                        },
                        async(Dispatchers.Default) {
                            repeat(3) { i -> assertTrue(b.recurring.save(draft(b, "2026-12-${20 + i}")) is RuleSaveResult.Ok) }
                            b.wipe.clearEntries()
                        },
                        async(Dispatchers.Default) { repeat(2) { a.wipe.clearEntries() } },
                        async(Dispatchers.Default) {
                            repeat(4) { i ->
                                hub.targetIntake.receive(listOf(posted(WECHAT, notification("微信支付", "已支付¥1${i}.00", files.now + i), id = 100 + i)))
                            }
                            hub.targetIntake.awaitIdle()
                        },
                        async(Dispatchers.Default) {
                            val extra = created(hub.create(LedgerType.CASHBOOK, "临时"))
                            assertEquals(LedgerSwitchResult.Switched, hub.switchTo(extra))
                            assertEquals(LedgerSwitchResult.Switched, hub.switchTo(invest))
                            assertTrue(hub.delete(doomed) is LedgerDeleteResult.Deleted)
                            assertTrue(hub.delete(extra) is LedgerDeleteResult.Deleted)
                            assertEquals(LedgerSwitchResult.Switched, hub.switchTo(two))
                        },
                    )
                    jobs.awaitAll()
                }
                automation.awaitIdle()
                true
            }
            assertNotNull("round $round: interleaved operations did not finish in 20 s (deadlock?)", finished)

            val live = hub.ledgers()
            assertEquals("round $round", listOf(1L, two, invest), live.map { it.id })
            val rules = live.filter { it.type == LedgerType.CASHBOOK }.flatMap { row ->
                ledger(hub, row.id).db.recurringDao().getAll().map { it.state() }
            }
            val expected = listOfNotNull(AlarmPlanner.next(rules, Instant.ofEpochMilli(files.now), UiFixture.zone)).map { it.toEpochMilli() }
            assertEquals("round $round: alarm over the remaining cashbook ledgers", expected, alarms())
            assertEquals(two, hub.current.value.id)
            files.stop(c)
            assertEquals(listOf(1L, two, invest), files.ledgerIds())
            assertEquals(files.ledgerIds().toSet(), files.fileIds())
        }
    }
}
