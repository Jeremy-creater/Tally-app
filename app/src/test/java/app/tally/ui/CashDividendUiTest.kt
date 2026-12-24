package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.InvestCurrency
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.ui.invest.INVEST_CASH_BREAKDOWN_TAG
import app.tally.ui.invest.INVEST_FLOW_TAG
import app.tally.ui.invest.INVEST_KEYPAD_TAG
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

/** F12-13：从界面记一笔现金分红，在各页看到它，再改成买入。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class CashDividendUiTest {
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

    private fun seed(): Long {
        val id = h.create("投资", type = LedgerType.INVESTMENT)
        h.switchTo(id)
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", InvestCurrency.CNY))
            okId(l.invest.createSecurity(p, "测试ETF", "510999"))
            l.invest.saveCash(CashDraft(CashKind.IN, InvestCurrency.CNY, "100", UiFixture.at(2026, 12, 1, 9, 0), "", ""))
        }
        return id
    }

    private fun rows(id: Long): List<String> =
        h.on(id) { l -> l.db.rawRows("SELECT type, qtyE8, priceE8, fee, gross FROM invest_trade ORDER BY id") }

    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)
    private val detail = hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG)
    private val securityPage = hasTestTag(INVEST_SECURITY_TAG)
    private val flow = hasTestTag(INVEST_FLOW_TAG)

    private fun chip(label: String): SemanticsMatcher = hasText(label) and isSelectable() and hasAnyAncestor(entry)
    private fun fieldRow(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and hasAnyAncestor(entry)
    private fun row(container: SemanticsMatcher, vararg texts: String): SemanticsMatcher =
        texts.map { hasText(it) }.reduce { a, b -> a and b } and hasClickAction() and hasAnyAncestor(container)

    private fun digits(text: String) {
        for (c in text) h.tap("键盘 $c", hasText(c.toString()) and hasClickAction() and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG)))
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun openNew() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
        h.see("标的读出来了", chip("测试ETF"))
    }

    private fun recordDividend(id: Long) {
        openNew()
        h.tap("分红", chip("分红"))
        h.see("默认份额", chip("份额") and isSelected())
        h.tap("现金", chip("现金"))
        scrollTap("测试ETF", chip("测试ETF"))
        h.see("到账金额", fieldRow("到账金额"))
        digits("30")
        h.tap("保存", tappable("保存"))
        h.until("库里一笔") { rows(id).size == 1 }
    }

    @Test
    fun `W1 a cash dividend recorded in the UI shows on every page`() {
        val id = seed()
        openNew()
        h.tap("分红", chip("分红"))
        h.see("默认份额", chip("份额") and isSelected())
        h.tap("现金", chip("现金"))
        h.see("现金选中", chip("现金") and isSelected())
        h.see("分红页签仍选中", chip("分红") and isSelected())
        h.see("到账金额", fieldRow("到账金额"))
        for (gone in listOf("数量", "成交价", "手续费", "多得份额", "合计", "分红不花钱")) {
            assertEquals("现金分红页不该有“$gone”", 0, h.count(hasText(gone, substring = true) and hasAnyAncestor(entry)))
        }
        scrollTap("测试ETF", chip("测试ETF"))
        digits("30")
        h.tap("保存", tappable("保存"))
        h.until("库里一笔") { rows(id).size == 1 }
        assertEquals(listOf("CASH_DIVIDEND|0|0|0|3000"), rows(id))

        h.see("总览", INVEST_OVERVIEW)
        val portfolio = hasText("组合A") and hasText("目标", substring = true) and hasClickAction()
        scrollTap("组合", portfolio)
        h.see("组合页交易记录或已清仓", detail)
        h.tap("交易记录", hasText("交易记录") and isSelectable() and hasAnyAncestor(detail))
        h.see("组合页的行", row(detail, "测试ETF", "现金分红", "+¥30.00"))
        h.tap("已清仓", hasText("已清仓") and isSelectable() and hasAnyAncestor(detail))
        h.tap("已清仓里的标的", row(detail, "测试ETF", "最后分红 12月11日"))
        h.see("标的页", securityPage)
        h.see("标的页的行", row(securityPage, "现金分红", "+¥30.00"))
        back()
        back()
        h.tap("流水", hasText("流水") and isSelectable())
        h.see("流水的行", row(flow, "测试ETF", "现金分红 · 组合A", "+¥30.00"))
        h.tap("总览页签", hasText("总览") and isSelectable())
        scrollTap("构成", hasText("构成 ›") and hasClickAction())
        h.see("构成页", hasTestTag(INVEST_CASH_BREAKDOWN_TAG))
        h.see("现金分红一行", hasText("现金分红"))
        h.see("金额", hasText("+30.00"))
    }

    @Test
    fun `W2 G3 editing shows cash selected and it can be turned into a buy`() {
        val id = seed()
        recordDividend(id)
        h.see("总览", INVEST_OVERVIEW)
        h.tap("流水", hasText("流水") and isSelectable())
        h.tap("那一笔", row(flow, "测试ETF", "+¥30.00"))
        h.see("记一笔页", entry)
        h.see("现金选中", chip("现金") and isSelected())
        h.see("分红页签选中", chip("分红") and isSelected())
        h.see("金额带出来", fieldRow("到账金额") and hasText("30.00"))

        // 已经在现金上时再点“分红”页签，还是现金、金额不丢
        h.tap("分红", chip("分红"))
        h.see("还是现金", chip("现金") and isSelected())
        h.see("金额还在", fieldRow("到账金额") and hasText("30.00"))

        h.tap("买入", chip("买入"))
        digits("2")
        scrollTap("成交价", fieldRow("成交价"))
        digits("5")
        h.tap("保存", tappable("保存"))
        h.until("改成买入") { rows(id) == listOf("BUY|200000000|500000000|0|1000") }
    }
}
