package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerPalette
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ui.ledger.ledgerColorName
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 新建账本页（M6-9.01～9.03）：先选类型，再填名字、选图标和颜色；投资账本还要选记账本位币。
 * 名字不行时给出明确提示，什么都不建。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class NewLedgerScreenTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val nameField = hasSetTextAction()
    private val createButton = tappable("创建")

    private fun typeCard(label: String) = hasText(label) and isSelectable()
    private fun colorDot(index: Int) = hasContentDescription("颜色：" + ledgerColorName(LedgerPalette.colors[index].key)) and isSelectable()
    private fun iconChoice(emoji: String) = hasText(emoji) and isSelectable()
    private fun currencyChoice(label: String) = hasText(label) and isSelectable()

    /** 页面能滚动：先滚到再点。 */
    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun typeName(text: String) {
        h.see("名字输入框", nameField)
        rule.onNode(nameField).performTextReplacement(text)
        rule.waitForIdle()
    }

    /** 从左上角账本名 [from] 打开“我的账本”，点“新建账本”。 */
    private fun openNew(from: String) {
        h.tap("账本名 $from", ledgerButton(from))
        h.tap("新建账本", tappable("新建账本"))
        h.see("新建账本页", hasText("账本类型"))
    }

    @Test
    fun `M6-9_01 type first, then name, icon and color, and the created ledger becomes current`() {
        h.launch()
        h.see("首页", homeTab)
        openNew("生活账本")
        assertEquals("没选类型前不出现名字输入框", 0, h.count(nameField))

        scrollTap("收支账本", typeCard("收支账本"))
        typeName("旅行账本")
        scrollTap("飞机图标", iconChoice("✈️"))
        scrollTap("第 3 种颜色", colorDot(2))
        rule.onNode(colorDot(2)).assertIsSelected()
        rule.onNode(colorDot(0)).assertIsNotSelected()
        h.tap("创建", createButton)

        h.see("切到新账本", ledgerButton("旅行账本"))
        h.see("新账本的首页", homeTab)
        assertEquals(
            listOf("生活账本|CASHBOOK|green|book", "旅行账本|CASHBOOK|${LedgerPalette.colors[2].key}|travel"),
            h.files.ledgerRows(),
        )
        assertTrue("新账本的库文件", h.files.exists("ledger_2.db"))
        assertEquals("记成上次用的账本", "2", h.files.setting(META, "ledger.lastId"))
        assertTrue("收支账本带默认分类", h.files.count("ledger_2.db", "category") > 0)
    }

    @Test
    fun `M6-9_02 an investment ledger asks for a base currency, 人民币 preselected`() {
        h.launch()
        h.see("首页", homeTab)
        openNew("生活账本")
        scrollTap("投资账本", typeCard("投资账本"))
        typeName("美股")
        h.see("本位币 人民币", currencyChoice("人民币"))
        rule.onNode(currencyChoice("人民币")).assertIsSelected()
        for (label in listOf("美元", "USDT", "USDC", "港币")) {
            h.see("本位币 $label", currencyChoice(label))
            rule.onNode(currencyChoice(label)).assertIsNotSelected()
        }
        scrollTap("美元", currencyChoice("美元"))
        rule.onNode(currencyChoice("美元")).assertIsSelected()
        h.tap("创建", createButton)

        h.see("投资总览", INVEST_OVERVIEW)
        h.see("左上角美股", ledgerButton("美股"))
        assertEquals("USD", h.files.setting("ledger_2.db", "invest.baseCurrency"))
        assertEquals("投资账本没有默认分类", 0, h.files.count("ledger_2.db", "category"))

        // 第二本不动本位币：默认人民币
        openNew("美股")
        scrollTap("投资账本", typeCard("投资账本"))
        typeName("A股")
        h.tap("创建", createButton)
        h.see("左上角A股", ledgerButton("A股"))
        assertEquals("CNY", h.files.setting("ledger_3.db", "invest.baseCurrency"))
        assertEquals(
            listOf("生活账本|CASHBOOK|green|book", "美股|INVESTMENT|green|chart", "A股|INVESTMENT|green|chart"),
            h.files.ledgerRows(),
        )
    }

    @Test
    fun `M6-9_03 blank, too long and duplicate names show a message and create nothing`() {
        h.create("ABC")
        h.launch()
        h.see("首页", homeTab)
        val rowsBefore = h.files.ledgerRows()
        val filesBefore = h.files.listing()
        openNew("生活账本")
        scrollTap("收支账本", typeCard("收支账本"))

        val cases = listOf(
            "   " to "名字不能为空",
            "一二三四五六七八九十一二三" to "最多 12 个字",
            " 生活账本 " to "已有同名账本",
            "abc" to "已有同名账本",
        )
        for ((name, message) in cases) {
            typeName(name)
            h.tap("创建", createButton)
            h.see("“$name”的提示：$message", hasText(message))
            assertEquals("“$name”不该建账本", rowsBefore, h.files.ledgerRows())
            assertEquals("“$name”不该多出文件", filesBefore, h.files.listing())
            assertEquals("还在新建页", 1, h.count(hasText("账本类型")))
            assertEquals("没有切走", 0, h.count(homeTab))
        }

        // 12 个字正好可以，改完名字提示就消失
        typeName("一二三四五六七八九十一二")
        assertEquals(0, h.count(hasText("已有同名账本")))
        h.tap("创建", createButton)
        h.see("建好并切过去", ledgerButton("一二三四五六七八九十一二"))
        assertFalse(h.files.ledgerRows() == rowsBefore)
        assertEquals(3, h.files.ledgerRows().size)
    }
}
