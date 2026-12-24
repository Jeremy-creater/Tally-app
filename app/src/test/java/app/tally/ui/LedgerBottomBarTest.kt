package app.tally.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.BarItem
import app.tally.core.ledger.BottomBarLayout
import app.tally.core.ledger.LedgerColor
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.ui.components.TallyBottomBar
import app.tally.ui.theme.TallyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 底栏按账本类型生成：收支账本和原来一样，投资账本是 总览/流水/＋/兑换/设置；加号用账本主色。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LedgerBottomBarTest {
    @get:Rule
    val rule = createComposeRule()

    private val clicked = mutableListOf<BarItem>()
    private var adds = 0

    private fun show(type: LedgerType, accent: LedgerColor = LedgerPalette.colors[0]) {
        val layout = BottomBarLayout.of(type)
        rule.setContent {
            TallyTheme(accent = accent) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.align(Alignment.BottomCenter)) {
                        TallyBottomBar(layout = layout, current = layout.first(), onItem = { clicked += it }, onAdd = { adds++ })
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun bounds(m: SemanticsMatcher): Rect = rule.onNode(m).fetchSemanticsNode().boundsInRoot

    private fun assertBar(tabs: List<String>, absent: List<String>) {
        val middle = bounds(isRoot()).center.x
        val plus = bounds(plusButton)
        assertEquals("加号居中", middle, plus.center.x, 1f)
        val tabBounds = tabs.map { bounds(bottomTab(it)) }
        val lefts = (tabBounds.take(2) + plus + tabBounds.drop(2)).map { it.left }
        assertEquals("从左到右：$tabs，加号在中间", lefts.sorted(), lefts)
        assertEquals("$lefts", 5, lefts.distinct().size)
        for (name in absent) {
            assertEquals("不该有“$name”", 0, rule.onAllNodes(hasText(name)).fetchSemanticsNodes().size)
        }
        rule.onNode(selectedTab(tabs.first())).assertExists()
    }

    @Test
    fun `M6-7_03 investment bar shows overview, flow, plus, exchange, settings left to right`() {
        show(LedgerType.INVESTMENT)
        assertBar(listOf("总览", "流水", "兑换", "设置"), absent = listOf("记账", "报表", "预算"))
        for (name in listOf("流水", "兑换", "设置")) rule.onNode(bottomTab(name)).performClick()
        rule.onNode(plusButton).performClick()
        assertEquals(listOf(BarItem.FLOW, BarItem.EXCHANGE, BarItem.SETTINGS), clicked)
        assertEquals(1, adds)
    }

    @Test
    fun `M6-7_04 cashbook bar is unchanged`() {
        show(LedgerType.CASHBOOK)
        assertBar(listOf("记账", "报表", "预算", "设置"), absent = listOf("总览", "流水", "兑换"))
        for (name in listOf("报表", "预算", "设置")) rule.onNode(bottomTab(name)).performClick()
        assertEquals(listOf(BarItem.REPORT, BarItem.BUDGET, BarItem.SETTINGS), clicked)
    }

    /** 加号圆里、斜 45° 的一点：在圆内（离圆心 0.6 个外半径），又不在横竖两笔的“+”上。 */
    private fun assertPlusPainted(accent: LedgerColor) {
        show(LedgerType.CASHBOOK, accent)
        val image = rule.onNode(plusButton).captureToImage().asAndroidBitmap()
        val r = image.width / 2f
        val d = 0.6f * r / sqrt(2f)
        val pixel = image.getPixel((r + d).roundToInt(), (image.height / 2f + d).roundToInt())
        val expected = accent.light.primary.toInt()
        val off = listOf(16, 8, 0).map { abs(((pixel shr it) and 0xFF) - ((expected shr it) and 0xFF)) }
        assertTrue(
            "${accent.key}: 加号应为 #%08X，实际 #%08X".format(expected, pixel),
            off.all { it <= 1 },
        )
    }

    @Test
    fun `M6-7_05 the plus circle is painted in the green accent`() = assertPlusPainted(LedgerPalette.colors[0])

    @Test
    fun `M6-7_05 the plus circle is painted in a non-green accent`() = assertPlusPainted(LedgerPalette.colors[3])
}
