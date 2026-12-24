package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 按整理后的名字找标签，没有才新建。 */
@RunWith(AndroidJUnit4::class)
class TagRepositoryTest {
    private val db = inMemoryDb()
    private val tags = TagRepository(db)

    @After
    fun close() = db.close()

    // W4-19
    @Test
    fun `getOrCreate is idempotent by normalised name`(): Unit = runBlocking {
        val a = tags.getOrCreate(" 旅行 ")
        val b = tags.getOrCreate("旅行")
        val c = tags.getOrCreate("旅行　")
        assertTrue(a is TagIdResult.Ok)
        assertEquals(a, b)
        assertEquals(a, c)
        assertEquals(1, db.tagDao().count())
        assertEquals("旅行", db.tagDao().findByName("旅行")!!.name)
        assertEquals((a as TagIdResult.Ok).id, db.tagDao().findByName("旅行")!!.id)

        assertEquals(TagIdResult.Blank, tags.getOrCreate("  "))
        assertEquals(1, db.tagDao().count())
    }

    @Test
    fun `different names get different tags`(): Unit = runBlocking {
        val a = tags.getOrCreate("日本  旅行")
        val b = tags.getOrCreate("日本旅行")
        assertTrue(a != b)
        assertEquals(2, db.tagDao().count())
        assertEquals(a, tags.getOrCreate("日本 旅行"))
    }
}
