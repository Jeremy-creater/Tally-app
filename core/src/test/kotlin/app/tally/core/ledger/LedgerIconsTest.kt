package app.tally.core.ledger

import io.kotest.property.Arb
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerIconsTest {

    @Test
    fun `M6-2_04 known keys round-trip, unknown keys fall back`() {
        runBlocking {
        val all = LedgerIcons.all
        assertTrue("icon set must not be empty", all.isNotEmpty())
        assertTrue("fallback must be one of the icons", LedgerIcons.fallback in all)
        assertEquals(all.size, all.map { it.key }.toSet().size)
        assertTrue("every icon has a glyph", all.all { it.emoji.isNotBlank() })
        for (icon in all) {
            assertEquals(icon.key, LedgerIcons.of(icon.key).key)
            assertEquals(icon, LedgerIcons.of(icon.key))
        }
        assertEquals(LedgerIcons.fallback, LedgerIcons.of(""))
        val known = all.map { it.key }.toSet()
        checkAll(Arb.string(0..16).filter { it !in known }) { unknown ->
            assertEquals(LedgerIcons.fallback, LedgerIcons.of(unknown))
        }
        }
    }
}
