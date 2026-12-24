package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.tag.TagRenameResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** FX-5（F4-2）：标签管理里新增标签。 */
@RunWith(AndroidJUnit4::class)
class TagAddRepositoryTest {
    private val db = inMemoryDb()
    private val repo = TagRepository(db)

    @After
    fun close() = db.close()

    private fun names() = runBlocking { repo.all() }.map { it.name }

    @Test
    fun `a new tag is stored with its name tidied up`() = runBlocking {
        assertEquals(TagRenameResult.Ok("日本 旅行"), repo.add("  日本　\t旅行 "))
        assertEquals(listOf("日本 旅行"), names())
    }

    @Test
    fun `a duplicate after tidying is refused and nothing changes`() = runBlocking {
        repo.add("旅行")
        val before = repo.all()
        assertEquals(TagRenameResult.Duplicate, repo.add(" 旅行 "))
        assertEquals(before, repo.all())
        assertEquals(listOf("旅行"), names())
    }

    @Test
    fun `a blank name is refused`() = runBlocking {
        assertEquals(TagRenameResult.Blank, repo.add(" 　 "))
        assertEquals(emptyList<String>(), names())
    }
}
