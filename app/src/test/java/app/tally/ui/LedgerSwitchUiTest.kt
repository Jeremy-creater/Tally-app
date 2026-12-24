package app.tally.ui

import android.content.Intent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.ledger.LedgerColor
import app.tally.core.ledger.LedgerPalette
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.ledger.LedgerFiles.Companion.META
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 多账本切换（M6-8.01～8.04、8.12、8.16）：首页左上角是当前账本名，点它出“我的账本”；
 * 切过去看到的是那本自己的数据、自己的颜色；重开 App 回到上次那本。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerSwitchUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private fun top(m: SemanticsMatcher) = rule.onNode(m).fetchSemanticsNode().boundsInRoot.top

    private fun amount(text: String) = hasText(text, substring = true) and !hasSetTextAction()

    /** A = 生活账本 12 月支出 30.00；B = 旅行 12 月支出 12.34。 */
    private fun twoLedgers(bColor: LedgerColor = LedgerPalette.colors[0]): Long {
        val b = h.create("旅行", color = bColor)
        h.add(1, 3000, note = "A 午饭")
        h.add(b, 1234, note = "B 车票")
        return b
    }

    @Test
    fun `M6-8_01 the home top-left shows the current ledger name and opens 我的账本`() {
        twoLedgers()
        h.launch()
        h.see("首页", homeTab)
        h.see("左上角账本名", ledgerButton("生活账本"))
        h.see("汇总", summaryCell("支出", "30.00"))
        assertTrue("账本名在汇总卡上面", top(ledgerButton("生活账本")) < top(summaryCell("支出", "30.00")))

        h.tap("账本名", ledgerButton("生活账本"))
        h.see("面板标题", hasText("我的账本"))
        h.see("生活账本一行", panelRow("生活账本"))
        h.see("旅行一行", panelRow("旅行"))
        assertTrue("按排序：生活账本在旅行上面", top(panelRow("生活账本")) < top(panelRow("旅行")))
        rule.onNode(panelRow("生活账本")).assertExists()
        assertEquals(1, h.count(panelRow("生活账本") and isSelected()))
        assertEquals(0, h.count(panelRow("旅行") and isSelected()))
        h.see("新建账本", tappable("新建账本"))
        h.see("管理账本", tappable("管理账本"))
    }

    @Test
    fun `M6-8_02 switching A to B to A shows each ledger's own data`() {
        twoLedgers()
        h.launch()
        h.see("A 的支出", summaryCell("支出", "30.00"))
        assertEquals(0, h.count(amount("12.34")))

        h.switchLedger("生活账本", "旅行")
        h.see("B 的支出", summaryCell("支出", "12.34"))
        assertEquals("B 里不该有 A 的账", 0, h.count(amount("30.00")))
        assertEquals("2", h.files.setting(META, "ledger.lastId"))

        h.switchLedger("旅行", "生活账本")
        h.see("又是 A 的支出", summaryCell("支出", "30.00"))
        assertEquals("A 里不该有 B 的账", 0, h.count(amount("12.34")))
        assertEquals("1", h.files.setting(META, "ledger.lastId"))
    }

    @Test
    fun `M6-8_03 report, record and budget do not reuse the other ledger's screen state`() {
        val b = twoLedgers()
        h.on(b) { l ->
            l.categories.rename(l.db.category("三餐").id, "早午晚")
            l.budgets.setCategory(l.db.category("餐饮").id, 50_000)
        }
        val budget500 = hasSetTextAction() and hasText("餐饮") and hasText("500")
        h.launch()
        h.see("首页", homeTab)

        // 先在 A 里把三个页面都打开一次
        rule.openTab("报表")
        h.see("A 的报表", amount("30.00"))
        rule.openTab("预算")
        h.see("预算页", hasSetTextAction() and hasText("每月总预算"))
        assertEquals(0, h.count(budget500))
        rule.openTab("记账")
        h.tap("记一笔", plusButton)
        h.tap("餐饮", tappable("餐饮"))
        h.see("A 的三餐", tappable("三餐"))
        h.goHome()

        h.switchLedger("生活账本", "旅行")
        rule.openTab("报表")
        h.see("B 的报表", amount("12.34"))
        assertEquals("B 的报表里不该有 A 的数", 0, h.count(amount("30.00")))
        rule.openTab("预算")
        h.see("B 的餐饮预算 500", budget500)
        rule.openTab("记账")
        h.tap("记一笔", plusButton)
        h.tap("餐饮", tappable("餐饮"))
        h.see("B 改过名的早午晚", tappable("早午晚"))
        assertEquals(0, h.count(tappable("三餐")))
        h.goHome()

        h.switchLedger("旅行", "生活账本")
        rule.openTab("预算")
        h.see("预算页", hasSetTextAction() and hasText("每月总预算"))
        assertEquals("A 没有餐饮预算", 0, h.count(budget500))
        rule.openTab("记账")
        h.tap("记一笔", plusButton)
        h.tap("餐饮", tappable("餐饮"))
        h.see("A 的三餐", tappable("三餐"))
        assertEquals(0, h.count(tappable("早午晚")))
    }

    @Test
    fun `M6-8_04 reopening the app returns to the last ledger`() {
        twoLedgers()
        h.launch()
        h.switchLedger("生活账本", "旅行")
        h.see("B 的支出", summaryCell("支出", "12.34"))

        h.restart()
        h.see("重开后还是旅行", ledgerButton("旅行"))
        h.see("B 的支出", summaryCell("支出", "12.34"))
        assertEquals(0, h.count(ledgerButton("生活账本")))
    }

    @Test
    fun `M6-8_12 single-ledger test mode renders as before with the name 生活账本 and a one-row panel`() {
        val db = inMemoryDb()
        try {
            runBlocking { UiFixture.seedFDec(db) }
            AppContainer.install(UiFixture.container(db))
            h.launch(Intent(h.app, MainActivity::class.java))
            h.see("F-DEC 支出", summaryCell("支出", "5,140.49"))
            rule.onNode(summaryCell("收入", "12,300.01")).assertExists()
            h.see("账本名", ledgerButton("生活账本"))

            h.tap("账本名", ledgerButton("生活账本"))
            h.see("面板", hasText("我的账本"))
            assertEquals(1, h.count(panelRow("生活账本") and isSelected()))
            assertEquals(1, h.count(panelRow("生活账本")))
            assertEquals("单账本模式没有新建", 0, h.count(hasText("新建账本")))
            assertEquals("单账本模式没有管理", 0, h.count(hasText("管理账本")))
        } finally {
            h.tearDown()
            db.close()
        }
    }

    /** 加号圆里斜 45° 的一点（同 M6-7.05 的取样点）。 */
    private fun plusPixel(): Int {
        h.see("加号", plusButton)
        val image = rule.onNode(plusButton).captureToImage().asAndroidBitmap()
        val r = image.width / 2f
        val d = 0.6f * r / sqrt(2f)
        return image.getPixel((r + d).roundToInt(), (image.height / 2f + d).roundToInt())
    }

    private fun assertColor(what: String, expected: Long, pixel: Int) {
        val e = expected.toInt()
        val off = listOf(16, 8, 0).map { abs(((pixel shr it) and 0xFF) - ((e shr it) and 0xFF)) }
        assertTrue("$what：应为 #%08X，实际 #%08X".format(e, pixel), off.all { it <= 1 })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `M6-8_16 the accent colour follows switching in both directions`() {
        twoLedgers(bColor = LedgerPalette.colors[3])
        h.launch()
        h.see("首页", homeTab)
        assertColor("生活账本", 0xFF277263, plusPixel())

        h.switchLedger("生活账本", "旅行")
        h.see("B 的支出", summaryCell("支出", "12.34"))
        assertColor("旅行", LedgerPalette.colors[3].light.primary, plusPixel())

        h.switchLedger("旅行", "生活账本")
        h.see("A 的支出", summaryCell("支出", "30.00"))
        assertColor("切回生活账本", 0xFF277263, plusPixel())
    }
}
