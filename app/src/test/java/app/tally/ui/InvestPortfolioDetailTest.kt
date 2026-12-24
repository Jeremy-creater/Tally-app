package app.tally.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.Tone
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.RateResult
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.ledger.LedgerContainer
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_DETAIL_TAG
import app.tally.ui.invest.INVEST_SECURITY_TAG
import app.tally.ui.invest.INVEST_TIME_CHIP_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import app.tally.ui.invest.InvestTone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * WI-16：组合详情页（PRD F12-8/F12-11，效果图 ⑤ ⑪）。汇总的数字规则在 core（M7-4.x）里测，
 * 这里只按例子看屏幕上写的是不是那些值，以及从这里改、删交易之后页面有没有跟着重算。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestPortfolioDetailTest {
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

    private fun invest(): Long {
        val id = h.create("投资", type = LedgerType.INVESTMENT)
        h.switchTo(id)
        return id
    }

    private suspend fun LedgerContainer.trade(type: TradeType, securityId: Long, qty: String, price: String, fee: String = "0", at: Long) =
        savedId(invest.saveTrade(TradeDraft(type, securityId, qty, price, fee, at)))

    private class Etf(val ledger: Long, val buy300: Long)

    /**
     * M7-16.01 的“组合A”。示例板ETF 故意建在前面（手动排序靠前），市值却小，应该排在后面；
     * 纳指ETF 只建了标的，没有交易。
     */
    private fun seedEtf(): Etf {
        val id = invest()
        val buy = h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val cyb = okId(l.invest.createSecurity(p, "示例板ETF", "159009"))
            val hs = okId(l.invest.createSecurity(p, "沪深300ETF", "510300"))
            okId(l.invest.createSecurity(p, "纳指ETF", "513100"))
            val first = l.trade(BUY, hs, "30000", "3.912", at = UiFixture.at(2026, 3, 2, 10, 0))
            l.trade(BUY, cyb, "10000", "2.000", at = UiFixture.at(2026, 4, 1, 10, 0))
            priceId(l.invest.enterPrice(hs, 408_600_000))
            first
        }
        return Etf(id, buy)
    }

    /** 矩阵里的假数据 FOUR（同 M7-10.13、M7-15）。 */
    private fun seedFour() {
        val id = invest()
        h.on(id) { l ->
            val p1 = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val p2 = okId(l.invest.createPortfolio("组合B", USD, 40))
            val p3 = okId(l.invest.createPortfolio("组合C", USDT, 20))
            val p4 = okId(l.invest.createPortfolio("组合D", USDT, 5))

            val etf = okId(l.invest.createSecurity(p1, "沪深300ETF", "510300"))
            val msft = okId(l.invest.createSecurity(p2, "微软", "MSFT"))
            val aapl = okId(l.invest.createSecurity(p2, "苹果", "AAPL"))
            okId(l.invest.createSecurity(p2, "谷歌", "GOOGL"))
            val btc = okId(l.invest.createSecurity(p3, "比特币", "BTC"))
            val testa = okId(l.invest.createSecurity(p4, "TESTA", "TESTA"))

            l.trade(BUY, etf, "30000", "3.912", at = UiFixture.at(2026, 3, 2, 10, 0))
            l.trade(BUY, msft, "30", "400", "1.00", UiFixture.at(2026, 2, 10, 10, 0))
            l.trade(SELL, msft, "10", "450", "1.00", UiFixture.at(2026, 11, 20, 10, 0))
            l.trade(BUY, aapl, "20", "200", at = UiFixture.at(2025, 6, 1, 10, 0))
            l.trade(SELL, aapl, "10", "210", at = UiFixture.at(2025, 12, 31, 23, 59))
            l.trade(SELL, aapl, "10", "220", at = UiFixture.at(2026, 1, 1, 0, 30))
            l.trade(BUY, btc, "0.03", "76900", "1.20", UiFixture.at(2026, 1, 15, 10, 0))
            l.trade(BUY, btc, "0.04", "80500", "1.20", UiFixture.at(2026, 4, 1, 10, 0))
            l.trade(SELL, btc, "0.015", "91200", "1.20", UiFixture.at(2026, 10, 8, 10, 0))
            l.trade(BUY, testa, "1000", "0.25", "0.50", UiFixture.at(2026, 11, 1, 10, 0))

            priceId(l.invest.enterPrice(btc, 9_000_000_000_000))
            priceId(l.invest.enterPrice(msft, 44_680_000_000))
            priceId(l.invest.enterPrice(etf, 408_600_000))

            assertEquals(RateResult.Ok, l.invest.setRate(USD, 7_200_000))
            assertEquals(RateResult.Ok, l.invest.setRate(USDT, 7_100_000))
        }
    }

    /** id|类型|数量|价格。 */
    private fun rows(id: Long): List<String> = h.on(id) { l ->
        l.db.rawRows("SELECT id, type, qtyE8, priceE8 FROM invest_trade ORDER BY id")
    }

    // ---------- 界面 ----------

    private val detail = hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG)
    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)
    private val securityPage = hasTestTag(INVEST_SECURITY_TAG)

    private fun text(vararg texts: String): SemanticsMatcher = texts.map { hasText(it) }.reduce { a, b -> a and b }

    /** 详情页里可点的一行（持仓、交易、已清仓、还没有交易）。 */
    private fun row(vararg texts: String): SemanticsMatcher = text(*texts) and hasClickAction() and hasAnyAncestor(detail)

    /** 头部卡片里的一格。 */
    private fun cell(vararg texts: String): SemanticsMatcher = text(*texts) and !hasClickAction() and hasAnyAncestor(detail)

    private fun tab(name: String): SemanticsMatcher = hasText(name) and isSelectable() and hasAnyAncestor(detail)

    private fun seeAll(vararg matchers: Pair<String, SemanticsMatcher>) {
        for ((what, m) in matchers) h.see(what, m)
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun top(m: SemanticsMatcher): Float = rule.onNode(m).fetchSemanticsNode().positionInRoot.y

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** 打开 App，从总览点进组合 [name]。 */
    private fun openDetail(name: String) {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        enter(name)
    }

    private fun enter(name: String) {
        val portfolio = hasText(name) and hasText("目标", substring = true) and hasClickAction()
        h.see("总览上的 $name", portfolio)
        rule.onNode(portfolio).performScrollTo().performClick()
        rule.waitForIdle()
        h.see("组合详情", detail)
    }

    private fun showTab(name: String) {
        h.tap("页签 $name", tab(name))
        rule.onNode(tab(name)).assertIsSelected()
    }

    private fun key(label: String): SemanticsMatcher =
        hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))

    private fun digits(text: String) {
        for (c in text) h.tap("键盘 $c", key(c.toString()))
    }

    private fun erase(times: Int) {
        val backspace = hasContentDescription("退格") and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))
        repeat(times) { h.tap("退格", backspace) }
    }

    private fun fieldRow(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and hasAnyAncestor(entry)

    // ---------- 用例 ----------

    @Test
    fun `M7-16_01 holdings are ordered by market value and show quantity, cost, price and return`() {
        seedEtf()
        openDetail("组合A")

        // 页面外框先出来，页签要等数据读完才画：等它出来再查（不等时全量里偶发找不到“持仓”）
        h.see("详情页签", tab("持仓"))
        rule.onNode(tab("持仓")).assertIsSelected()
        // PRD F15：持仓改成表格后，数量、成本、现价各占一格，不再是一行“数量 · 成本 · 现价”文字；“N 个标的”一行也随改版去掉
        val hs = row("沪深300ETF", "510300", "30,000", "3.912", "4.086", "122,580.00", "+4.45%")
        val cyb = row("示例板ETF", "159009", "10,000", "2.000", "用成交价", "20,000.00", "0.00%")
        seeAll(
            "沪深300ETF 行" to hs,
            "示例板ETF 行" to cyb,
            "还没有交易" to hasText("还没有交易"),
            "纳指ETF 行" to row("纳指ETF", "513100", "建了标的，还没买"),
        )
        assertTrue("市值大的排在前面", top(hs) < top(cyb))
        assertTrue("还没有交易放在最下面", top(cyb) < top(row("纳指ETF", "建了标的，还没买")))
        assertEquals("填过现价的不标“用成交价”", 0, h.count(row("沪深300ETF", "用成交价")))
        assertEquals("清仓的不在持仓里", 0, h.count(hasText("最后卖出", substring = true)))
    }

    @Test
    fun `M7-16_02 selling the rest moves the security to the closed tab with its realized profit`() {
        seedEtf()
        openDetail("组合A")
        h.see("卖之前已实现是 0", cell("已实现盈亏", "0.00"))

        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
        scrollTap("示例板ETF", hasText("示例板ETF") and isSelectable() and hasAnyAncestor(entry))
        h.tap("卖出", hasText("卖出") and isSelectable())
        digits("10000")
        scrollTap("成交价", fieldRow("成交价"))
        digits("2.100")
        h.tap("保存", tappable("保存"))

        h.see("回到组合详情", detail)
        h.see("已实现盈亏更新了", cell("已实现盈亏", "+1,000.00"))
        h.see("还剩沪深300ETF 一个标的", row("沪深300ETF", "510300")) // PRD F15：不再有“N 个标的”一行
        assertEquals("持仓里没有示例板ETF了", 0, h.count(hasText("示例板ETF")))

        showTab("已清仓")
        h.see("已清仓里有它", row("示例板ETF", "159009", "最后卖出 12月11日", "已实现", "+1,000.00"))
        assertEquals("还在持仓的不在已清仓里", 0, h.count(hasText("沪深300ETF")))
        assertEquals("没交易的不在已清仓里", 0, h.count(hasText("纳指ETF")))
    }

    @Test
    fun `M7-16_03 tapping a trade opens it prefilled, and editing then deleting recompute the detail`() {
        val etf = seedEtf()
        openDetail("组合A")
        showTab("交易记录")

        h.tap("沪深300ETF 的买入", row("沪深300ETF", "30,000 × 3.912"))
        h.see("记一笔页", entry)
        seeAll(
            "数量" to (fieldRow("数量") and hasText("30,000")),
            "成交价" to (fieldRow("成交价") and hasText("3.912")),
            "时间" to (hasTestTag(INVEST_TIME_CHIP_TAG) and hasText("3月2日 10:00")),
            "删除" to tappable("删除"),
        )
        for (type in listOf("买入", "卖出", "分红")) rule.onNode(hasText(type) and isSelectable()).assertIsEnabled()
        rule.onNode(hasText("买入") and isSelectable()).assertIsSelected()
        val fee = rule.onNode(fieldRow("手续费")).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }
        assertTrue("手续费应该是空的或 0：$fee", fee.removePrefix("手续费").trim() in listOf("", "0"))

        // 数量 30,000 改成 20,000
        erase(5)
        digits("20000")
        h.tap("保存", tappable("保存"))
        h.see("回到组合详情，还在交易记录", row("沪深300ETF", "20,000 × 3.912"))
        rule.onNode(tab("交易记录")).assertIsSelected()
        h.see("市值重算", cell("市值（人民币）", "101,720.00"))
        h.see("净投入重算", cell("净投入", "98,240.00"))
        assertEquals("改的是原来那一笔，没有多记", 2, rows(etf.ledger).size)
        assertEquals("${etf.buy300}|BUY|2000000000000|391200000", rows(etf.ledger).first())

        h.tap("改过的买入", row("沪深300ETF", "20,000 × 3.912"))
        h.tap("删除", tappable("删除"))
        h.tap("确认删除", hasText("删除") and hasClickAction() and hasAnyAncestor(isDialog()))
        h.see("回到组合详情", detail)
        h.see("市值只剩示例板", cell("市值（人民币）", "20,000.00"))
        h.see("净投入只剩示例板", cell("净投入", "20,000.00"))
        assertEquals("记录里没有沪深300ETF了", 0, h.count(hasText("沪深300ETF", substring = true)))
        assertEquals(1, rows(etf.ledger).size)
        showTab("持仓")
        h.see("沪深300ETF 回到还没有交易", row("沪深300ETF", "建了标的，还没买"))
    }

    @Test
    fun `M7-16_03b trades are listed newest first with what was paid or received`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val hs = okId(l.invest.createSecurity(p, "沪深300ETF", "510300"))
            val hl = okId(l.invest.createSecurity(p, "红利ETF", "510880"))
            l.trade(BUY, hs, "5000", "4.080", "0.20", UiFixture.at(2026, 12, 10, 9, 30))
            l.trade(BUY, hl, "1000", "3.000", at = UiFixture.at(2025, 10, 15, 10, 20))
            l.trade(SELL, hl, "500", "3.200", "0.50", UiFixture.at(2026, 10, 15, 10, 20))
            l.trade(DIVIDEND, hl, "200", "", "", UiFixture.at(2026, 12, 6, 9, 0))
        }
        openDetail("组合A")
        showTab("交易记录")

        val rows = listOf(
            row("入", "沪深300ETF", "5,000 × 4.080 · 手续费 0.20", "12月10日 09:30", "¥20,400.20"),
            row("红", "红利ETF", "+200 份", "12月6日 09:00", "不花钱"),
            row("出", "红利ETF", "500 × 3.200 · 手续费 0.50", "10月15日 10:20", "¥1,599.50"),
            row("入", "红利ETF", "1,000 × 3.000", "2025年10月15日", "¥3,000.00"),
        )
        rows.forEachIndexed { i, m -> h.see("第 ${i + 1} 条", m) }
        val tops = rows.map(::top)
        assertEquals("新的在上", tops.sorted(), tops)
        assertEquals("没有手续费的不写", 0, h.count(hasText("手续费 0.00", substring = true)))
    }

    @Test
    fun `M7-16_04 the header equals the portfolio summary and closed positions show realized profit`() {
        seedFour()
        openDetail("组合B")

        seeAll(
            "组合名" to hasText("组合B"),
            "币种" to hasText("USD"),
            "市值" to cell("市值（美元）", "8,936.00"),
            "浮动盈亏" to cell("浮动盈亏", "+1,434.00"),
            "收益率" to cell("收益率", "+19.11%"),
            "净投入" to cell("净投入", "7,502.00"),
            "已实现盈亏" to cell("已实现盈亏", "+798.67"),
            "占总资产" to cell("占总资产", "28.7%"),
            "目标" to cell("目标", "40%"),
        )
        // PRD F15：这个组合只有微软一只持仓，持仓行的盈亏金额也是 +1,434.00，所以头部那一格取第一个、不看可点的持仓行
        h.see("盈亏标涨", hasText("+1,434.00") and !hasClickAction())
        assertEquals(
            Tone.UP,
            rule.onAllNodes(hasText("+1,434.00"), useUnmergedTree = true).fetchSemanticsNodes().first().config.getOrNull(InvestTone),
        )
        showTab("已清仓")
        h.see("苹果", row("苹果", "AAPL", "最后卖出 1月1日", "已实现", "+300.00"))
    }

    @Test
    fun `M7-16_04b a portfolio left out for a missing rate shows a dash for its share and target`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("港股", HKD, null))
            val s = okId(l.invest.createSecurity(p, "测试港股"))
            l.trade(BUY, s, "100", "10", at = UiFixture.at(2026, 12, 1, 10, 0))
        }
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        scrollTap("港股", hasText("港股") and hasText("没设目标", substring = true) and hasClickAction())

        h.see("市值照样按组合币种显示", cell("市值（港币）", "1,000.00"))
        h.see("占比显示不出来", cell("占总资产", "—"))
        h.see("没设目标", cell("目标", "—"))
    }

    @Test
    fun `F18-1 the detail page and the overview count cash in the same asset share`() {
        val id = invest()
        h.on(id) { l ->
            val at = UiFixture.at(2026, 12, 1, 10, 0)
            val a = okId(l.invest.createPortfolio("组合甲", CNY, null))
            val b = okId(l.invest.createPortfolio("组合乙", CNY, null))
            val sa = okId(l.invest.createSecurity(a, "测试甲"))
            val sb = okId(l.invest.createSecurity(b, "测试乙"))
            l.invest.saveCash(CashDraft(CashKind.IN, CNY, "8000", at, "", ""))
            l.trade(BUY, sa, "300", "10", at = at)
            l.trade(BUY, sb, "100", "10", at = at)
        }
        openDetail("组合甲")
        // 持仓 3,000 + 1,000，现金 4,000：甲占 3,000 / 8,000
        h.see("详情页占总资产含现金", cell("占总资产", "37.5%"))
        back()
        h.see("总览甲", hasText("组合甲") and hasText("实际 38%", substring = true) and hasClickAction())
        h.see("总览乙", hasText("组合乙") and hasText("实际 13%", substring = true) and hasClickAction())
    }

    @Test
    fun `tapping a holding opens its security page and back returns to the same tab`() {
        seedEtf()
        openDetail("组合A")

        h.tap("沪深300ETF", row("沪深300ETF", "510300"))
        h.see("标的页", securityPage)
        h.see("是这个标的", hasText("沪深300ETF") and hasAnyAncestor(securityPage))
        assertEquals("详情页不在了", 0, h.count(detail))
        back()
        h.see("回到组合详情", detail)
        rule.onNode(tab("持仓")).assertIsSelected()

        showTab("交易记录")
        back()
        h.see("再返回回到总览", INVEST_OVERVIEW)
        enter("组合A")
        h.see("重新点进来从持仓开始", row("沪深300ETF", "30,000", "3.912", "4.086")) // PRD F15
        rule.onNode(tab("持仓")).assertIsSelected()
    }

    @Test
    fun `a read failure on the detail page shows a message and retry reads again`() {
        val etf = seedEtf()
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.see("总览读好了", hasText("组合A") and hasText("目标", substring = true) and hasClickAction())
        // 绕过仓库的检查写一笔卖超的假数据：读快照时重放不通，会抛异常
        h.on(etf.ledger) { l ->
            l.db.openHelper.writableDatabase.execSQL(
                "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) " +
                    "SELECT securityId, 'SELL', ${UiFixture.at(2026, 12, 2, 10, 0)}, 9000000000000, 100000000, 0, 9000000, '坏数据' " +
                    "FROM invest_trade WHERE id = ${etf.buy300}",
            )
        }
        enter("组合A")

        h.see("读不出时的提示", hasText("读取数据出错，这个组合暂时显示不了"))
        assertEquals("不显示算不出来的数", 0, h.count(hasText("市值", substring = true)))

        h.on(etf.ledger) { l -> l.db.openHelper.writableDatabase.execSQL("DELETE FROM invest_trade WHERE note = '坏数据'") }
        h.tap("重试", tappable("重试"))
        h.see("重试后显示市值", cell("市值（人民币）", "142,580.00"))
        assertEquals(0, h.count(hasText("读取数据出错", substring = true)))
    }
}
