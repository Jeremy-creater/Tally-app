package app.tally.core.stats

import app.tally.core.entry.EntryType
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TagSummaryTest {
    private val tags = listOf("旅行", "日本", "学习", "家")

    // W5-16
    @Test
    fun `an entry with two tags counts under both`() {
        with(FDec) {
            assertEquals(TagSummary(4549, 0, listOf(E5, E3)), TagSummary.of(entries, "旅行"))
            assertEquals(TagSummary(1999, 0, listOf(E5)), TagSummary.of(entries, "日本"))
            assertEquals(TagSummary(0, 0, emptyList()), TagSummary.of(entries, "学习"))
        }
    }

    @Test
    fun `income and expense are summed separately`() {
        val a = StatEntry(1, EntryType.INCOME, 500, FDec.id("工资"), 10, tags = setOf("家"))
        val b = StatEntry(2, EntryType.EXPENSE, 70, FDec.id("三餐"), 20, tags = setOf("家"))
        assertEquals(TagSummary(70, 500, listOf(b, a)), TagSummary.of(listOf(a, b), "家"))
    }

    // W5-17
    @Test
    fun `adding a tag to one entry raises only that tag's total by its amount`(): Unit = runBlocking {
        val cases = Gen.entries(FDec.categories.map { it.id }, size = 1..40, tags = tags).flatMap { es ->
            Arb.int(es.indices).flatMap { i -> Arb.element(tags).map { t -> Triple(es, i, t) } }
        }.filter { (es, i, t) -> t !in es[i].tags }
        checkAll(cases) { (es, i, t) ->
            val e = es[i]
            val after = es.toMutableList().also { it[i] = e.copy(tags = e.tags + t) }
            for (tag in tags) {
                val before = TagSummary.of(es, tag)
                val now = TagSummary.of(after, tag)
                val dExp = if (tag == t && e.type == EntryType.EXPENSE) e.cnyCents else 0
                val dInc = if (tag == t && e.type == EntryType.INCOME) e.cnyCents else 0
                assertEquals(before.expenseCents + dExp, now.expenseCents)
                assertEquals(before.incomeCents + dInc, now.incomeCents)
                assertEquals(before.entries.size + if (tag == t) 1 else 0, now.entries.size)
            }
        }
    }
}
