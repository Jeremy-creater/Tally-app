package app.tally.core.tag

import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagNameTest {
    private fun ok(s: String) = TagNameResult.Ok(s)

    // W4-11
    @Test
    fun `trims and collapses ASCII and full-width whitespace, rejects blank`() {
        assertEquals(ok("旅行"), TagName.normalize("  旅行  "))
        assertEquals(ok("日本 旅行"), TagName.normalize("日本  旅行"))
        assertEquals(ok("a b"), TagName.normalize("a\t\nb"))
        assertEquals(ok("日本 旅行"), TagName.normalize("日本　旅行"))
        assertEquals(TagNameResult.Blank, TagName.normalize(""))
        assertEquals(TagNameResult.Blank, TagName.normalize("  　 "))
    }

    // W4-12
    @Test
    fun `normalising is idempotent and leaves no stray whitespace`(): Unit = runBlocking {
        val chars = listOf('a', 'Z', '1', '旅', '行', '日', ' ', '\t', '\n', '　', ' ', '\r')
        val arb = Arb.string(0..20, Arb.element(chars.map { Codepoint(it.code) }))
        checkAll(arb) { s ->
            when (val r = TagName.normalize(s)) {
                TagNameResult.Blank -> assertTrue("Blank for non-blank '$s'", s.all { it.isWhitespace() })
                is TagNameResult.Ok -> {
                    val n = r.name
                    assertFalse("non-blank expected for '$s'", s.all { it.isWhitespace() })
                    assertEquals(r, TagName.normalize(n))
                    assertEquals(n, n.trim { it.isWhitespace() })
                    assertTrue("only single ASCII spaces in '$n'", n.filter { it.isWhitespace() }.all { it == ' ' })
                    assertFalse("run of spaces in '$n'", n.contains("  "))
                    assertEquals(s.filterNot { it.isWhitespace() }, n.filterNot { it == ' ' })
                }
            }
        }
    }
}
