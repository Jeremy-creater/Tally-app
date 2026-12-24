package app.tally.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.category.CategoryBadges
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** F3-2、F3-6、F3-7：报表的颜色和分类标记一致；底部大加号在正中间。看实际画出来的像素和位置。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReportColorsAndBarTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private val container = AppContainer(db, clock = { UiFixture.now }, zone = UiFixture.zone)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun add(cat: String, cents: Long) = runBlocking {
        EntryRepository(db, clock = { UiFixture.now }).add(
            ValidEntry(
                EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, db.category(cat).id,
                UiFixture.at(2026, 12, 3, 12, 0), "", emptySet(),
            ),
        )
    }

    private fun appears(m: SemanticsMatcher, unmerged: Boolean = false) =
        rule.waitUntil(5_000) { rule.onAllNodes(m, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty() }

    private fun bounds(m: SemanticsMatcher, unmerged: Boolean = false): Rect =
        rule.onNode(m, useUnmergedTree = unmerged).fetchSemanticsNode().boundsInRoot

    private fun start() {
        rule.setContent { TallyApp(container) }
        appears(homeTab)
    }

    private fun screen(): Bitmap {
        rule.waitForIdle()
        var out: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.findViewById<android.view.View>(android.R.id.content)
            out = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        return requireNotNull(out)
    }

    private fun Bitmap.hex(x: Float, y: Float) = "#%08X".format(getPixel(x.roundToInt(), y.roundToInt()))

    private fun dp(v: Float) = v * rule.activity.resources.displayMetrics.density

    /** 这个分类的标记：自己的图标，颜色按它的一级分类。 */
    private fun badge(name: String): SemanticsMatcher {
        val c = runBlocking { db.category(name) }
        return hasTestTag("badge:${c.icon}:${CategoryBadges.colorIndex(c.parentId ?: c.id)}")
    }

    /** [tag] 的标记画在 [row] 这一行里。 */
    private fun assertBadgeInRow(tag: SemanticsMatcher, row: SemanticsMatcher) {
        appears(tag, unmerged = true)
        val area = bounds(row)
        val centers = rule.onAllNodes(tag, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.center.y }
        assertTrue("标记不在这一行：$area $centers", centers.any { it >= area.top && it <= area.bottom })
    }

    /** 记账页常用分类按钮上圆标的底色。 */
    private fun badgeColor(name: String): String {
        val tag = badge(name)
        appears(tag, unmerged = true)
        val b = rule.onAllNodes(tag, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
        return screen().hex(b.left + dp(2f), b.center.y)
    }

    @Test
    fun `the donut uses the parent's color and the share rows carry the tinted badges`() {
        // 金额从大到小的次序故意和默认分类次序不同，按名次配色就对不上
        add("打车", 5000)
        add("日用品", 3000)
        add("三餐", 2000)
        start()
        val names = listOf("交通", "购物", "餐饮")
        // 圆标是浅底色，环形图是同一色系的深色（设计稿）
        assertEquals(listOf("#FFDEF2EF", "#FFFCE4EC", "#FFFDEEDD"), names.map(::badgeColor))

        rule.onNode(bottomTab("报表")).performClick()
        fun row(name: String) = hasText(name) and hasText("%", substring = true)
        appears(row("餐饮"))
        for (name in names) assertBadgeInRow(badge(name), row(name))

        rule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("donut"))
        val image = screen()
        val donut = bounds(hasTestTag("donut"), unmerged = true)
        val cx = donut.center.x
        val cy = donut.center.y
        // 三段占 50%、30%、20%，从正上方顺时针；取每段中点（圆环中线半径 77dp）
        val ring = listOf(0.25, 0.65, 0.90).map { turn ->
            val a = Math.toRadians(turn * 360 - 90)
            image.hex(cx + dp(77f) * cos(a).toFloat(), cy + dp(77f) * sin(a).toFloat())
        }
        assertEquals("环形图", listOf("#FF22897C", "#FFCF4E73", "#FFD9722B"), ring)

        rule.onNode(hasScrollAction()).performScrollToNode(row("交通"))
        rule.onNode(row("交通")).performClick()
        val child = hasText("打车") and hasText("1笔 · 100%")
        appears(child)
        assertBadgeInRow(badge("打车"), child)
    }

    @Test
    fun `the big plus is exactly in the middle with two equal tabs on each side`() {
        start()
        val middle = bounds(androidx.compose.ui.test.isRoot()).center.x
        val book = bounds(bottomTab("记账"))
        val report = bounds(bottomTab("报表"))
        val plus = bounds(plusButton)
        val budget = bounds(bottomTab("预算"))
        val settings = bounds(bottomTab("设置"))

        assertEquals("加号居中", middle, plus.center.x, 1f)
        val centers = listOf(book, report, plus, budget, settings).map { it.center.x }
        assertEquals("记账、报表、加号、预算、设置从左到右", centers.sorted(), centers)
        val steps = centers.zipWithNext { a, b -> b - a }
        for (step in steps) assertEquals("五格一样宽：$steps", steps.first(), step, 1f)
        for (tab in listOf(report, budget, settings)) assertEquals("四个页签一样宽", book.width, tab.width, 1f)
    }
}
