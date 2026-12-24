package app.tally.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerColor
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerTones
import app.tally.ui.theme.TallyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 账本主色：绿色和原来的主题一模一样；换成别的颜色时只动主色几项，字照样看得清。 */
@RunWith(AndroidJUnit4::class)
class LedgerThemeTest {
    @get:Rule
    val compose = createComposeRule()

    private data class Read(val scheme: ColorScheme, val card: Color)

    /** 一次画出：不带参数的主题，加上每种账本颜色的主题。 */
    private fun readAll(): Pair<Read, List<Read>> {
        var plain: Read? = null
        val accents = arrayOfNulls<Read>(LedgerPalette.colors.size)
        compose.setContent {
            Column {
                TallyTheme { plain = Read(MaterialTheme.colorScheme, CardDefaults.cardColors().containerColor) }
                LedgerPalette.colors.forEachIndexed { i, c ->
                    TallyTheme(accent = c) { accents[i] = Read(MaterialTheme.colorScheme, CardDefaults.cardColors().containerColor) }
                }
            }
        }
        compose.waitForIdle()
        return requireNotNull(plain) to accents.map { requireNotNull(it) }
    }

    private fun hex(c: Color) = "#%08X".format(c.toArgb())
    private fun hex(v: Long) = "#%08X".format(v.toInt())

    private fun roles(s: ColorScheme) = listOf(
        "primary" to s.primary, "onPrimary" to s.onPrimary, "primaryContainer" to s.primaryContainer,
        "onPrimaryContainer" to s.onPrimaryContainer, "inversePrimary" to s.inversePrimary, "secondary" to s.secondary,
        "onSecondary" to s.onSecondary, "secondaryContainer" to s.secondaryContainer,
        "onSecondaryContainer" to s.onSecondaryContainer, "tertiary" to s.tertiary, "onTertiary" to s.onTertiary,
        "tertiaryContainer" to s.tertiaryContainer, "onTertiaryContainer" to s.onTertiaryContainer,
        "background" to s.background, "onBackground" to s.onBackground, "surface" to s.surface, "onSurface" to s.onSurface,
        "surfaceVariant" to s.surfaceVariant, "onSurfaceVariant" to s.onSurfaceVariant,
        "inverseSurface" to s.inverseSurface, "inverseOnSurface" to s.inverseOnSurface, "error" to s.error,
        "onError" to s.onError, "errorContainer" to s.errorContainer, "onErrorContainer" to s.onErrorContainer,
        "outline" to s.outline, "outlineVariant" to s.outlineVariant, "surfaceBright" to s.surfaceBright,
        "surfaceDim" to s.surfaceDim, "surfaceContainer" to s.surfaceContainer,
        "surfaceContainerHigh" to s.surfaceContainerHigh, "surfaceContainerHighest" to s.surfaceContainerHighest,
        "surfaceContainerLow" to s.surfaceContainerLow, "surfaceContainerLowest" to s.surfaceContainerLowest,
        "surfaceTint" to s.surfaceTint,
    ).map { (n, c) -> n to hex(c) }

    /** 跟着账本颜色变的几项；其余都必须和绿色主题一样。 */
    private val accentRoles = setOf("primary", "onPrimary", "primaryContainer", "onPrimaryContainer", "inversePrimary")

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    private fun assertGreenIsOldTheme() {
        val (plain, accents) = readAll()
        assertEquals(LedgerPalette.colors[0].key, "green")
        assertEquals(roles(plain.scheme), roles(accents[0].scheme))
        assertEquals(hex(plain.card), hex(accents[0].card))
    }

    private fun assertEveryAccent(tones: (LedgerColor) -> LedgerTones) {
        val (plain, accents) = readAll()
        val green = roles(plain.scheme).filter { it.first !in accentRoles }
        val problems = mutableListOf<String>()
        LedgerPalette.colors.zip(accents).forEach { (color, r) ->
            val s = r.scheme
            val t = tones(color)
            val expected = listOf(
                "primary" to hex(t.primary), "onPrimary" to hex(t.onPrimary),
                "primaryContainer" to hex(t.primaryContainer), "onPrimaryContainer" to hex(t.onPrimaryContainer),
            )
            val actual = listOf(
                "primary" to hex(s.primary), "onPrimary" to hex(s.onPrimary),
                "primaryContainer" to hex(s.primaryContainer), "onPrimaryContainer" to hex(s.onPrimaryContainer),
            )
            if (expected != actual) problems += "${color.key}: 主色应为 $expected，实际 $actual"
            val others = roles(s).filter { it.first !in accentRoles }
            if (others != green) problems += "${color.key}: 非主色项变了 ${others.zip(green).filter { it.first != it.second }}"
            val pairs = listOf(
                "onPrimary/primary" to contrast(s.onPrimary, s.primary),
                "primary/card" to contrast(s.primary, r.card),
                "primary/background" to contrast(s.primary, s.background),
                "onPrimaryContainer/primaryContainer" to contrast(s.onPrimaryContainer, s.primaryContainer),
            )
            pairs.filter { it.second < 4.5f }.forEach { problems += "${color.key}: ${it.first} 对比度 ${it.second}" }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun `M6-7_01 green accent is identical to the no-argument theme, role by role (light)`() = assertGreenIsOldTheme()

    @Test
    @Config(qualifiers = "night")
    fun `M6-7_01 green accent is identical to the no-argument theme, role by role (night)`() = assertGreenIsOldTheme()

    @Test
    fun `M6-7_02 every accent is applied and stays readable, other roles do not move (light)`() =
        assertEveryAccent { it.light }

    @Test
    @Config(qualifiers = "night")
    fun `M6-7_02 every accent is applied and stays readable, other roles do not move (night)`() =
        assertEveryAccent { it.dark }
}
