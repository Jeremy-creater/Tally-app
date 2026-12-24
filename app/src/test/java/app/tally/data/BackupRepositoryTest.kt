package app.tally.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.BackupCodec
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.backup.BackupEntry
import app.tally.core.backup.BackupEntryTag
import app.tally.core.backup.BackupIssue
import app.tally.core.backup.BackupSnapshot
import app.tally.core.backup.BackupTag
import app.tally.core.backup.RowKind
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.core.money.MoneyResult
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * 整库备份和恢复（真实的内存数据库）：恢复后和备份时一模一样（id 不变，设置是替换不是合并）；
 * 恢复两次和一次一样；坏备份一行都不写；应用锁的设置既不导出也不导入。
 */
@RunWith(AndroidJUnit4::class)
class BackupRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val now = 1_796_097_600_000L
    private val resolver: ContentResolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val db = inMemoryDb()
    private val repo = BackupRepository(db, resolver, clock = { now })
    private val settings = SettingsRepository(db)
    private val other = inMemoryDb()

    @After
    fun close() {
        db.close()
        other.close()
    }

    private val fakeHash = "pbkdf2-sha256\$120000\$AAAAAAAAAAAAAAAAAAAAAA==\$BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="

    private fun BackupSnapshot.timeless() = copy(createdAt = 0)

    /** A：F-DEC + 一笔美元账 + 汇率 + 自定义分类 外卖。 */
    private suspend fun seedA() {
        UiFixture.seedFDec(db)
        settings.setRate(Currency.USD, 7_123_400)
        settings.setRate(Currency.USDT, 7_200_000)
        val takeout = (CategoryRepository(db).add(EntryType.EXPENSE, db.category("餐饮").id, "外卖") as CategoryResult.Ok).id
        EntryRepository(db, clock = { now }).add(
            ValidEntry(EntryType.EXPENSE, 7480, Currency.USD, 1050, 7_123_400, takeout, UiFixture.at(2026, 12, 5, 20, 15), "Apple, \"Store\"", setOf("日本")),
        )
    }

    private suspend fun counts(d: TallyDatabase) = listOf(d.entryDao().count(), d.categoryDao().count(), d.tagDao().count(), d.tagDao().entryTagCount())

    // W9-06
    @Test
    fun `snapshot holds every table, excludes lock keys and stamps the clock`(): Unit = runBlocking {
        seedA()
        db.settingDao().put("lock.pinHash", fakeHash)
        db.settingDao().put("lock.enabled", "true")
        val s = repo.snapshot()
        assertEquals(now, s.createdAt)
        assertEquals("tally-backup", s.magic)
        assertEquals(5, s.formatVersion)
        assertEquals("7123400", s.settings["rate.USD"])
        assertTrue(s.settings.keys.none { it.startsWith("lock.") })
        assertEquals(11, s.entries.size)
        assertEquals(db.categoryDao().count(), s.categories.size)
        assertEquals(setOf("旅行", "日本"), s.tags.map { it.name }.toSet())
        assertEquals(db.tagDao().entryTagCount(), s.entryTags.size)
        val usd = s.entries.single { it.currency == Currency.USD }
        assertEquals(BackupEntry(usd.id, EntryType.EXPENSE, 7480, Currency.USD, 1050, 7_123_400, db.category("外卖").id, UiFixture.at(2026, 12, 5, 20, 15), "Apple, \"Store\"", now), usd)
        assertTrue(s.categories.single { it.name == "娱乐" }.hidden)
    }

    // W9-07
    @Test
    fun `restore after edits brings back exactly the snapshot with the same ids`(): Unit = runBlocking {
        seedA()
        val s = repo.snapshot()

        EntryRepository(db, clock = { now }).add(ValidEntry(EntryType.EXPENSE, 100, Currency.CNY, 100, 1_000_000, db.category("三餐").id, now, "多出来的", emptySet()))
        CategoryRepository(db).rename(db.category("餐饮").id, "吃饭")
        TagRepository(db).delete(db.tagDao().findByName("日本")!!.id)
        settings.setRate(Currency.USD, 7_500_000)
        CategoryRepository(db).add(EntryType.EXPENSE, null, "宠物")
        assertFalse(repo.snapshot().timeless() == s.timeless())

        assertEquals(RestoreResult.Ok, repo.restore(s))
        val after = repo.snapshot()
        assertEquals(s.timeless(), after.timeless())
        assertEquals(s.entries.map { it.id }, after.entries.map { it.id })
        assertEquals("餐饮", db.categoryDao().getById(db.category("三餐").parentId!!)!!.name)
        assertTrue(db.categoryDao().findByName("宠物").isEmpty())
        assertEquals(2, EntryRepository(db).getById(5)!!.entry.tags.size)
    }

    // W9-07b
    @Test
    fun `restore replaces non-lock settings instead of merging them`(): Unit = runBlocking {
        val salary = db.category("工资").id
        val side = db.category("副业").id
        settings.setRate(Currency.USD, 7_100_000)
        settings.setLastUsedCategory(EntryType.INCOME, salary)
        val s = repo.snapshot()

        settings.setRate(Currency.USDT, 7_200_000)
        EntryRepository(db, clock = { now }).add(ValidEntry(EntryType.INCOME, 5000, Currency.CNY, 5000, 1_000_000, side, now, "", emptySet()))
        assertEquals(side, settings.lastUsedCategory(EntryType.INCOME))

        assertEquals(RestoreResult.Ok, repo.restore(s))
        assertNull(db.settingDao().get("rate.USDT"))
        val rates = settings.rateTable()
        assertEquals(MoneyResult.Ok(7_100_000), rates.rate(Currency.USDT))
        assertEquals(MoneyResult.Ok(7_100_000), rates.rate(Currency.USD))
        assertEquals(salary, settings.lastUsedCategory(EntryType.INCOME))
        assertEquals(0, db.entryDao().count())
    }

    // W9-08
    @Test
    fun `restore keeps the lock settings of this phone`(): Unit = runBlocking {
        seedA()
        val s = repo.snapshot()
        db.settingDao().put("lock.enabled", "true")
        db.settingDao().put("lock.pinHash", fakeHash)
        assertEquals(RestoreResult.Ok, repo.restore(s))
        assertEquals("true", db.settingDao().get("lock.enabled"))
        assertEquals(fakeHash, db.settingDao().get("lock.pinHash"))
    }

    // W9-08b
    @Test
    fun `lock keys inside a backup file are ignored`(): Unit = runBlocking {
        seedA()
        db.settingDao().put("lock.enabled", "true")
        db.settingDao().put("lock.pinHash", fakeHash)
        val base = repo.snapshot()
        val planted = base.copy(settings = base.settings + mapOf("lock.enabled" to "false", "lock.pinHash" to "X"))
        assertEquals(RestoreResult.Ok, repo.restore(planted))
        assertEquals("true", db.settingDao().get("lock.enabled"))
        assertEquals(fakeHash, db.settingDao().get("lock.pinHash"))
        assertEquals(base.timeless(), repo.snapshot().timeless())
    }

    // W9-09
    @Test
    fun `restore of an inconsistent backup is refused and changes nothing`(): Unit = runBlocking {
        seedA()
        val before = repo.snapshot()
        val target = before.entries[3]
        val bad = before.copy(entries = before.entries.map { if (it.id == target.id) it.copy(categoryId = 999_999) else it })
        assertEquals(RestoreResult.Invalid(BackupIssue.DanglingCategory(target.id)), repo.restore(bad))
        assertEquals(before, repo.snapshot())
    }

    // W9-09b
    @Test
    fun `duplicate or dangling rows are refused with a typed error and the database is untouched`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val before = repo.snapshot()
        val tag = before.tags.first()
        val pair = before.entryTags.first()
        val cases = listOf(
            before.copy(entryTags = before.entryTags + BackupEntryTag(999_999, tag.id)) to BackupIssue.DanglingEntry(999_999),
            before.copy(entries = before.entries + before.entries[0].copy(note = "同 id")) to BackupIssue.DuplicateId(RowKind.ENTRY, before.entries[0].id),
            before.copy(tags = before.tags + BackupTag(tag.id, "别的")) to BackupIssue.DuplicateId(RowKind.TAG, tag.id),
            before.copy(entryTags = before.entryTags + pair) to BackupIssue.DuplicateEntryTag(pair.entryId, pair.tagId),
        )
        for ((bad, issue) in cases) {
            assertEquals(RestoreResult.Invalid(issue), repo.restore(bad))
            assertEquals(before, repo.snapshot())
        }
    }

    // W9-10
    @Test
    fun `restoring twice equals restoring once`(): Unit = runBlocking {
        seedA()
        val s = repo.snapshot()
        CategoryRepository(db).add(EntryType.INCOME, null, "红包")
        assertEquals(RestoreResult.Ok, repo.restore(s))
        val once = repo.snapshot()
        val onceCounts = counts(db)
        assertEquals(RestoreResult.Ok, repo.restore(s))
        assertEquals(once, repo.snapshot())
        assertEquals(onceCounts, counts(db))
        assertEquals(listOf(11, s.categories.size, 2, 4), onceCounts)
    }

    // W9-11
    @Test
    fun `new rows after a restore get ids above the restored maximum`(): Unit = runBlocking {
        seedA()
        val s = repo.snapshot()
        // Restore into a fresh database (like a reinstalled app) that has never seen these ids.
        val fresh = BackupRepository(other, resolver, clock = { now })
        assertEquals(RestoreResult.Ok, fresh.restore(s))
        assertEquals(s.timeless(), fresh.snapshot().timeless())

        val newEntry = EntryRepository(other, clock = { now }).add(ValidEntry(EntryType.EXPENSE, 100, Currency.CNY, 100, 1_000_000, other.category("三餐").id, now, "", setOf("新标签")))
        assertTrue("$newEntry", newEntry > s.entries.maxOf { it.id })
        val newCat = (CategoryRepository(other).add(EntryType.INCOME, null, "红包") as CategoryResult.Ok).id
        assertTrue("$newCat", newCat > s.categories.maxOf { it.id })
        assertTrue(other.tagDao().findByName("新标签")!!.id > s.tags.maxOf { it.id })

        // Same check when the target previously held more rows than the backup.
        repeat(30) { EntryRepository(db, clock = { now }).add(ValidEntry(EntryType.EXPENSE, 1, Currency.CNY, 1, 1_000_000, db.category("三餐").id, now, "", emptySet())) }
        assertEquals(RestoreResult.Ok, repo.restore(s))
        val again = EntryRepository(db, clock = { now }).add(ValidEntry(EntryType.EXPENSE, 1, Currency.CNY, 1, 1_000_000, db.category("三餐").id, now, "", emptySet()))
        assertTrue("$again", again > s.entries.maxOf { it.id })
        assertEquals(12, db.entryDao().count())
    }

    @Test
    fun `backup file written over a longer file decodes back to the snapshot`(): Unit = runBlocking {
        seedA()
        db.settingDao().put("lock.pinHash", fakeHash)
        val file = tmp.newFile("tally-backup-2026-12-08.json")
        file.writeBytes(ByteArray(300_000) { 'X'.code.toByte() })
        repo.writeTo(Uri.fromFile(file))
        val text = file.readText(Charsets.UTF_8)
        assertFalse(text.contains("lock."))
        assertFalse(text.contains(fakeHash))
        assertEquals(BackupDecodeResult.Ok(repo.snapshot()), BackupCodec.decode(text))
        assertEquals(BackupDecodeResult.Ok(repo.snapshot()), repo.readFrom(Uri.fromFile(file)))
    }

    @Test
    fun `reading a file that is not a backup gives the typed reason`(): Unit = runBlocking {
        val file = tmp.newFile("notes.json")
        file.writeText("""{"hello":"world"}""")
        assertEquals(BackupDecodeResult.NotTallyBackup, repo.readFrom(Uri.fromFile(file)))
        file.writeText("日期,金额\r\n")
        assertEquals(BackupDecodeResult.Corrupt, repo.readFrom(Uri.fromFile(file)))
    }
}
