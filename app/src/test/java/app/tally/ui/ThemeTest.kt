package app.tally.ui

import android.content.Context
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.R
import app.tally.ui.theme.AmountColors
import app.tally.ui.theme.TallyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 固定的深绿配色：不跟系统壁纸取色，深浅色跟随系统，文字看得清，启动时窗口底色一致。 */
@RunWith(AndroidJUnit4::class)
class ThemeTest {
    @get:Rule
    val compose = createComposeRule()

    private data class Read(
        val scheme: ColorScheme,
        val card: Color,
        val elevatedCard: Color,
        val amounts: List<Pair<String, Color>>,
    )

    private fun read(): Read {
        var out: Read? = null
        compose.setContent {
            TallyTheme {
                out = Read(
                    MaterialTheme.colorScheme,
                    CardDefaults.cardColors().containerColor,
                    CardDefaults.elevatedCardColors().containerColor,
                    listOf("income" to AmountColors.income, "expense" to AmountColors.expense, "warning" to AmountColors.warning),
                )
            }
        }
        compose.waitForIdle()
        return requireNotNull(out)
    }

    private fun assertColor(what: String, expected: Long, actual: Color) =
        assertEquals(what, "#%08X".format(expected.toInt()), "#%08X".format(actual.toArgb()))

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
    )

    /** Material 默认配色是偏紫的（绿色分量比红、蓝都低）；漏设一个角色就会露出来。 */
    private fun assertNoDefaultPurple(s: ColorScheme) {
        val purple = roles(s).filter { (_, c) -> c.green < minOf(c.red, c.blue) - 0.002f }.map { it.first }
        assertEquals(emptyList<String>(), purple)
    }

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    private fun assertReadable(r: Read) {
        val s = r.scheme
        val pairs = mutableListOf(
            "onBackground/background" to (s.onBackground to s.background),
            "onSurface/surface" to (s.onSurface to s.surface),
            "onSurface/card" to (s.onSurface to r.card),
            "onSurfaceVariant/card" to (s.onSurfaceVariant to r.card),
            "onSurfaceVariant/background" to (s.onSurfaceVariant to s.background),
            "onSurfaceVariant/surfaceVariant" to (s.onSurfaceVariant to s.surfaceVariant),
            "onSurface/surfaceContainer" to (s.onSurface to s.surfaceContainer),
            "primary/card" to (s.primary to r.card),
            "primary/background" to (s.primary to s.background),
            "onPrimary/primary" to (s.onPrimary to s.primary),
            "onPrimaryContainer/primaryContainer" to (s.onPrimaryContainer to s.primaryContainer),
            "onSecondaryContainer/secondaryContainer" to (s.onSecondaryContainer to s.secondaryContainer),
            "onError/error" to (s.onError to s.error),
            "error/card" to (s.error to r.card),
            "error/background" to (s.error to s.background),
            "onErrorContainer/errorContainer" to (s.onErrorContainer to s.errorContainer),
        )
        for ((name, color) in r.amounts) {
            pairs += "$name/card" to (color to r.card)
            pairs += "$name/background" to (color to s.background)
        }
        val unreadable = pairs.map { (name, p) -> name to contrast(p.first, p.second) }.filter { it.second < 4.5f }
        assertEquals(emptyList<Pair<String, Float>>(), unreadable)
    }

    @Test
    fun `light colors are the fixed green scheme with white cards on light grey`() {
        val r = read()
        assertColor("primary", 0xFF277263, r.scheme.primary)
        assertColor("background", 0xFFF3F5F4, r.scheme.background)
        assertColor("surface", 0xFFF3F5F4, r.scheme.surface)
        assertColor("card", 0xFFFFFFFF, r.card)
        assertColor("elevated card", 0xFFFFFFFF, r.elevatedCard)
        assertColor("surface tint", 0x00000000, r.scheme.surfaceTint)
        assertNoDefaultPurple(r.scheme)
        assertReadable(r)
    }

    @Test
    @Config(qualifiers = "night")
    fun `night colors are the fixed dark green scheme`() {
        val r = read()
        assertColor("primary", 0xFF86D4C0, r.scheme.primary)
        assertColor("background", 0xFF101413, r.scheme.background)
        assertColor("surface", 0xFF101413, r.scheme.surface)
        assertColor("card", 0xFF1D2321, r.card)
        assertColor("elevated card", 0xFF1D2321, r.elevatedCard)
        assertColor("surface tint", 0x00000000, r.scheme.surfaceTint)
        assertNoDefaultPurple(r.scheme)
        assertReadable(r)
    }

    private fun windowBackground(): Int {
        val themed = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_Tally)
        val value = TypedValue()
        assertTrue(themed.theme.resolveAttribute(android.R.attr.windowBackground, value, true))
        return if (value.resourceId != 0) themed.getColor(value.resourceId) else value.data
    }

    @Test
    fun `the window behind the app is the same light grey, so startup does not flash`() {
        assertEquals(read().scheme.background.toArgb(), windowBackground())
    }

    @Test
    @Config(qualifiers = "night")
    fun `the window behind the app is the same dark color at night`() {
        assertEquals(read().scheme.background.toArgb(), windowBackground())
    }
}
