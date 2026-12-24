package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.stats.MonthlySummary
import app.tally.core.tag.TagRenameResult
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/** 标签改名、删除：删标签只去掉标记，账和合计不变；改名整理名字、不许重名。 */
@RunWith(AndroidJUnit4::class)
class TagManageRepositoryTest {
    private val db = inMemoryDb()
    private val tags = TagRepository(db)
    private val entries = EntryRepository(db)
    private val dec = YearMonth.of(2026, 12)

    @After
    fun close() = db.close()

    private suspend fun tagsOfEntryWithCents(cents: Long): Set<String> =
        db.entryDao().getAll().single { it.cnyCents == cents }.let { e -> entries.getById(e.id)!!.entry.tags }

    private suspend fun tagId(name: String) = db.tagDao().findByName(name)!!.id

    // W7-15
    @Test
    fun `deleting a tag keeps every entry and the totals`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        assertEquals(listOf("旅行", "日本"), tags.all().map { it.name })
        tags.delete(tagId("旅行"))

        assertEquals(listOf("日本"), tags.all().map { it.name })
        assertEquals(setOf("日本"), tagsOfEntryWithCents(1999)) // E5
        assertEquals(emptySet<String>(), tagsOfEntryWithCents(2550)) // E3
        assertEquals(10, db.entryDao().count())
        assertEquals(MonthlySummary(514049, 1230001, 715952), StatsRepository(db).monthly(dec, UiFixture.zone))
        assertEquals(1, db.tagDao().entryTagCount())
    }

    // W7-16
    @Test
    fun `renaming onto an existing tag is refused, self-rename is a no-op, a fresh name sticks`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val japan = tagId("日本")
        val travel = tagId("旅行")

        assertEquals(TagRenameResult.Duplicate, tags.rename(japan, "旅行"))
        assertEquals("日本", db.tagDao().findByName("日本")!!.name)
        assertEquals(travel, tagId("旅行"))
        assertEquals(setOf("旅行", "日本"), tagsOfEntryWithCents(1999))

        assertEquals(TagRenameResult.Unchanged, tags.rename(japan, "日本"))
        assertEquals(japan, tagId("日本"))

        assertEquals(TagRenameResult.Ok("东京"), tags.rename(japan, "东京"))
        assertEquals(setOf("旅行", "东京"), tagsOfEntryWithCents(1999))
        assertEquals(japan, tagId("东京"))
        assertEquals(2, db.tagDao().count())

        assertEquals(TagRenameResult.Blank, tags.rename(japan, "  "))
        assertEquals(japan, tagId("东京"))
    }

    // W7-16b
    @Test
    fun `rename stores the normalised name so getOrCreate finds it`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val japan = tagId("日本")
        assertEquals(TagRenameResult.Ok("东京"), tags.rename(japan, "  东京　"))
        assertEquals("东京", db.tagDao().findByName("东京")!!.name)
        assertEquals(TagIdResult.Ok(japan), tags.getOrCreate("东京"))
        assertEquals(2, db.tagDao().count())
    }
}
