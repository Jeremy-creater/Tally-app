package app.tally.recurring

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.core.recurring.RecurringTemplate
import app.tally.core.recurring.RuleDraft
import app.tally.data.BackupRepository
import app.tally.data.RestoreResult
import app.tally.data.RuleSaveResult
import app.tally.data.category
import app.tally.data.insertRule
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** M28-07 的闹钟部分：改周期账、恢复备份、清空之后，闹钟跟着重定或取消。 */
@RunWith(AndroidJUnit4::class)
class AlarmRescheduleTest : RecurringAutomationTestBase() {
    private fun draft(start: String, id: Long? = null) = runBlocking {
        RuleDraft(
            RecurringTemplate(EntryType.EXPENSE, db.category("车贷").id, Currency.CNY, 300_000, ""),
            Frequency.MONTHLY,
            LocalDate.parse(start),
            id,
        )
    }

    private fun save(start: String, id: Long? = null): Long =
        (runBlocking { container.recurring.save(draft(start, id)) } as RuleSaveResult.Ok).id

    private fun backup() = BackupRepository(db, app.contentResolver, { now }, container.onRulesChanged)

    @Test
    fun `saving, editing, pausing, resuming and deleting keep the alarm right`() {
        val id = save("2026-12-15")
        assertEquals(listOf(nineOn("2026-12-15")), alarms())

        save("2026-12-20", id)
        assertEquals(listOf(nineOn("2026-12-20")), alarms())

        runBlocking { container.recurring.pause(id) }
        assertEquals(emptyList<Long>(), alarms())

        runBlocking { container.recurring.resume(id) }
        assertEquals(listOf(nineOn("2026-12-20")), alarms())

        runBlocking { container.recurring.delete(id) }
        assertEquals(emptyList<Long>(), alarms())
    }

    @Test
    fun `restoring a backup sets the alarm for its rules or cancels it`() {
        val empty = runBlocking { backup().snapshot() }
        save("2026-12-15")
        val one = runBlocking { backup().snapshot() }

        assertEquals(RestoreResult.Ok, runBlocking { backup().restore(empty) })
        assertEquals(emptyList<Long>(), alarms())

        assertEquals(RestoreResult.Ok, runBlocking { backup().restore(one) })
        assertEquals(listOf(nineOn("2026-12-15")), alarms())
    }

    @Test
    fun `wiping entries sets the alarm again`() {
        runBlocking { db.insertRule("2026-09-15", handled = "2026-10-15") }
        runBlocking { container.wipe.clearEntries() }
        assertEquals(listOf(nineOn("2026-12-15")), alarms())
    }
}
