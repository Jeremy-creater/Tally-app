package app.tally.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.stats.MonthlySummary
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/**
 * 一键清空：只删账和账上的标签标记；分类、标签、汇率、上次用的分类、应用锁设置一行不动。清两次和清一次一样。
 */
@RunWith(AndroidJUnit4::class)
class WipeRepositoryTest {
    private val db = inMemoryDb()
    private val wipe = WipeRepository(db)

    @After
    fun close() = db.close()

    /** 除账以外的全部内容：分类、标签、所有设置行（含 `lock.*`）。 */
    private data class NonEntryState(
        val categories: List<Any>,
        val tags: List<Any>,
        val settings: List<Pair<String, String>>,
    )

    private fun settingRows(): List<Pair<String, String>> {
        val rows = mutableListOf<Pair<String, String>>()
        db.openHelper.readableDatabase.query("SELECT `key`, value FROM setting ORDER BY `key`").use { c ->
            while (c.moveToNext()) rows += c.getString(0) to c.getString(1)
        }
        return rows
    }

    private suspend fun nonEntryState() = NonEntryState(
        categories = db.categoryDao().getAll(),
        tags = db.tagDao().getAll(),
        settings = settingRows(),
    )

    private suspend fun seedEverything() {
        UiFixture.seedFDec(db)
        TagRepository(db).getOrCreate("没用过的标签")
        val settings = SettingsRepository(db)
        settings.setRate(Currency.USD, 7_123_400)
        settings.setRate(Currency.USDT, 7_100_000)
        settings.setLastUsedCategory(EntryType.EXPENSE, db.category("三餐").id)
        settings.setLastUsedCategory(EntryType.INCOME, db.category("工资").id)
        // 应用锁还没做（下一个工作项），这里直接写两行 lock.* 设置，代表“锁已打开”。
        db.settingDao().put("lock.enabled", "true")
        db.settingDao().put("lock.pinHash", "pbkdf2-sha256\$120000\$c2FsdA==\$aGFzaA==")
    }

    @Test
    fun `W10-06 wipe removes every entry and tag mark and nothing else`() = runBlocking<Unit> {
        seedEverything()
        assertEquals(10, db.entryDao().count())
        assertTrue(db.backupDao().entryTags().isNotEmpty())
        val before = nonEntryState()
        assertTrue(before.settings.any { it.first == "lock.enabled" })

        wipe.clearEntries()

        assertEquals(0, db.entryDao().count())
        assertEquals(emptyList<Any>(), db.backupDao().entryTags())
        assertEquals(before, nonEntryState())
        assertEquals(db.category("三餐").id, SettingsRepository(db).lastUsedCategory(EntryType.EXPENSE))
        assertEquals(MonthlySummary(0, 0, 0), StatsRepository(db).monthly(YearMonth.of(2026, 12), UiFixture.zone))
    }

    @Test
    fun `W10-07 wiping twice leaves the same state as wiping once, without error`() = runBlocking<Unit> {
        seedEverything()
        val backup = BackupRepository(db, ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, clock = { 0 })

        wipe.clearEntries()
        val once = backup.snapshot() to nonEntryState()
        wipe.clearEntries()
        val twice = backup.snapshot() to nonEntryState()

        assertEquals(once, twice)
        assertEquals(0, db.entryDao().count())
    }

    @Test
    fun `W10-08 a category that had entries can be deleted after the wipe`() = runBlocking<Unit> {
        UiFixture.seedFDec(db)
        val categories = CategoryRepository(db)
        val meals = db.category("三餐").id
        assertEquals(CategoryResult.InUse, categories.delete(meals))

        wipe.clearEntries()

        assertEquals(CategoryResult.Ok(meals), categories.delete(meals))
        assertTrue(db.categoryDao().findByName("三餐").isEmpty())
    }
}
