package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.investDump
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.ui.invest.INVEST_FLOW_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_DETAIL_TAG
import app.tally.ui.invest.INVEST_SECURITY_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * WI-9：流水页、标的页、组合详情的交易行怎么显示期初（PRD F14-2，效果图 invest-f14-opening ⑥）。全部假数据。
 * 陷阱：3 万份、显示价 0.033333，数量 × 价格 = 999.99，但存的成本是 1,000.00，各页只许写 1,000.00。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestOpeningRowsTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)
    private val now = UiFixture.at(2026, 12, 11, 10, 0)

    @Before
    fun setUp() {
        h.setUp()
        h.files.now = now
    }

    @After
    fun tearDown() = h.tearDown()

    // ---------- 数据 ----------

    private fun seed(fee: String = "0", sell: Boolean = true): Long {
        val id = h.create("投资", type = LedgerType.INVESTMENT)
        h.switchTo(id)
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val s = okId(l.invest.createSecurity(p, "沪深300ETF", "510300"))
            savedId(l.invest.saveTrade(TradeDraft(TradeType.OPENING, s, "30000", "", fee, UiFixture.at(2026, 1, 1, 0, 0), gross = "1000")))
            savedId(l.invest.saveTrade(TradeDraft(TradeType.BUY, s, "10", "40", "0", UiFixture.at(2026, 2, 1, 9, 0))))
            if (sell) savedId(l.invest.saveTrade(TradeDraft(TradeType.SELL, s, "5", "45", "0", UiFixture.at(2026, 3, 1, 9, 0))))
        }
        return id
    }

    private fun tradeCount(id: Long): Int = h.on(id) { l -> l.db.rawRows("SELECT id FROM invest_trade").size }

    // ---------- 界面 ----------

    private val flow = hasTestTag(INVEST_FLOW_TAG)
    private val page = hasTestTag(INVEST_SECURITY_TAG)
    private val detail = hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG)
    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)

    private fun text(vararg texts: String): SemanticsMatcher = texts.map { hasText(it) }.reduce { a, b -> a and b }
    private fun sub(s: String) = hasText(s, substring = true)

    private fun bottomTab(name: String): SemanticsMatcher = hasText(name) and isSelectable()

    private fun openFlow() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("流水", bottomTab("流水"))
        h.see("流水页", flow)
    }

    private fun scrollTo(host: SemanticsMatcher, m: SemanticsMatcher) {
        h.until("列表里有这一行") {
            try {
                rule.onNode(hasScrollToNodeAction() and hasAnyAncestor(host)).performScrollToNode(m)
                true
            } catch (e: AssertionError) {
                false
            }
        }
    }

    private fun openSecurity() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        val card = hasText("组合A") and hasText("目标", substring = true) and hasClickAction()
        h.see("总览上的组合", card)
        rule.onNode(card).performScrollTo().performClick()
        rule.waitForIdle()
        h.see("组合详情", detail)
        val holding = hasText("沪深300ETF") and hasClickAction() and hasAnyAncestor(detail)
        h.see("持仓里的标的", holding)
        rule.onNode(holding).performScrollTo().performClick()
        rule.waitForIdle()
        h.see("标的页", page)
    }

    private fun openDetail() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        val card = hasText("组合A") and hasText("目标", substring = true) and hasClickAction()
        h.see("总览上的组合", card)
        rule.onNode(card).performScrollTo().performClick()
        rule.waitForIdle()
        h.see("组合详情", detail)
        val tradesTab = hasText("交易记录") and isSelectable() and hasAnyAncestor(detail)
        h.tap("页签 交易记录", tradesTab)
    }

    private val tag = hasText("期初") and hasAnyAncestor(flow)

    // ---------- 用例 ----------

    @Test
    fun `WI-9-01 flow tab shows the opening tag and cost only on the opening row`() {
        seed()
        openFlow()
        val opening = text("初", "沪深300ETF", "30,000 份", "1月1日 00:00", "¥1,000.00") and hasClickAction()
        h.see("期初行", opening)
        assertEquals("F19-2：没有“期初”小标签", 0, h.count(tag))
        assertEquals("F19-2：不再重复写成本", 0, h.count(sub("成本") and hasAnyAncestor(flow)))
        rule.onNode(opening).assertExists()
        h.see("买入行", text("入", "沪深300ETF", "10 × 40.000 · 组合A") and hasClickAction())
        h.see("卖出行", text("出", "沪深300ETF") and sub("5 × 45.000 · 组合A · 已实现") and hasClickAction())
        assertEquals("买入、卖出行没有期初字样", 0, h.count(hasText("期初", substring = true) and hasText("入") and hasAnyAncestor(flow)))
        assertEquals(0, h.count(sub("999.99")))
    }

    @Test
    fun `WI-9-02b the opening row adds the fee to the amount on the flow tab`() {
        seed(fee = "5")
        openFlow()
        h.see("带手续费的期初行", text("沪深300ETF", "30,000 份 · 含手续费 5.00", "1月1日 00:00", "¥1,005.00") and hasClickAction())
        assertEquals(0, h.count(sub("999.99")))
    }

    @Test
    fun `WI-9-02 security page marks the opening row and shows gross not quantity times price`() {
        seed()
        openSecurity()
        val opening = text("初", "期初", "30,000 份", "1月1日", "¥1,000.00") and hasClickAction() and hasAnyAncestor(page)
        scrollTo(page, opening)
        assertEquals("“期初”只在行标题里", 1, h.count(hasText("期初") and hasAnyAncestor(page)))
        assertEquals(0, h.count(sub("999.99") and hasAnyAncestor(page)))
        scrollTo(page, text("入", "买入", "10 份 × 40.000") and hasClickAction())
        assertEquals("买入行没有期初字样", 0, h.count(text("入", "期初") and hasAnyAncestor(page)))
    }

    @Test
    fun `WI-9-02b security page row with a fee shows the fee and the total`() {
        seed(fee = "5")
        openSecurity()
        scrollTo(page, text("期初", "30,000 份 · 含手续费 5.00", "1月1日", "¥1,005.00") and hasClickAction())
        assertEquals(0, h.count(sub("999.99") and hasAnyAncestor(page)))
    }

    @Test
    fun `WI-9-03 portfolio detail trade list shows the opening row from gross`() {
        seed()
        openDetail()
        val opening = text("初", "沪深300ETF", "30,000 份", "1月1日 00:00", "¥1,000.00") and hasClickAction()
        scrollTo(detail, opening)
        assertEquals(0, h.count(hasText("期初") and hasAnyAncestor(detail)))
        assertEquals(0, h.count(sub("999.99") and hasAnyAncestor(detail)))
    }

    @Test
    fun `WI-9-02b portfolio detail row with a fee shows the fee and the total`() {
        seed(fee = "5")
        openDetail()
        scrollTo(detail, text("沪深300ETF", "30,000 份 · 含手续费 5.00", "1月1日 00:00", "¥1,005.00") and hasClickAction())
        assertEquals(0, h.count(sub("999.99") and hasAnyAncestor(detail)))
    }

    @Test
    fun `WI-9-04 deleting an opening that later sells depend on is refused and the row stays`() {
        val id = seed(sell = false)
        h.on(id) { l ->
            val s = l.invest.snapshot().portfolios.first().securities.first().security.id
            savedId(l.invest.saveTrade(TradeDraft(TradeType.SELL, s, "40", "12", "0", UiFixture.at(2026, 3, 2, 9, 0))))
        }
        openFlow()
        val opening = text("沪深300ETF", "30,000 份") and hasClickAction()
        h.see("期初行", opening)
        rule.onNode(opening).performClick()
        rule.waitForIdle()
        h.see("记一笔页", entry)
        h.see("这笔交易读出来了", tappable("删除"))
        val before = h.on(id) { l -> investDump(l.db) }
        h.tap("删除", tappable("删除"))
        h.tap("确认删除", hasText("删除") and hasClickAction() and hasAnyAncestor(isDialog()))
        h.see("卖超提示", hasText("卖不了：3月2日这时只持有 10 份，想卖 40。", substring = true))
        assertEquals(before, h.on(id) { l -> investDump(l.db) })
        assertEquals("三笔都还在", 3, tradeCount(id))
    }
}
