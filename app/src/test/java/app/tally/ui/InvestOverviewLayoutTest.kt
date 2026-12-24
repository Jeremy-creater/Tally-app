package app.tally.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType.BUY
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.savedId
import app.tally.ui.invest.EMPTY_CARD_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** PRD F18-3、F18-4：总览版式，和持仓表每个数字只占一行。窄屏加大字号，全部假数据。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.3f)
class InvestOverviewLayoutTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() {
        h.setUp()
        h.files.now = UiFixture.at(2026, 12, 11, 10, 0)
    }

    @After
    fun tearDown() = h.tearDown()

    /** 一个组合A（大市值）+ 一个 USDT 组合（大价格、长数量），两种币都有现金。 */
    private fun seed(): Long {
        val id = h.create("投资", type = LedgerType.INVESTMENT)
        h.switchTo(id)
        val at = UiFixture.at(2026, 3, 2, 10, 0)
        h.on(id) { l ->
            val etf = okId(l.invest.createPortfolio("ETF", CNY, 40))
            val box = okId(l.invest.createPortfolio("BOX", USDT, 20))
            val s = okId(l.invest.createSecurity(etf, "亚太ETF", "159687"))
            savedId(l.invest.saveTrade(TradeDraft(BUY, s, "105000", "1.801", "0", at)))
            priceId(l.invest.enterPrice(s, 155_300_000))
            val btc = okId(l.invest.createSecurity(box, "BTC", ""))
            savedId(l.invest.saveTrade(TradeDraft(BUY, btc, "0.02083552", "67912.87", "0", at)))
            priceId(l.invest.enterPrice(btc, 4_604_537_000_000))
            l.invest.setRate(USDT, 7_000_000)
            l.invest.saveCash(CashDraft(CashKind.OPENING, CNY, "205182.93", at, "", ""))
            l.invest.saveCash(CashDraft(CashKind.OPENING, USDT, "4217.39635756", at, "", ""))
        }
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.see("总览读完了", hasText("我的组合"))
        return id
    }

    private fun top(m: SemanticsMatcher): Float = rule.onNode(m).fetchSemanticsNode().positionInRoot.y

    private fun oneLine(text: String) {
        val nodes = rule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("没有出现：$text", nodes.isNotEmpty())
        for (node in nodes) {
            val out = mutableListOf<TextLayoutResult>()
            rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out) }
            val r = out.single()
            assertEquals("“$text”应只占一行", 1, r.lineCount)
            assertEquals("“$text”后面被裁掉了", text.length, r.getLineEnd(0, visibleEnd = true))
            assertTrue("“$text”被截：字宽 ${r.getLineRight(0)}，格宽 ${node.size.width}，字号 ${r.layoutInput.style.fontSize}", r.getLineRight(0) <= node.size.width + 1f && !r.isLineEllipsized(0))
        }
    }

    @Test
    fun `portfolios come before positions, and cash balances show two decimals one currency per row`() {
        seed()
        val portfolios = top(hasText("我的组合"))
        val positions = top(hasText("仓位 vs 现金（按币种）"))
        val balances = top(hasText("现金余额"))
        assertTrue("组合在仓位条前面：$portfolios / $positions", portfolios < positions)
        assertTrue(positions < balances)
        // 余额 4,217.39635756 − 买入 1,415.00 = 2,802.39635756，总览里显示 2 位
        val usdt = hasText("USDT") and hasText("₮2,802.40")
        h.see("USDT 余额", usdt)
        val cny = hasText("CNY") and hasText("¥16,077.93")
        h.see("CNY 余额", cny)
        assertTrue("一个币种一行", top(usdt) > top(cny) + 10f)
    }

    @Test
    fun `position bars put holdings and cash on their own lines`() {
        seed()
        for (label in listOf("持仓 163,065.00", "现金 16,077.93")) {
            val node = rule.onAllNodes(hasText(label), useUnmergedTree = true).fetchSemanticsNodes()
            assertEquals("“$label”单独成一个文字", 1, node.size)
            oneLine(label)
        }
    }

    @Test
    fun `the month is whole even beside the longest ledger name`() {
        h.switchTo(h.create("一二三四五六七八九十甲乙"))
        h.launch()
        h.see("记账页", hasText("今日支出"))
        h.see("账本名", hasText("一二三四五六七八九十甲乙", substring = true))
        oneLine("2026年12月")
    }

    @Test
    fun `position totals show two decimals like the balances`() {
        seed()
        // USDT 持仓 959.38 + 现金 2,802.39635756
        h.see("USDT 合计", hasText("合计 ₮3,761.78", substring = true))
    }

    @Test
    fun `a very large market value on the security page stays whole beside net invested`() {
        val id = seed()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("大额", CNY, 1))
            val s = okId(l.invest.createSecurity(p, "大标的", ""))
            savedId(l.invest.saveTrade(TradeDraft(BUY, s, "1000000", "987.65", "0", UiFixture.at(2026, 3, 2, 10, 0))))
        }
        checkNotNull(h.scenario).recreate()
        h.see("总览", INVEST_OVERVIEW)
        val card = hasText("大额") and hasText("目标", substring = true) and hasClickAction()
        h.see("组合 大额", card)
        rule.onNode(card).performScrollTo().performClick()
        rule.waitForIdle()
        val line = hasText("大标的") and hasClickAction()
        h.see("持仓行", line)
        rule.onNode(line).performScrollTo().performClick()
        rule.waitForIdle()
        h.see("标的页", hasText("持仓数量", substring = true))
        oneLine("987,650,000.00")
    }

    @Test
    fun `every number in the holdings table stays on one line`() {
        seed()
        for ((portfolio, texts) in listOf(
            "ETF" to listOf("163,065.00", "−26,040.00", "105,000", "1.801", "1.553"),
            "BOX" to listOf("959.38", "0.0208355", "67,912.87", "46,045.37"),
        )) {
            val card = hasText(portfolio) and hasText("目标", substring = true) and hasClickAction()
            h.see("组合 $portfolio", card)
            rule.onNode(card).performScrollTo().performClick()
            rule.waitForIdle()
            h.see("持仓表", hasText("名称/市值"))
            texts.forEach(::oneLine)
            checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitForIdle()
            h.see("回到总览", INVEST_OVERVIEW)
        }
    }

    private fun openPortfolio(name: String, tab: String) {
        val card = hasText(name) and hasText("目标", substring = true) and hasClickAction()
        h.see("组合 $name", card)
        rule.onNode(card).performScrollTo().performClick()
        rule.waitForIdle()
        h.tap("页签 $tab", hasText(tab) and isSelectable())
    }

    @Test
    fun `a trade row is two compact lines with nothing clipped`() {
        seed()
        openPortfolio("BOX", "交易记录")
        val row = hasText("BTC") and hasText("0.02083552 × 67,912.87") and hasClickAction()
        h.see("交易行", row)
        listOf("BTC", "0.02083552 × 67,912.87", "3月2日 10:00", "₮1,415.00").forEach(::oneLine)
        val node = rule.onNode(row).fetchSemanticsNode()
        val heightDp = node.size.height / node.layoutInfo.density.density
        assertTrue("大字号下最多三行（时间换行），行高 $heightDp dp", heightDp <= 90f)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.01f) // 写 1.0 会被当成没写，沿用类上的 1.3
    fun `at normal font size the time sits beside the quantity`() {
        seed()
        openPortfolio("BOX", "交易记录")
        val row = hasText("BTC") and hasText("0.02083552 × 67,912.87") and hasClickAction()
        h.see("交易行", row)
        fun y(text: String) = rule.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
        assertEquals(y("0.02083552 × 67,912.87"), y("3月2日 10:00"), 1f)
        val node = rule.onNode(row).fetchSemanticsNode()
        val heightDp = node.size.height / node.layoutInfo.density.density
        assertTrue("两行，行高 $heightDp dp", heightDp <= 60f)
    }

    @Test
    fun `an empty closed tab is a card with a centred hint`() {
        seed()
        openPortfolio("BOX", "已清仓")
        val hint = hasText("还没有清仓的标的")
        h.see("空提示", hint)
        val node = rule.onNode(hint, useUnmergedTree = true).fetchSemanticsNode()
        val out = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out) }
        assertEquals("提示居中", TextAlign.Center, out.single().layoutInput.style.textAlign)
        assertEquals("放在卡片里", 1, rule.onAllNodes(hasTestTag(EMPTY_CARD_TAG)).fetchSemanticsNodes().size)
    }
}

