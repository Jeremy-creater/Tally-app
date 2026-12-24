package app.tally.core.ledger

import io.kotest.property.Arb
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class LedgerPaletteTest {

    @Test
    fun `M6-2_01 palette has 8 colors with unique keys and the legacy green first`() {
        val colors = LedgerPalette.colors
        assertEquals(8, colors.size)
        assertEquals(8, colors.map { it.key }.toSet().size)
        val green = colors[0]
        assertEquals(0xFF277263, green.light.primary)
        assertEquals(0xFFFFFFFF, green.light.onPrimary)
        assertEquals(0xFFCDEDE3, green.light.primaryContainer)
        assertEquals(0xFF0B3B31, green.light.onPrimaryContainer)
        assertEquals(0xFF86D4C0, green.dark.primary)
        assertEquals(0xFF00382E, green.dark.onPrimary)
        assertEquals(0xFF1B5246, green.dark.primaryContainer)
        assertEquals(0xFFCDEDE3, green.dark.onPrimaryContainer)
    }

    @Test
    fun `M6-2_02 every color is readable in both modes`() {
        val failures = mutableListOf<String>()
        fun check(key: String, mode: String, pair: String, a: Long, b: Long) {
            val ratio = contrast(a, b)
            if (ratio < 4.5) failures += "$key/$mode/$pair=${"%.2f".format(ratio)}"
        }
        for (c in LedgerPalette.colors) {
            check(c.key, "light", "onPrimary/primary", c.light.onPrimary, c.light.primary)
            check(c.key, "light", "primary/background", c.light.primary, LIGHT_BACKGROUND)
            check(c.key, "light", "primary/card", c.light.primary, LIGHT_CARD)
            check(c.key, "dark", "onPrimary/primary", c.dark.onPrimary, c.dark.primary)
            check(c.key, "dark", "primary/background", c.dark.primary, DARK_BACKGROUND)
            check(c.key, "dark", "primary/card", c.dark.primary, DARK_CARD)
        }
        assertTrue("palette must not be empty", LedgerPalette.colors.isNotEmpty())
        assertEquals(emptyList<String>(), failures)
    }

    /** Added while implementing: container text must also be readable (the container is used for chips and the selected row). */
    @Test
    fun `M6-2_02b container text is readable in both modes`() {
        val failures = LedgerPalette.colors.flatMap { c ->
            listOf("light" to c.light, "dark" to c.dark).mapNotNull { (mode, t) ->
                val ratio = contrast(t.onPrimaryContainer, t.primaryContainer)
                if (ratio < 4.5) "${c.key}/$mode=${"%.2f".format(ratio)}" else null
            }
        }
        assertTrue(LedgerPalette.colors.isNotEmpty())
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun `M6-2_03 key lookup round-trips and unknown keys fall back to green`() {
        runBlocking {
        for (c in LedgerPalette.colors) {
            assertEquals(c, LedgerPalette.byKey(c.key))
        }
        val known = LedgerPalette.colors.map { it.key }.toSet()
        assertEquals(LedgerPalette.colors[0], LedgerPalette.byKey(""))
        checkAll(Arb.string(0..12).filter { it !in known }) { unknown ->
            assertEquals(LedgerPalette.colors[0], LedgerPalette.byKey(unknown))
        }
        }
    }

    private companion object {
        const val LIGHT_BACKGROUND = 0xFFF3F5F4
        const val LIGHT_CARD = 0xFFFFFFFF
        const val DARK_BACKGROUND = 0xFF101413
        const val DARK_CARD = 0xFF1D2321

        /** Test-local WCAG 2.x contrast, so a wrong production formula cannot pass itself. */
        fun contrast(a: Long, b: Long): Double {
            val la = luminance(a)
            val lb = luminance(b)
            return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
        }

        fun luminance(argb: Long): Double {
            fun channel(shift: Int): Double {
                val v = ((argb shr shift) and 0xFF).toDouble() / 255.0
                return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }
    }
}
