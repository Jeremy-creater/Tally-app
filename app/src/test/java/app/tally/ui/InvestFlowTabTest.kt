package app.tally.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.SELL
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.ledger.LedgerContainer
import app.tally.ui.invest.INVEST_FLOW_TAG
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * WI-18：投资账本的流水页（效果图 ⑩）。分组和排序的规则在 core（FlowGroupsTest）里测，
 * 这里按例子看屏幕上写的东西，以及点一笔进去改。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestFlowTabTest {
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

    /** M7-18.01：两个组合、三个月。交易按记账先后依次是 10 月买、11 月买、卖、12 月买 ETF、12 月买 MSFT。 */
    private fun seed(): Long {
        val id = invest()
        h.on(id) { l ->
            val p1 = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val p2 = okId(l.invest.createPortfolio("组合B", USD, 40))
            val etf = okId(l.invest.createSecurity(p1, "沪深300ETF", "510300"))
            val msft = okId(l.invest.createSecurity(p2, "微软", "MSFT"))
            l.trade(BUY, msft, "10", "400", at = UiFixture.at(2026, 10, 15, 10, 0))
            l.trade(BUY, etf, "5000", "4.080", "0.20", UiFixture.at(2026, 11, 20, 10, 0))
            l.trade(SELL, msft, "8", "405.20", at = UiFixture.at(2026, 12, 5, 9, 0))
            l.trade(BUY, etf, "100", "4.000", at = UiFixture.at(2026, 12, 5, 9, 0))
            l.trade(BUY, msft, "1", "446.80", at = UiFixture.at(2026, 12, 10, 21, 0))
        }
        return id
    }

    // ---------- 界面 ----------

    private val flow = hasTestTag(INVEST_FLOW_TAG)
    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)

    private fun text(vararg texts: String): SemanticsMatcher = texts.map { hasText(it) }.reduce { a, b -> a and b }

    private fun row(vararg texts: String): SemanticsMatcher = text(*texts) and hasClickAction() and hasAnyAncestor(flow)

    /** 月份标题：月份和笔数在同一行里。 */
    private fun header(month: String, count: String): SemanticsMatcher =
        text(month, count) and !hasClickAction() and hasAnyAncestor(flow)

    private val anyHeader = hasText("年", substring = true) and hasText("月", substring = true) and
        hasText("笔", substring = true) and hasAnyAncestor(flow)

    private val row4 = arrayOf("入", "微软", "1 × 446.80 · 组合B", "12月10日 21:00", "$446.80")
    private val row3 = arrayOf("入", "沪深300ETF", "100 × 4.000 · 组合A", "12月5日 09:00", "¥400.00")
    private val row2 = arrayOf("出", "微软", "8 × 405.20 · 组合B · 已实现 +41.60", "12月5日 09:00", "$3,241.60")
    private val row1 = arrayOf("入", "沪深300ETF", "5,000 × 4.080 · 组合A", "11月20日 10:00", "¥20,400.20")
    private val row0 = arrayOf("入", "微软", "10 × 400.00 · 组合B", "10月15日 10:00", "$4,000.00")

    private fun top(m: SemanticsMatcher): Float = rule.onNode(m).fetchSemanticsNode().positionInRoot.y

    private fun openFlow() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("流水", bottomTab("流水"))
        h.see("流水页", flow)
    }

    private fun bottomTab(name: String): SemanticsMatcher = hasText(name) and isSelectable()

    private fun inOrder(vararg items: Pair<String, SemanticsMatcher>) {
        for ((what, m) in items) h.see(what, m)
        val tops = items.map { top(it.second) }
        assertEquals("从上到下应该是 ${items.map { it.first }}", tops.sorted(), tops)
        assertEquals("不能叠在一起", tops.size, tops.distinct().size)
    }

    private fun key(label: String): SemanticsMatcher =
        hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))

    private fun digits(text: String) {
        for (c in text) h.tap("键盘 $c", key(c.toString()))
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun fieldRow(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and hasAnyAncestor(entry)

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    // ---------- 用例 ----------

    @Test
    fun `M7-18_01 trades of every portfolio are grouped by month, newest first`() {
        seed()
        openFlow()

        inOrder(
            "12月标题" to header("2026年12月", "3 笔"),
            "微软 12月10日买入" to row(*row4),
            "同一分钟里后记的 ETF 买入" to row(*row3),
            "同一分钟里先记的微软卖出" to row(*row2),
            "11月标题" to header("2026年11月", "1 笔"),
            "11月的 ETF 买入" to row(*row1),
            "10月标题" to header("2026年10月", "1 笔"),
            "10月的微软买入" to row(*row0),
        )
        assertEquals(3, h.count(anyHeader))
        h.see("说明", hasText("买入显示花的钱，卖出显示拿回的钱（都已含手续费）"))
        assertEquals("有交易时不显示空状态", 0, h.count(hasText("还没有交易")))
    }

    @Test
    fun `M7-18_02 a backdated trade lands under the older month`() {
        val id = seed()
        openFlow()
        h.see("原来三个月", header("2026年10月", "1 笔"))

        // 记一笔页默认用现在的时间：把账本时钟拨回 9 月 30 日，点＋，就是补记那天的一笔
        h.files.now = UiFixture.at(2026, 9, 30, 23, 59)
        // 直接造的数据没有“上次用的组合”，记一笔页会默认第一个组合；这里要记在组合B
        h.on(id) { l -> l.invest.rememberPortfolio(l.invest.snapshot().portfolios.first { it.portfolio.name == "组合B" }.portfolio.id) }
        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
        h.see("组合和标的读出来了", hasText("微软") and isSelectable() and hasAnyAncestor(entry))
        h.files.now = now
        scrollTap("微软", hasText("微软") and isSelectable() and hasAnyAncestor(entry))
        digits("2")
        scrollTap("成交价", fieldRow("成交价"))
        digits("390")
        h.tap("保存", tappable("保存"))

        h.see("回到流水", flow)
        inOrder(
            "10月标题" to header("2026年10月", "1 笔"),
            "10月的微软买入" to row(*row0),
            "9月标题" to header("2026年9月", "1 笔"),
            "补记的那一笔" to row("微软", "2 × 390.00 · 组合B", "9月30日 23:59", "$780.00"),
        )
        assertEquals(4, h.count(anyHeader))
        assertEquals(
            listOf("${UiFixture.at(2026, 9, 30, 23, 59)}|BUY|200000000"),
            h.on(id) { l -> l.db.rawRows("SELECT occurredAt, type, qtyE8 FROM invest_trade WHERE priceE8 = 39000000000") },
        )
    }

    @Test
    fun `M7-18_03 an empty ledger says there are no trades`() {
        invest()
        openFlow()

        h.see("空状态", hasText("还没有交易") and hasAnyAncestor(flow))
        assertEquals("没有月份标题", 0, h.count(anyHeader))
        assertEquals("没有那句说明", 0, h.count(hasText("买入显示花的钱", substring = true)))
    }

    @Test
    fun `M7-18_04 tapping a row opens that trade for editing and back returns to the list`() {
        seed()
        openFlow()

        h.tap("微软卖出", row(*row2))
        h.see("记一笔页", entry)
        h.see("数量", fieldRow("数量") and hasText("8"))
        h.see("成交价", fieldRow("成交价") and hasText("405.2"))
        h.see("时间", hasText("12月5日 09:00") and hasAnyAncestor(entry))
        h.see("删除", tappable("删除"))
        rule.onNode(hasText("卖出") and isSelectable()).assertIsSelected()
        for (type in listOf("买入", "卖出", "分红")) rule.onNode(hasText(type) and isSelectable()).assertIsEnabled()

        back()
        h.see("回到流水", row(*row2))
    }

    @Test
    fun `dividends show the added shares and cost nothing, and editing one updates the list`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val s = okId(l.invest.createSecurity(p, "红利ETF", "510880"))
            l.trade(TradeType.DIVIDEND, s, "200", "", "", UiFixture.at(2025, 12, 6, 9, 0))
        }
        openFlow()

        h.see("去年的月份标题", header("2025年12月", "1 笔"))
        val dividend = row("红", "红利ETF", "+200 份 · 组合A", "2025年12月6日", "不花钱")
        h.see("分红行", dividend)

        h.tap("分红行", dividend)
        h.see("记一笔页", entry)
        h.tap("删除", tappable("删除"))
        h.tap("确认删除", hasText("删除") and hasClickAction() and hasAnyAncestor(androidx.compose.ui.test.isDialog()))
        h.see("回到流水，删完是空的", hasText("还没有交易") and hasAnyAncestor(flow))
    }

    @Test
    fun `a sell that loses money says so`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val s = okId(l.invest.createSecurity(p, "沪深300ETF", "510300"))
            l.trade(BUY, s, "100", "5", at = UiFixture.at(2026, 12, 1, 9, 0))
            l.trade(SELL, s, "100", "4", at = UiFixture.at(2026, 12, 2, 9, 0))
        }
        openFlow()

        h.see("亏损带负号", row("沪深300ETF", "100 × 4.000 · 组合A · 已实现 −100.00", "12月2日 09:00", "¥400.00"))
    }

    @Test
    fun `the list keeps its place after opening a trade far down and coming back`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val s = okId(l.invest.createSecurity(p, "沪深300ETF", "510300"))
            for (i in 1..40) l.trade(BUY, s, "$i", "1", at = UiFixture.at(2026, 11, 1, 9, i))
        }
        openFlow()
        val oldest = row("沪深300ETF", "1 × 1.000 · 组合A")
        h.see("最新的一笔", row("沪深300ETF", "40 × 1.000 · 组合A"))
        rule.onNode(hasScrollToNodeAction() and hasAnyAncestor(flow)).performScrollToNode(oldest)
        rule.onNode(oldest).performClick()
        rule.waitForIdle()
        h.see("记一笔页", entry)
        back()
        h.see("还停在最下面", oldest)
    }

    @Test
    fun `a read failure shows a message and retry reads again`() {
        val id = seed()
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.see("总览读好了", hasText("组合A") and hasText("目标", substring = true) and hasClickAction())
        // 绕过仓库的检查写一笔卖超的假数据：读快照时重放不通，会抛异常
        h.on(id) { l ->
            l.db.openHelper.writableDatabase.execSQL(
                "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) " +
                    "SELECT securityId, 'SELL', ${UiFixture.at(2026, 12, 8, 10, 0)}, 9000000000000, 100000000, 0, 9000000, '坏数据' " +
                    "FROM invest_trade LIMIT 1",
            )
        }
        h.tap("流水", bottomTab("流水"))

        h.see("读不出时的提示", hasText("读取数据出错，流水暂时显示不了"))
        assertEquals("不显示读不出的内容", 0, h.count(anyHeader))
        assertEquals("出错不说成没有交易", 0, h.count(hasText("还没有交易")))

        h.on(id) { l -> l.db.openHelper.writableDatabase.execSQL("DELETE FROM invest_trade WHERE note = '坏数据'") }
        h.tap("重试", tappable("重试"))
        h.see("重试后显示流水", header("2026年12月", "3 笔"))
        assertEquals(0, h.count(hasText("读取数据出错", substring = true)))
    }
}
