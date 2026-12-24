package app.tally.data

import android.database.SQLException
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** M27-10～12：清空账目后，已经过去的周期账不会再补出来；周期账和预算保留。 */
@RunWith(AndroidJUnit4::class)
class RecurringWipeTest {
    private val db = inMemoryDb()
    private var today = "2026-12-08"
    private val repo = RecurringRepository(db, { clockAt(today) }, UiFixture.zone)
    private val wipe = WipeRepository(db, { clockAt(today) }, UiFixture.zone)

    @After
    fun close() = db.close()

    // M27-10
    @Test
    fun `wiped periods stay gone and the next ones are recorded as usual`(): Unit = runBlocking {
        db.insertRule("2026-11-08", note = "八号")
        repo.runCatchUp()
        assertEquals(listOf("2026-11-08", "2026-12-08"), db.entryDays())
        db.insertRule("2026-11-15", note = "十五号")
        db.insertRule("2025-11-01", Frequency.YEARLY, cents = 100, currency = Currency.USD, note = "缺汇率")
        BudgetRepository(db).setTotal(500_000)
        BudgetRepository(db).setCategory(db.category("餐饮").id, 100_000)

        wipe.clearEntries()

        assertEquals(0, db.entryDao().count())
        repo.runCatchUp()
        SettingsRepository(db).setRate(Currency.USD, 7_000_000)
        repo.runCatchUp()
        assertEquals(emptyList<String>(), db.entryDays())
        assertEquals(3, db.recurringDao().getAll().size)
        assertEquals(Budgets(500_000, mapOf(db.category("餐饮").id to 100_000L)), BudgetRepository(db).get())

        today = "2026-12-15"
        repo.runCatchUp()
        assertEquals(listOf("2026-12-15"), db.entryDays())
        today = "2027-01-08"
        repo.runCatchUp()
        assertEquals(listOf("2026-12-15", "2027-01-08"), db.entryDays())
    }

    // M27-11
    @Test
    fun `a period due today but not yet recorded still comes once, and no cursor is lowered`(): Unit = runBlocking {
        db.insertRule("2026-11-08", handled = "2026-11-08", note = "今天")
        val ahead = db.insertRule("2026-11-20", handled = "2026-12-20", note = "靠后")

        wipe.clearEntries()
        repo.runCatchUp()
        repo.runCatchUp()

        assertEquals(listOf("2026-12-08"), db.entryDays())
        assertEquals(epochDay("2026-12-20"), db.rule(ahead).handledThroughDay)
    }

    // M27-12
    @Test
    fun `if the rules cannot be updated, the wipe deletes nothing`(): Unit = runBlocking {
        val id = db.insertRule("2026-09-15", handled = "2026-10-15")
        db.entryDao().insert(cnyEntry(db.category("三餐").id))
        val rule = db.rule(id)
        db.sql("CREATE TRIGGER boom BEFORE UPDATE ON recurring_rule BEGIN SELECT RAISE(ABORT, 'boom'); END")

        val failure = runCatching { wipe.clearEntries() }.exceptionOrNull()

        assertTrue("expected the wipe to fail, got $failure", failure is SQLException)
        assertEquals(1, db.entryDao().count())
        assertEquals(rule, db.rule(id))
    }
}
