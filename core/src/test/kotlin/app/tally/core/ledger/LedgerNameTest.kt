package app.tally.core.ledger

import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerNameTest {
    private fun ok(s: String) = LedgerNameResult.Ok(s)
    private fun cp(s: String) = s.codePointCount(0, s.length)

    @Test
    fun `M6-1_03 typical names are accepted trimmed`() {
        assertEquals(ok("旅行账本"), LedgerName.validate("  旅行账本  ", mapOf(1L to "生活账本"), null))
    }

    @Test
    fun `M6-1_04 length boundary 12 vs 13, counted in code points`() {
        val none = emptyMap<Long, String>()
        val twelve = "一二三四五六七八九十甲乙"
        val cases = listOf(
            twelve to ok(twelve),
            (twelve + "丙") to LedgerNameResult.TooLong,
            "家" to ok("家"),
            "🐷".repeat(12) to ok("🐷".repeat(12)),
            "🐷".repeat(13) to LedgerNameResult.TooLong,
            " $twelve " to ok(twelve),
        )
        for ((input, expected) in cases) {
            assertEquals("input '$input'", expected, LedgerName.validate(input, none, null))
        }
    }

    @Test
    fun `M6-1_05 blank names are rejected, including full-width spaces and tabs`() {
        for (input in listOf("", "   ", "　　", "\t\n")) {
            assertEquals("input '$input'", LedgerNameResult.Blank, LedgerName.validate(input, emptyMap(), null))
        }
    }

    @Test
    fun `M6-1_06 duplicates ignore case and surrounding spaces, and only count other ledgers`() {
        val others = mapOf(1L to "生活账本", 2L to "Travel")
        val cases = listOf(
            Triple("生活账本", null, LedgerNameResult.Duplicate),
            Triple(" 生活账本 ", null, LedgerNameResult.Duplicate),
            Triple("TRAVEL", null, LedgerNameResult.Duplicate),
            Triple("TRAVEL", 2L, ok("TRAVEL")),
            Triple("travel ", 1L, LedgerNameResult.Duplicate),
            Triple("Travel2", null, ok("Travel2")),
        )
        for ((input, self, expected) in cases) {
            assertEquals("input '$input' self=$self", expected, LedgerName.validate(input, others, self))
        }
    }

    @Test
    fun `M6-1_06 without a self id every ledger counts as another`() {
        assertEquals(LedgerNameResult.Duplicate, LedgerName.validate("travel", mapOf(2L to "Travel")))
        assertEquals(ok("家"), LedgerName.validate("家", mapOf(2L to "Travel")))
    }

    @Test
    fun `M6-1_07 validation laws over generated names`(): Unit = runBlocking {
        val chars = listOf("a", "A", "Z", "z", "1", "旅", "行", "家", "🐷", " ", "\t", "　")
        val nameArb = Arb.string(0..20, Arb.element(chars.map { Codepoint(it.codePointAt(0)) }))
        val arb = Arb.bind(nameArb, Arb.list(nameArb, 0..4), Arb.int(0..5)) { raw, candidates, selfPick ->
            // 已有账本的名字都是合法的：去空白、非空、不超长、互不重名
            val valid = mutableListOf<String>()
            for (c in candidates) {
                val t = c.trim()
                if (t.isNotEmpty() && cp(t) <= 12 && valid.none { it.equals(t, ignoreCase = true) }) valid += t
            }
            val others = valid.mapIndexed { i, n -> (i + 1L) to n }.toMap()
            val self = if (selfPick == 0 || selfPick > others.size) null else selfPick.toLong()
            Triple(raw, others, self)
        }
        checkAll(arb) { (raw, others, self) ->
            val r = LedgerName.validate(raw, others, self)
            val t = raw.trim()
            val clash = others.any { (id, n) -> id != self && n.equals(t, ignoreCase = true) }
            val expectedKind = when {
                raw.isBlank() -> LedgerNameResult.Blank
                cp(t) > 12 -> LedgerNameResult.TooLong
                clash -> LedgerNameResult.Duplicate
                else -> ok(t)
            }
            assertEquals("raw '$raw' others=$others self=$self", expectedKind, r)
            if (r is LedgerNameResult.Ok) {
                val n = r.name
                assertEquals(r, LedgerName.validate(n, others, self))
                assertEquals(t, n)
                assertTrue(cp(n) in 1..12)
                assertTrue(others.none { (id, o) -> id != self && o.equals(n, ignoreCase = true) })
            }
        }
    }
}
