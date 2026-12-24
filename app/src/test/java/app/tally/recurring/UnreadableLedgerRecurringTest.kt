package app.tally.recurring

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.core.recurring.RecurringTemplate
import app.tally.core.recurring.RuleDraft
import app.tally.data.RuleSaveResult
import app.tally.data.category
import app.tally.data.entryDays
import app.tally.data.insertRule
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerContainer
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerHub
import app.tally.ui.UiFixture
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 有一本账本的库打不开时，别的账本照样补记、照样定闹钟（M6-FIX L1）。真文件，打不开用“库文件的位置被一个文件夹占了”模拟。
 * 全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class UnreadableLedgerRecurringTest {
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

    private fun nineOn(date: String): Long = LocalDateTime.parse("${date}T09:00").atZone(UiFixture.zone).toInstant().toEpochMilli()

    private suspend fun ledger(hub: LedgerHub, id: Long): LedgerContainer = checkNotNull(hub.withLedger(id) { it }) { "ledger $id not obtainable" }

    /** 1、2、3 三本收支账本；重开一次（3 号这次还没打开过），再让 3 号的库打不开。 */
    private suspend fun brokenThird(): LedgerHub {
        val first = files.start()
        assertEquals(LedgerCreateResult.Created(2), first.hub.create(LedgerType.CASHBOOK, "旅行"))
        assertEquals(LedgerCreateResult.Created(3), first.hub.create(LedgerType.CASHBOOK, "装修"))
        files.stop(first)
        val hub = files.start().hub
        val path = files.path(LedgerHub.fileName(3))
        app.deleteDatabase(LedgerHub.fileName(3))
        assertTrue(path.mkdirs())
        File(path, "keep").writeText("x")
        return hub
    }

    @Test
    fun `M6-FIX L1 saving a rule re-plans over the readable ledgers when another ledger cannot open`() = runBlocking {
        val hub = brokenThird()
        ledger(hub, 1).db.insertRule("2026-12-20")
        val two = ledger(hub, 2)
        val draft = RuleDraft(
            RecurringTemplate(EntryType.EXPENSE, two.db.category("车贷").id, Currency.CNY, 300_000, ""),
            Frequency.MONTHLY,
            LocalDate.parse("2026-12-12"),
            null,
        )

        val saved = runCatching { two.recurring.save(draft) }

        assertTrue("save must succeed: $saved", saved.getOrNull() is RuleSaveResult.Ok)
        assertEquals(listOf(nineOn("2026-12-12")), alarms())
    }

    @Test
    fun `M6-FIX L1 catch-up records the readable ledgers and still sets the alarm when another ledger cannot open`() = runBlocking {
        val hub = brokenThird()
        ledger(hub, 1).db.insertRule("2026-12-08", note = "一号房租")
        ledger(hub, 2).db.insertRule("2026-12-08", note = "二号订阅")
        val automation = requireNotNull(hub.automation)

        automation.catchUpInBackground(announceMissingRate = false).join()

        assertEquals(listOf("2026-12-08"), ledger(hub, 1).db.entryDays())
        assertEquals(listOf("2026-12-08"), ledger(hub, 2).db.entryDays())
        assertEquals(listOf(nineOn("2027-01-08")), alarms())
    }
}
