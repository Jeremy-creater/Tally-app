package app.tally.core.stats

import app.tally.core.entry.EntryType
import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteSearchTest {
    private fun n(id: Long, note: String, at: Long) = StatEntry(id, EntryType.EXPENSE, 100, FDec.id("三餐"), at, note)

    private val a = n(1, "Starbucks 拿铁", 3)
    private val b = n(2, "星巴克", 2)
    private val c = n(3, "starbucks", 1)
    private val d = n(4, "", 4) // 没写备注
    private val all = listOf(d, c, b, a)

    // W5-18
    @Test
    fun `case-insensitive substring, newest first`() {
        assertEquals(listOf(a, c), NoteSearch.search(all, "STAR"))
        assertEquals(listOf(a), NoteSearch.search(all, "拿铁"))
        assertEquals(listOf(a, c), NoteSearch.search(all, "BUCK"))
        assertEquals(emptyList<StatEntry>(), NoteSearch.search(all, "  "))
        assertEquals(emptyList<StatEntry>(), NoteSearch.search(all, ""))
        assertEquals(emptyList<StatEntry>(), NoteSearch.search(all, "xyz"))
    }

    private val chars = "aAbBcC 星巴克".map { Codepoint(it.code) }
    private val text = Arb.string(0..8, Arb.element(chars))
    private val asciiQuery = Arb.string(1..3, Arb.element("aAbBc ".map { Codepoint(it.code) })).filter { it.isNotBlank() }

    // W5-19
    @Test
    fun `longer queries narrow the result and case never matters`(): Unit = runBlocking {
        val notes = Arb.list(text, 0..25).map { ns -> ns.mapIndexed { i, s -> n(i + 1L, s, (i * 7L) % 11) } }
        checkAll(notes, asciiQuery, text) { es, q, x ->
            val hits = NoteSearch.search(es, q)
            assertTrue(NoteSearch.search(es, q + x).all { it in hits })
            assertEquals(es.filter { it.note.contains(q, ignoreCase = true) }.map { it.id }.sorted(), hits.map { it.id }.sorted())
            assertEquals(hits, NoteSearch.search(es, q.uppercase()))
            assertEquals(NoteSearch.search(es, q.uppercase()), NoteSearch.search(es, q.lowercase()))
            assertEquals(hits.sortedWith(compareByDescending<StatEntry> { it.occurredAt }.thenByDescending { it.id }), hits)
        }
    }
}
