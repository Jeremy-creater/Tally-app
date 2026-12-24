package app.tally.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** FX-7 守卫：恢复写到一半数据库拒绝时（用触发器制造），已经做的清空和写入全部撤销。 */
@RunWith(AndroidJUnit4::class)
class RestoreRollbackTest {
    private val db = inMemoryDb()
    private val repo = BackupRepository(db, ApplicationProvider.getApplicationContext<Context>().contentResolver, clock = { 1L })

    @After
    fun close() = db.close()

    @Test
    fun `a failure at any later write step leaves every table as it was`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        SettingsRepository(db).setRate(Currency.USD, 7_000_000)
        val backup = repo.snapshot()
        // 现在的数据和备份不一样，撤销不干净就看得出来
        CategoryRepository(db).add(EntryType.EXPENSE, null, "宠物")
        SettingsRepository(db).setRate(Currency.USD, 7_500_000)
        db.entryDao().insert(cnyEntry(db.category("宠物").id, cents = 4321))
        val before = repo.snapshot()

        for (table in listOf("category", "tag", "entry", "entry_tag", "setting")) {
            val sql = db.openHelper.writableDatabase
            sql.execSQL("CREATE TRIGGER boom BEFORE INSERT ON `$table` BEGIN SELECT RAISE(ABORT, 'boom'); END")
            assertEquals(table, RestoreResult.Failed, repo.restore(backup))
            sql.execSQL("DROP TRIGGER boom")
            assertEquals(table, before, repo.snapshot())
        }
        // 触发器去掉后同一个备份能恢复，说明上面失败的确是触发器造成的
        assertEquals(RestoreResult.Ok, repo.restore(backup))
        assertEquals(backup, repo.snapshot())
    }
}
