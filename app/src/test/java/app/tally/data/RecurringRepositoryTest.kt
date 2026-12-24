package app.tally.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.core.recurring.RecurringTemplate
import app.tally.core.recurring.RuleDraft
import app.tally.core.recurring.RuleError
import app.tally.ui.UiFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId

/** M27-01～09、M23-10：周期账的生成、保存、暂停、删除，对着真实数据库。 */
@RunWith(AndroidJUnit4::class)
class RecurringRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = inMemoryDb()
    private var today = "2026-12-08"
    private val repo = RecurringRepository(db, { clockAt(today) }, UiFixture.zone)

    @After
    fun close() = db.close()

    private suspend fun entries() = db.entryDao().getAll().sortedBy { it.occurredAt }

    private suspend fun draft(
        start: String = "2026-12-08",
        cents: Long = 300_000,
        frequency: Frequency = Frequency.MONTHLY,
        id: Long? = null,
        category: Long? = null,
        type: EntryType = EntryType.EXPENSE,
        currency: Currency = Currency.CNY,
    ) = RuleDraft(
        RecurringTemplate(type, category ?: db.category("三餐").id, currency, cents, ""),
        frequency,
        java.time.LocalDate.parse(start),
        id,
    )

    // M27-01
    @Test
    fun `three missed months give three entries at noon and leave the last used category alone`(): Unit = runBlocking {
        val settings = SettingsRepository(db)
        val other = db.category("打车").id
        settings.setLastUsedCategory(EntryType.EXPENSE, other)
        val id = db.insertRule("2026-09-15", note = "车贷")

        assertEquals(CatchUpReport(generated = 3), repo.runCatchUp())

        val rows = entries()
        assertEquals(listOf(noonOf("2026-09-15"), noonOf("2026-10-15"), noonOf("2026-11-15")), rows.map { it.occurredAt })
        for (e in rows) {
            assertEquals(EntryType.EXPENSE, e.type)
            assertEquals(db.category("三餐").id, e.categoryId)
            assertEquals("车贷", e.note)
            assertEquals(Currency.CNY, e.currency)
            assertEquals(300_000L, e.originalCents)
            assertEquals(300_000L, e.cnyCents)
            assertEquals(1_000_000L, e.rateMicros)
            assertEquals(clockAt(today), e.createdAt)
        }
        assertEquals(epochDay("2026-11-15"), db.rule(id).handledThroughDay)
        assertEquals(epochDay("2026-11-15"), db.rule(id).lastGeneratedDay)
        assertEquals(other, settings.lastUsedCategory(EntryType.EXPENSE))
    }

    // M27-02
    @Test
    fun `each run uses the rate of that day and old rows are never recomputed`(): Unit = runBlocking {
        val settings = SettingsRepository(db)
        settings.setRate(Currency.USD, 7_123_400)
        db.insertRule("2026-09-15", cents = 1050, currency = Currency.USD)
        db.insertRule("2026-11-15", cents = 1050, currency = Currency.USDT, note = "u")
        repo.runCatchUp()
        val old = entries()
        assertEquals(listOf(7480L, 7480L, 7480L, 7480L), old.map { it.cnyCents })

        settings.setRate(Currency.USD, 7_000_000)
        today = "2026-12-15"
        assertEquals(2, repo.runCatchUp().generated)

        val all = entries()
        assertEquals(old, all.filter { it.day < "2026-12-01" })
        assertEquals(listOf(7350L, 7350L), all.filter { it.day == "2026-12-15" }.map { it.cnyCents })
    }

    // M27-03
    @Test
    fun `a rule without a rate waits without moving and does not stop the others`(): Unit = runBlocking {
        val waiting = db.insertRule("2026-09-15", cents = 1050, currency = Currency.USD, note = "usd")
        db.insertRule("2026-09-15", note = "cny")

        assertEquals(CatchUpReport(generated = 3, missingRate = setOf(waiting)), repo.runCatchUp())
        assertEquals(listOf("cny", "cny", "cny"), entries().map { it.note })
        assertEquals(null, db.rule(waiting).handledThroughDay)
        assertEquals(null, db.rule(waiting).lastGeneratedDay)

        SettingsRepository(db).setRate(Currency.USD, 7_000_000)
        assertEquals(CatchUpReport(generated = 3), repo.runCatchUp())
        assertEquals(listOf(7350L, 7350L, 7350L), entries().filter { it.note == "usd" }.map { it.cnyCents })
        assertEquals(CatchUpReport(), repo.runCatchUp())
        assertEquals(6, db.entryDao().count())
    }

    // M27-04
    @Test
    fun `ten runs at once record each period exactly once`(): Unit = runBlocking {
        context.deleteDatabase("recurring-concurrency.db")
        val fileDb = TallyDatabase.builder(context, "recurring-concurrency.db").build()
        try {
            fileDb.insertRule("2026-09-15")
            val repos = List(2) { RecurringRepository(fileDb, { clockAt(today) }, UiFixture.zone) }
            val reports = (0 until 10).map { i -> async(Dispatchers.IO) { repos[i % 2].runCatchUp() } }.awaitAll()
            assertEquals(listOf("2026-09-15", "2026-10-15", "2026-11-15"), fileDb.entryDays())
            assertEquals(3, reports.sumOf { it.generated })
        } finally {
            fileDb.close()
            context.deleteDatabase("recurring-concurrency.db")
        }
    }

    // M27-05
    @Test
    fun `a failure part way leaves that rule untouched and the others recorded`(): Unit = runBlocking {
        val broken = listOf(
            "BEFORE INSERT ON entry WHEN NEW.note = '坏' AND (SELECT COUNT(*) FROM entry WHERE note = '坏') >= 2",
            "BEFORE UPDATE ON recurring_rule WHEN OLD.note = '坏'",
        )
        for (condition in broken) {
            db.sql("DELETE FROM entry")
            db.sql("DELETE FROM recurring_rule")
            val bad = db.insertRule("2026-09-15", note = "坏")
            db.insertRule("2026-09-15", note = "好")
            db.sql("CREATE TRIGGER boom $condition BEGIN SELECT RAISE(ABORT, 'boom'); END")

            assertEquals(condition, CatchUpReport(generated = 3, failed = setOf(bad)), repo.runCatchUp())
            assertEquals(condition, listOf("好", "好", "好"), entries().map { it.note })
            assertEquals(condition, null, db.rule(bad).handledThroughDay)

            db.sql("DROP TRIGGER boom")
            assertEquals(condition, CatchUpReport(generated = 3), repo.runCatchUp())
            assertEquals(condition, 3, entries().count { it.note == "坏" })
        }
    }

    // M27-06
    @Test
    fun `moving the clock or the time zone back never records a period twice`(): Unit = runBlocking {
        val id = db.insertRule("2026-09-15")
        repo.runCatchUp()
        val before = entries()
        assertEquals(3, before.size)

        today = "2026-10-01"
        assertEquals(0, repo.runCatchUp().generated)
        today = "2026-11-15"
        assertEquals(0, RecurringRepository(db, { clockAt(today) }, ZoneId.of("America/Los_Angeles")).runCatchUp().generated)
        today = "2026-12-08"
        assertEquals(0, repo.runCatchUp().generated)

        assertEquals(before, entries())
        assertEquals(epochDay("2026-11-15"), db.rule(id).handledThroughDay)
    }

    // M27-07
    @Test
    fun `editing the amount first records what was already due at the old amount`(): Unit = runBlocking {
        val id = db.insertRule("2026-09-15", handled = "2026-10-15")

        assertEquals(RuleSaveResult.Ok(id), repo.save(draft(start = "2026-09-15", cents = 400_000, id = id)))

        assertEquals(listOf("2026-11-15" to 300_000L), entries().map { it.day to it.originalCents })
        assertEquals(400_000L, db.rule(id).originalCents)
        assertEquals(1L, db.rule(id).createdAt)
        today = "2026-12-15"
        repo.runCatchUp()
        assertEquals(listOf(300_000L, 400_000L), entries().map { it.originalCents })
    }

    // M27-07
    @Test
    fun `pausing first records what was already due, and resuming skips the paused time`(): Unit = runBlocking {
        val id = db.insertRule("2026-09-15", handled = "2026-10-15")

        assertEquals(RuleSaveResult.Ok(id), repo.pause(id))
        assertEquals(listOf("2026-11-15"), db.entryDays())
        assertEquals(true, db.rule(id).paused)
        today = "2027-02-15"
        assertEquals(0, repo.runCatchUp().generated)

        assertEquals(RuleSaveResult.Ok(id), repo.resume(id))
        assertEquals(false, db.rule(id).paused)
        assertEquals(listOf("2026-11-15", "2027-02-15"), db.entryDays())
    }

    // M27-07
    @Test
    fun `changing the schedule first records what was already due`(): Unit = runBlocking {
        val id = db.insertRule("2026-09-15", handled = "2026-10-15")

        repo.save(draft(start = "2026-12-08", cents = 400_000, frequency = Frequency.WEEKLY, id = id))

        assertEquals(
            listOf("2026-11-15" to 300_000L, "2026-12-08" to 400_000L),
            entries().map { it.day to it.originalCents },
        )
        assertEquals(Frequency.WEEKLY, db.rule(id).frequency)
        assertEquals(epochDay("2026-12-08"), db.rule(id).startDay)
    }

    // M27-07: more than one pass of 120 is pending
    @Test
    fun `editing or pausing loses nothing even when more than 120 periods are pending`(): Unit = runBlocking {
        // 2023-01-02 到 2026-12-07 的每个周一，共 206 个
        val edited = db.insertRule("2023-01-02", Frequency.WEEKLY, cents = 100, note = "改")
        val paused = db.insertRule("2023-01-02", Frequency.WEEKLY, cents = 100, note = "停")

        repo.save(draft(start = "2023-01-02", cents = 200, frequency = Frequency.WEEKLY, id = edited))
        repo.pause(paused)

        val rows = entries()
        assertEquals(206, rows.count { it.note == "改" })
        assertEquals(206, rows.count { it.note == "停" })
        assertEquals(setOf(100L), rows.map { it.originalCents }.toSet())
        assertEquals(epochDay("2026-12-07"), db.rule(paused).handledThroughDay)
    }

    // M27-07
    @Test
    fun `if recording the due periods fails, neither the edit nor the pause happens`(): Unit = runBlocking {
        val id = db.insertRule("2026-09-15", handled = "2026-10-15")
        val before = db.rule(id)
        db.sql("CREATE TRIGGER boom BEFORE INSERT ON entry BEGIN SELECT RAISE(ABORT, 'boom'); END")

        assertEquals(RuleSaveResult.Failed, repo.save(draft(start = "2026-09-15", cents = 400_000, id = id)))
        assertEquals(RuleSaveResult.Failed, repo.pause(id))
        assertEquals(before, db.rule(id))
        assertEquals(0, db.entryDao().count())
    }

    // M27-08
    @Test
    fun `invalid rules are refused and leave no row and no entry`(): Unit = runBlocking {
        val salary = db.category("工资").id
        val cases = listOf(
            draft(start = "2026-12-07") to RuleError.StartInPast,
            draft(start = "2201-01-01") to RuleError.StartTooLate,
            draft(cents = 0) to RuleError.NonPositiveAmount,
            draft(cents = 1_000_000_001) to RuleError.OverCap,
            draft(category = salary) to RuleError.CategoryTypeMismatch,
            draft(category = 999_999) to RuleError.UnknownCategory,
        )
        for ((bad, error) in cases) assertEquals(RuleSaveResult.Rejected(error), repo.save(bad))
        assertEquals(emptyList<Any>(), db.recurringDao().getAll())
        assertEquals(0, db.entryDao().count())

        val id = db.insertRule("2026-09-15", handled = "2026-11-15")
        val before = db.rule(id)
        assertEquals(RuleSaveResult.Rejected(RuleError.StartInPast), repo.save(draft(start = "2026-11-01", id = id)))
        assertEquals(before, db.rule(id))
        assertEquals(0, db.entryDao().count())
    }

    // M27-08
    @Test
    fun `a new rule starting today is saved and recorded once`(): Unit = runBlocking {
        val result = repo.save(draft())

        val row = db.recurringDao().getAll().single()
        assertEquals(RuleSaveResult.Ok(row.id), result)
        assertEquals(epochDay("2026-12-08"), row.startDay)
        assertEquals(epochDay("2026-12-08"), row.handledThroughDay)
        assertEquals(clockAt(today), row.createdAt)
        assertEquals(listOf("2026-12-08"), db.entryDays())
        repo.runCatchUp()
        assertEquals(1, db.entryDao().count())
    }

    @Test
    fun `an id that does not exist is reported and nothing is written`(): Unit = runBlocking {
        assertEquals(RuleSaveResult.NotFound, repo.save(draft(id = 42)))
        assertEquals(RuleSaveResult.NotFound, repo.pause(42))
        assertEquals(RuleSaveResult.NotFound, repo.resume(42))
        assertEquals(emptyList<Any>(), db.recurringDao().getAll())
        assertEquals(0, db.entryDao().count())
    }

    // M27-09
    @Test
    fun `deleting a rule keeps its entries and records nothing more`(): Unit = runBlocking {
        val id = db.insertRule("2026-09-15")
        repo.runCatchUp()
        val before = entries()
        assertEquals(3, before.size)

        repo.delete(id)

        assertEquals(emptyList<Any>(), db.recurringDao().getAll())
        today = "2027-03-01"
        assertEquals(CatchUpReport(), repo.runCatchUp())
        assertEquals(before, entries())
    }

    // M23-10
    @Test
    fun `catching up after a restore records the missing period once`(): Unit = runBlocking {
        val backups = BackupRepository(db, context.contentResolver, clock = { 1L })
        db.insertRule("2026-10-15")
        today = "2026-10-20"
        repo.runCatchUp()
        val backup = backups.snapshot()
        today = "2026-12-08"
        repo.runCatchUp()
        assertEquals(listOf("2026-10-15", "2026-11-15"), db.entryDays())

        assertEquals(RestoreResult.Ok, backups.restore(backup))
        assertEquals(1, repo.runCatchUp().generated)

        assertEquals(listOf("2026-10-15", "2026-11-15"), db.entryDays())
        assertEquals(backup.entries.map { it.id }, listOf(entries().first().id))
        assertEquals(0, repo.runCatchUp().generated)
        assertEquals(2, db.entryDao().count())
    }
}
