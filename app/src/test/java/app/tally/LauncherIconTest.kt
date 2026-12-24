package app.tally

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParser
import kotlin.math.abs
import kotlin.math.hypot

/** 桌面图标：深绿底上的账本、¥ 和两枚小币；任何形状的遮罩都不会切到内容；单色版单独画、认得出。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LauncherIconTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val perDp = 4
    private val size = 108 * perDp

    private val ledger = 0xFFDDF9DD.toInt()
    private val yellow = 0xFFF9CD5C.toInt()
    private val orange = 0xFFF2A06A.toInt()
    private val glyph = 0xFF21675A.toInt()

    private class Pixels(val size: Int, val argb: IntArray) {
        fun where(test: (Int) -> Boolean): List<Pair<Int, Int>> =
            argb.indices.filter { test(argb[it]) }.map { it % size to it / size }
    }

    private fun render(id: Int): Pixels {
        val drawable = requireNotNull(context.getDrawable(id))
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        val argb = IntArray(size * size)
        bitmap.getPixels(argb, 0, size, 0, 0, size, size)
        return Pixels(size, argb)
    }

    private fun assertInsideSafeCircle(pixels: Pixels) {
        val drawn = pixels.where { Color.alpha(it) >= 128 }
        assertTrue("nothing drawn", drawn.isNotEmpty())
        val center = size / 2.0
        val farthest = drawn.maxOf { (x, y) -> hypot(x + 0.5 - center, y + 0.5 - center) } / perDp
        assertTrue("reaches $farthest dp from the center", farthest <= 33.0)
    }

    @Test
    fun `every foreground and monochrome pixel is inside the 66dp safe circle`() {
        assertInsideSafeCircle(render(R.drawable.ic_launcher_foreground))
        assertInsideSafeCircle(render(R.drawable.ic_launcher_monochrome))
    }

    @Test
    fun `the foreground has the ledger, both coins and dark green glyphs, on the dark green background`() {
        assertEquals(0xFF277263.toInt(), context.getColor(R.color.ic_launcher_background))
        val fg = render(R.drawable.ic_launcher_foreground)
        fun of(color: Int) = fg.where { it == color }
        for ((name, color) in listOf("ledger" to ledger, "yellow coin" to yellow, "orange coin" to orange, "glyph" to glyph)) {
            assertTrue("$name: ${of(color).size} px", of(color).size > 800)
        }
        // 两枚币在右下角，橙色在黄色右边
        fun center(color: Int) = of(color).let { p -> p.map { it.first }.average() to p.map { it.second }.average() }
        val (yx, yy) = center(yellow)
        val (ox, oy) = center(orange)
        assertTrue("yellow at $yx,$yy", yx > size / 2 && yy > size / 2)
        assertTrue("orange at $ox,$oy", ox > yx && oy > size / 2)
    }

    @Test
    fun `monochrome is a single color`() {
        val colors = render(R.drawable.ic_launcher_monochrome).argb
            .filter { Color.alpha(it) >= 250 }
            .map { it and 0xFFFFFF }
            .toSet()
        assertEquals("$colors", 1, colors.size)
    }

    @Test
    fun `monochrome keeps the glyphs distinct from the shapes around them`() {
        val fg = render(R.drawable.ic_launcher_foreground)
        val mono = render(R.drawable.ic_launcher_monochrome)
        fun inkShare(test: (Int) -> Boolean): Double {
            val indices = fg.argb.indices.filter { test(fg.argb[it]) }
            assertTrue(indices.isNotEmpty())
            return indices.count { Color.alpha(mono.argb[it]) >= 128 }.toDouble() / indices.size
        }
        val onGlyphs = inkShare { it == glyph }
        val onBodies = inkShare { it == ledger || it == yellow || it == orange }
        assertTrue("glyphs $onGlyphs, bodies $onBodies", abs(onGlyphs - onBodies) > 0.5)

        val drawn = mono.where { Color.alpha(it) >= 128 }
        val box = (drawn.maxOf { it.first } - drawn.minOf { it.first } + 1) * (drawn.maxOf { it.second } - drawn.minOf { it.second } + 1)
        assertTrue("solid blob: ${drawn.size} of $box", drawn.size < box / 2)
    }

    @Test
    fun `the adaptive icon uses its own monochrome drawable`() {
        val parser = context.resources.getXml(R.mipmap.ic_launcher)
        val layers = mutableMapOf<String, Int>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name != "adaptive-icon") {
                layers[parser.name] = parser.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "drawable", 0)
            }
        }
        assertEquals(
            mapOf(
                "background" to R.color.ic_launcher_background,
                "foreground" to R.drawable.ic_launcher_foreground,
                "monochrome" to R.drawable.ic_launcher_monochrome,
            ),
            layers,
        )
    }
}
