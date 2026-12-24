package app.tally.core.tag

import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.pair
import io.kotest.property.arbitrary.set
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** 标签改名：整理名字、拒绝空白和重名，改成自己现在的名字什么也不做。 */
class TagRulesTest {
    private val existing = listOf("旅行", "日本")

    // W7-08
    @Test
    fun `rename rejects duplicates and blanks, self-rename is unchanged`() {
        assertEquals(TagRenameResult.Duplicate, TagRules.validateRename("日本", "旅行", existing))
        assertEquals(TagRenameResult.Duplicate, TagRules.validateRename("日本", " 旅行　", existing))
        assertEquals(TagRenameResult.Unchanged, TagRules.validateRename("旅行", " 旅行 ", existing))
        assertEquals(TagRenameResult.Unchanged, TagRules.validateRename("旅行", "旅行", existing))
        assertEquals(TagRenameResult.Ok("出差"), TagRules.validateRename("旅行", "出差", existing))
        assertEquals(TagRenameResult.Ok("日本 东京"), TagRules.validateRename("日本", " 日本　 东京 ", existing))
        assertEquals(TagRenameResult.Blank, TagRules.validateRename("旅行", "  ", existing))
        assertEquals(TagRenameResult.Blank, TagRules.validateRename("旅行", "", existing))
    }

    // W7-08 property
    @Test
    fun `applying accepted renames keeps tag names unique and normalised`(): Unit = runBlocking {
        val pieces = listOf("旅", "行", "日", "本", " ", "　")
        val raw = Arb.list(Arb.element(pieces), 0..4).map { it.joinToString("") }
        // Pool larger than the max set size: kotest's Arb.set gives up when asked for every element of the pool.
        val start = Arb.set(Arb.element("旅行", "日本", "出差", "家", "a b", "旅", "日本 旅行", "行"), 1..5)
        checkAll(start, Arb.list(Arb.pair(Arb.int(0..10), raw), 0..20)) { initial, renames ->
            var tags = initial.toList()
            for ((i, r) in renames) {
                val current = tags[i % tags.size]
                when (val res = TagRules.validateRename(current, r, tags)) {
                    is TagRenameResult.Ok -> {
                        tags = tags.map { if (it == current) res.name else it }
                        assertEquals(TagNameResult.Ok(res.name), TagName.normalize(res.name))
                    }
                    TagRenameResult.Unchanged -> assertEquals(TagNameResult.Ok(current), TagName.normalize(r))
                    TagRenameResult.Blank, TagRenameResult.Duplicate -> Unit
                }
                assertEquals("duplicate after renaming '$current' to '$r': $tags", tags.size, tags.toSet().size)
            }
        }
    }
}
