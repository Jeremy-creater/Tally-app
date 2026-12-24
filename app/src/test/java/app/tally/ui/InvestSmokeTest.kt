package app.tally.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.OverviewBuilder
import app.tally.core.invest.SellRealized
import app.tally.data.invest.InvestSnapshot
import app.tally.data.invest.investDump
import app.tally.data.invest.rawRows
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_CHIP_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_DETAIL_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_EDITOR_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_OPTION_TAG
import app.tally.ui.invest.INVEST_SECURITY_TAG
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import app.tally.ui.invest.INVEST_TIME_CHIP_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 投资账本冒烟（M7-19.01）：全新安装、真文件、真 MainActivity，全程只点界面，不往库里预先写任何东西
 * （只把时钟和时区换成测试用的）。生活账本记 30.00 → 建投资账本 → 两个组合和美元参考汇率 → 两个标的 →
 * 买、补录更早的买、卖、分红、填现价、美元买入 → 切账本、进程重开。期望值是手算的。全部假数据。
 * 屏幕上的交易时间用日期选择器选（选择器里的钟点默认是时钟的 10:00，直接确定）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestSmokeTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)
    private val now = UiFixture.at(2026, 12, 11, 10, 0)

    /** 投资账本是第二本账本。 */
    private val ledger = 2L
    private val db = "ledger_2.db"

    @Before
    fun setUp() {
        h.setUp()
        h.files.now = now
    }

    @After
    fun tearDown() = h.tearDown()

    // ---------- 界面 ----------

    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)
    private val timeChip = hasTestTag(INVEST_TIME_CHIP_TAG)
    private val portfolioChip = hasTestTag(INVEST_PORTFOLIO_CHIP_TAG)
    private val option = hasTestTag(INVEST_PORTFOLIO_OPTION_TAG)
    private val settings = hasTestTag(INVEST_SETTINGS_TAG)
    private val detail = hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG)
    private val page = hasTestTag(INVEST_SECURITY_TAG)
    private val keypad = hasTestTag(INVEST_KEYPAD_TAG)

    private fun text(vararg texts: String): SemanticsMatcher = texts.map { hasText(it) }.reduce { a, b -> a and b }

    /** 总览首页卡、图例里不能点的一格。 */
    private fun cell(vararg texts: String): SemanticsMatcher = text(*texts) and !hasClickAction()

    /** 总览上的一个组合行。 */
    private fun row(vararg texts: String): SemanticsMatcher = text(*texts) and hasClickAction()

    private fun pageCell(vararg texts: String): SemanticsMatcher = text(*texts) and hasAnyAncestor(page)

    private fun inDialog(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and hasAnyAncestor(isDialog())

    private fun key(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and hasAnyAncestor(keypad)

    private fun digits(value: String) {
        for (c in value) h.tap("键盘 $c", key(c.toString()))
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun type(label: String, value: String) {
        val field = hasSetTextAction() and hasText(label, substring = true)
        h.see("$label 框", field)
        rule.onNode(field).performTextReplacement(value)
        rule.waitForIdle()
    }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun addPortfolio(name: String, currencyLabel: String) {
        scrollTap("新建组合", tappable("＋ 新建组合"))
        h.see("新建组合页", hasTestTag(INVEST_PORTFOLIO_EDITOR_TAG))
        type("名字", name)
        h.tap("币种 $currencyLabel", tappable(currencyLabel))
        h.tap("保存", tappable("保存"))
        h.see("列表里的 $name", hasText(name) and hasClickAction() and hasAnyAncestor(settings))
    }

    private fun openEntry() {
        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
    }

    private fun pickPortfolio(name: String) {
        h.tap("组合按钮", portfolioChip)
        h.tap("选 $name", option and hasText(name))
        h.see("选中 $name", portfolioChip and hasText(name))
    }

    private fun securityChip(name: String): SemanticsMatcher = hasText(name) and isSelectable() and hasAnyAncestor(entry)

    private fun addSecurity(portfolio: String, name: String, code: String) {
        pickPortfolio(portfolio)
        scrollTap("新标的", tappable("＋ 新标的"))
        type("名称", name)
        type("代码", code)
        h.tap("添加", tappable("添加"))
        h.see("标的 $name", securityChip(name))
    }

    /** 在日期选择器里选 [day]（如 "December 1, 2026"），钟点保持默认。 */
    private fun pickDate(day: String, previousMonth: Boolean, shown: String) {
        h.tap("时间按钮", timeChip)
        if (previousMonth) h.tap("上一个月", hasContentDescription("Change to previous month") and hasClickAction())
        h.tap("日期 $day", hasText(day, substring = true) and hasClickAction())
        h.tap("日期确定", inDialog("确定"))
        h.tap("时间确定", inDialog("确定"))
        h.see("时间按钮 $shown", timeChip and hasText(shown))
    }

    /** 从总览记一笔；[day] 为 null 时不动时间（就是现在）。 */
    private fun record(
        type: String,
        portfolio: String,
        security: String,
        qty: String,
        price: String?,
        fee: String?,
        day: String,
        shown: String,
        previousMonth: Boolean = false,
    ) {
        val before = h.files.count(db, "invest_trade")
        openEntry()
        h.tap(type, hasText(type) and isSelectable())
        pickPortfolio(portfolio)
        scrollTap(security, securityChip(security))
        pickDate(day, previousMonth, shown)
        digits(qty)
        if (price != null) {
            scrollTap("成交价那一行", hasText("成交价") and hasClickAction())
            digits(price)
        }
        if (fee != null) {
            scrollTap("手续费那一行", hasText("手续费") and hasClickAction())
            digits(fee)
        }
        h.tap("保存", tappable("保存"))
        h.until("库里多一笔") { h.files.count(db, "invest_trade") == before + 1 }
        h.see("回到总览", INVEST_OVERVIEW)
    }

    /** 总览上现在写着的全部文字（按界面顺序）。 */
    private fun overviewTexts(): List<String> =
        rule.onAllNodes(hasAnyAncestor(INVEST_OVERVIEW), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun assertOverview() {
        h.see("总资产", hasText("¥153,423.00"))
        for ((what, m) in listOf(
            "浮动盈亏" to cell("浮动盈亏", "+7,855.10"),
            "收益率" to cell("收益率", "+5.40%"),
            "今年已实现" to cell("今年已实现", "+1,319.47"),
            "现价时间" to hasText("现价更新于 12月11日 10:00 · 部分未填"),
            "图例 组合A" to cell("组合A", "81.2%"),
            "图例 组合B" to cell("组合B", "18.8%"),
            "组合A 行" to (row("组合A", "¥124,623.00") and hasText("实际 81%", substring = true)),
            "组合B 行" to (row("组合B", "$4,000.00") and hasText("实际 19%", substring = true)),
        )) {
            h.see(what, m)
        }
        assertEquals("汇率填了，没有缺汇率提示", 0, h.count(hasText("未计入", substring = true)))
    }

    private fun snapshot(): InvestSnapshot = h.on(ledger) { l -> l.invest.snapshot() }

    private fun dump(): List<String> = h.on(ledger) { l -> investDump(l.db) }

    /** 标的|类型|时间|数量|价格|手续费|成交额。 */
    private fun tradeRows(): List<String> = h.on(ledger) { l ->
        l.db.rawRows(
            "SELECT s.code, t.type, t.occurredAt, t.qtyE8, t.priceE8, t.fee, t.gross " +
                "FROM invest_trade t JOIN invest_security s ON s.id = t.securityId ORDER BY t.id",
        )
    }

    // ---------- M7-19.01 ----------

    @Test
    fun `M7-19_01 the whole investment flow on real files`() {
        h.launch()
        h.see("首页", homeTab)

        // 生活账本记 30.00
        h.tap("记一笔", plusButton)
        h.see("餐饮", tappable("餐饮"))
        for (k in listOf("3", "0")) h.tap("键 $k", tappable(k))
        h.tap("餐饮", tappable("餐饮"))
        h.tap("保存", tappable("保存"))
        h.see("首页支出 30.00", summaryCell("支出", "30.00"))
        assertEquals(listOf(3000L), h.files.cents(TALLY))
        val cashbook = h.files.dump(TALLY)

        // 1. 建投资账本“投资”（人民币）并切过去
        h.tap("账本名 生活账本", ledgerButton("生活账本"))
        h.tap("新建账本", tappable("新建账本"))
        h.see("新建账本页", hasText("账本类型"))
        scrollTap("投资账本", hasText("投资账本") and isSelectable())
        type("名", "投资")
        h.tap("创建", tappable("创建"))
        h.see("切到投资", ledgerButton("投资"))
        h.see("投资总览", INVEST_OVERVIEW)
        assertEquals(listOf("生活账本", "投资"), h.files.ledgerNames())
        assertEquals("CNY", h.files.setting(db, "invest.baseCurrency"))

        // 2. 两个组合，美元参考汇率 7.20
        h.tap("设置", bottomTab("设置"))
        h.see("设置页", settings)
        addPortfolio("组合A", "人民币 CNY")
        addPortfolio("组合B", "美元 USD")
        scrollTap("美元汇率", hasText("1 USD =") and hasClickAction())
        type("1 USD = ? CNY", "7.20")
        h.tap("保存汇率", tappable("保存"))
        h.see("汇率行", hasText("1 USD =") and hasText("7.20 CNY"))

        // 3. 两个标的
        h.tap("总览", bottomTab("总览"))
        h.see("总览", INVEST_OVERVIEW)
        openEntry()
        addSecurity("组合A", "沪深300ETF", "510300")
        addSecurity("组合B", "微软", "MSFT")
        h.tap("返回", hasContentDescription("返回") and hasClickAction())
        h.see("总览", INVEST_OVERVIEW)

        // 4-7. 时钟 12-11 10:00；先记 12-01 的买入，再补录更早的 11-20
        record("买入", "组合A", "沪深300ETF", "30000", "3.912", null, "December 1, 2026", "12月1日 10:00")
        record("买入", "组合A", "沪深300ETF", "5000", "4.080", "0.20", "November 20, 2026", "11月20日 10:00", previousMonth = true)
        record("卖出", "组合A", "沪深300ETF", "5000", "4.200", "0.50", "December 5, 2026", "12月5日 10:00")
        record("分红", "组合A", "沪深300ETF", "500", null, null, "December 6, 2026", "12月6日 10:00")

        // 8. 填现价 4.086
        scrollTap("组合 组合A", hasText("组合A") and hasText("目标", substring = true) and hasClickAction())
        h.see("组合详情", detail)
        scrollTap("沪深300ETF", hasText("沪深300ETF") and hasClickAction() and hasAnyAncestor(detail))
        h.see("标的页", page)
        h.tap("现价", hasText("现价") and hasClickAction() and hasAnyAncestor(page))
        h.see("现价对话框", hasText("填沪深300ETF的现价（人民币）") and hasAnyAncestor(isDialog()))
        digits("4.086")
        h.tap("保存现价", inDialog("保存") and !hasAnyAncestor(keypad))
        h.until("对话框关了") { h.count(isDialog()) == 0 }
        for ((what, m) in listOf(
            "市值" to pageCell("持仓市值（人民币）", "124,623.00"),
            "数量" to pageCell("持仓数量", "30,500"),
            "摊薄成本" to pageCell("摊薄成本", "3.828"),
            "现价" to pageCell("现价", "4.086"),
            "浮动盈亏" to pageCell("浮动盈亏", "+7,862.30"),
            "已实现" to pageCell("已实现", "+1,319.47"),
        )) {
            h.see(what, m)
        }
        back()
        h.see("组合详情", detail)
        back()
        h.see("总览", INVEST_OVERVIEW)

        // 9. 美元买入
        record("买入", "组合B", "微软", "10", "400", "1.00", "December 2, 2026", "12月2日 10:00")

        // 屏幕上的总览
        assertOverview()

        // 库里：六个输入框落成的行
        fun at(month: Int, day: Int) = UiFixture.at(2026, month, day, 10, 0)
        assertEquals(
            listOf(
                "510300|BUY|${at(12, 1)}|3000000000000|391200000|0|11736000",
                "510300|BUY|${at(11, 20)}|500000000000|408000000|20|2040000",
                "510300|SELL|${at(12, 5)}|500000000000|420000000|50|2100000",
                "510300|DIVIDEND|${at(12, 6)}|50000000000|0|0|0",
                "MSFT|BUY|${at(12, 2)}|1000000000|40000000000|100|400000",
            ),
            tradeRows(),
        )

        // 手算的持仓和总览数字
        val before = snapshot()
        val etf = before.portfolios[0].securities.single()
        val position = etf.metrics.position
        assertEquals(3_050_000_000_000L, position.qtyE8)
        assertEquals(11_676_070L, position.netInvestedMinor)
        assertEquals(11_808_017L, position.basisMinor)
        assertEquals(131_947L, position.realizedTotalMinor)
        assertEquals(listOf(SellRealized(3, 131_947)), position.sells)
        assertEquals(12_462_300L, etf.metrics.marketValueMinor)
        assertEquals(786_230L, etf.metrics.plMinor)
        assertEquals(382_821_967L, etf.metrics.dilutedCostE8)

        val msft = before.portfolios[1].securities.single()
        assertEquals(400_100L, msft.metrics.position.netInvestedMinor)
        assertEquals(400_000L, msft.metrics.marketValueMinor)

        val overview = OverviewBuilder.build(before.overviewPortfolios(), before.rates, now, UiFixture.zone)
        assertEquals(InvestCurrency.CNY, overview.base)
        assertEquals(listOf(12_462_300L, 2_880_000L), overview.portfolios.map { it.marketValueBaseMinor })
        assertEquals(15_342_300L, overview.totalMinor)
        assertEquals(14_556_790L, overview.netInvestedMinor) // 11,676,070 + 400,100 × 7.2 = 2,880,720
        assertEquals(785_510L, overview.plMinor)
        assertEquals(540L, overview.returnBp)
        assertEquals(131_947L, overview.realizedThisYearMinor)
        assertEquals(listOf(812, 188), overview.portfolios.map { it.shareMille })

        val texts = overviewTexts()
        val investBefore = dump()

        // 10. 切到生活账本再切回来
        h.switchLedger("投资", "生活账本")
        h.see("生活账本首页支出 30.00", summaryCell("支出", "30.00"))
        h.switchLedger("生活账本", "投资")
        assertOverview()
        assertEquals("切账本后总览一字不变", texts, overviewTexts())

        // 进程重开
        h.restart()
        h.see("重开后还是投资", ledgerButton("投资"))
        assertOverview()
        assertEquals("重开后总览一字不变", texts, overviewTexts())
        assertEquals(before, snapshot())
        assertEquals(investBefore, dump())

        assertEquals("投资账本的任何操作都不动生活账本", cashbook, h.files.dump(TALLY))
    }
}
