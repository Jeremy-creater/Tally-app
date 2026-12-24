package app.tally.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.Tone
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.SELL
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.RateResult
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.savedId
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerContainer
import app.tally.ui.invest.INVEST_PORTFOLIO_DETAIL_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_EDITOR_TAG
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import app.tally.ui.invest.InvestTone
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * WI-15：投资账本总览页（PRD F12-7/F12-11，效果图 ④ ⑯）。数字规则在 core（M7-5.x）里测，
 * 这里只按例子看屏幕上写的是不是那些值。全部假数据（测试矩阵里的 FOUR）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestOverviewTest {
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

    private fun invest(base: InvestCurrency = CNY): Long {
        val id = runBlocking {
            (h.hub.create(LedgerType.INVESTMENT, "投资", baseCurrency = base.code) as LedgerCreateResult.Created).id
        }
        h.switchTo(id)
        return id
    }

    private suspend fun LedgerContainer.trade(type: TradeType, securityId: Long, qty: String, price: String, fee: String = "0", at: Long) =
        savedId(invest.saveTrade(TradeDraft(type, securityId, qty, price, fee, at)))

    /** 矩阵里的假数据 FOUR（同 M7-10.13），[usdRate] 为假时不填美元汇率。 */
    private fun seedFour(id: Long, usdRate: Boolean = true) = h.on(id) { l ->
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

        h.files.now = UiFixture.at(2026, 12, 8, 9, 0)
        priceId(l.invest.enterPrice(btc, 9_000_000_000_000))
        h.files.now = UiFixture.at(2026, 12, 9, 21, 0)
        priceId(l.invest.enterPrice(msft, 44_680_000_000))
        h.files.now = UiFixture.at(2026, 12, 10, 20, 0)
        priceId(l.invest.enterPrice(etf, 408_600_000))
        h.files.now = now

        if (usdRate) assertEquals(RateResult.Ok, l.invest.setRate(USD, 7_200_000))
        assertEquals(RateResult.Ok, l.invest.setRate(USDT, 7_100_000))
    }

    // ---------- 界面 ----------

    private fun text(vararg texts: String): SemanticsMatcher = texts.map { hasText(it) }.reduce { a, b -> a and b }

    /** 组合行：整行可点，名字、市值、占比和盈亏在一起。 */
    private fun row(vararg texts: String): SemanticsMatcher = text(*texts) and hasClickAction()

    /** 不能点的一格（首页卡里的指标、图例、各币种合计）。 */
    private fun cell(vararg texts: String): SemanticsMatcher = text(*texts) and !hasClickAction()

    private fun seeAll(vararg matchers: Pair<String, SemanticsMatcher>) {
        for ((what, m) in matchers) h.see(what, m)
    }

    private fun open() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** 写着 [value] 的那个文字节点上标的涨跌。 */
    private fun toneOf(value: String): Tone? {
        h.see(value, hasText(value))
        return rule.onNode(hasText(value), useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(InvestTone)
    }

    @Test
    fun `M7-15_01 the FOUR ledger shows the hero, legend, rows and per-currency totals`() {
        val id = invest()
        seedFour(id)
        open()

        seeAll(
            "总资产标题" to hasText("总资产 · 折合人民币"),
            "总资产" to hasText("¥223,839.20"),
            "浮动盈亏" to cell("浮动盈亏", "+21,131.79"),
            "收益率" to cell("收益率", "+10.42%"),
            "今年已实现" to cell("今年已实现", "+6,322.12"),
            "现价时间" to hasText("现价更新于 12月8日 09:00 · 部分未填"),
            "圆环标题" to hasText("4 个组合"),
            "圆环总额" to hasText("¥22.4万"),
        )
        // M8 需求变了（原来是“下一版才有”，断言 0 个）：批量更新现价已经做了，有持仓时首页卡上有一个入口（D20、PRD F13-12）
        assertEquals("首页卡上有批量更新现价的入口", 1, h.count(hasText("去更新", substring = true)))
        assertEquals("汇率都填了，没有提示", 0, h.count(hasText("未计入", substring = true)))

        seeAll(
            "图例 组合A" to cell("组合A", "54.8%"),
            "图例 组合B" to cell("组合B", "28.7%"),
            "图例 组合C" to cell("组合C", "15.7%"),
            "图例 组合D" to cell("组合D", "0.8%"),
            "组合A 行" to row("组合A", "CNY", "实际 55% · 目标 35%", "¥122,580.00", "+5,220.00 · +4.45%"),
            "组合B 行" to row("组合B", "USD", "实际 29% · 目标 40%", "$8,936.00", "+1,434.00 · +19.11%"),
            "组合C 行" to row("组合C", "USDT", "实际 16% · 目标 20%", "₮4,950.00", "+787.40 · +18.92%"),
            "组合D 行" to row("组合D", "USDT", "实际 1% · 目标 5%", "₮250.00", "−0.50 · −0.20%"),
            "人民币合计" to cell("CNY", "¥122,580.00"),
            "美元合计" to cell("USD", "$8,936.00", "参考汇率 7.20"),
            "USDT 合计" to cell("USDT", "₮5,200.00", "参考汇率 7.10"),
        )
        assertEquals("本位币那一格不写汇率", 0, h.count(cell("CNY", "参考汇率 1.00")))

        rule.onNode(hasText("按组合") and isSelectable()).assertIsSelected()
        scrollTap("按币种", hasText("按币种") and isSelectable())
        seeAll(
            "图例 CNY" to cell("CNY", "54.8%"),
            "图例 USD" to cell("USD", "28.7%"),
            "图例 USDT" to cell("USDT", "16.5%"),
        )
        rule.onNode(hasText("按币种") and isSelectable()).assertIsSelected()
        assertEquals("按币种时不再有组合图例", 0, h.count(cell("组合A", "54.8%")))
    }

    @Test
    fun `M7-15_02 a missing USD rate shows the banner, a dash and a total without USD`() {
        val id = invest()
        seedFour(id, usdRate = false)
        open()

        seeAll(
            "提示" to hasText("未计入：USD（没填参考汇率）"),
            "标题写明不含美元" to hasText("总资产 · 折合人民币（不含美元组合）"),
            "总资产" to hasText("¥159,500.00"),
            "浮动盈亏" to cell("浮动盈亏", "+10,806.99"),
            "收益率" to cell("收益率", "+7.27%"),
            "组合B 行" to row("组合B", "实际 — · 目标 40%", "$8,936.00"),
            "组合B 图例" to cell("组合B", "—"),
            "美元合计照常列出" to cell("USD", "$8,936.00", "没填参考汇率"),
        )

        scrollTap("去填", hasText("去填", substring = true) and hasClickAction())
        h.see("到了设置页", hasTestTag(INVEST_SETTINGS_TAG))
        h.see("美元汇率的输入框", hasSetTextAction() and hasText("1 USD = ? CNY", substring = true))
    }

    @Test
    fun `M7-15_03 gains are up, losses down, and zero is flat without a sign`() {
        val id = invest()
        seedFour(id)
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("持平", CNY))
            val s = okId(l.invest.createSecurity(p, "持平标的"))
            l.trade(BUY, s, "100", "1.00", at = UiFixture.at(2026, 12, 1, 10, 0))
            priceId(l.invest.enterPrice(s, 100_000_000))
        }
        open()

        assertEquals(Tone.UP, toneOf("+5,220.00 · +4.45%"))
        assertEquals(Tone.DOWN, toneOf("−0.50 · −0.20%"))
        assertEquals(Tone.FLAT, toneOf("0.00 · 0.00%"))
        val flat = rule.onNode(hasText("0.00 · 0.00%"), useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString { it.text }
        assertFalse(flat, flat.contains('+') || flat.contains('−'))
        // 首页卡里的盈亏和收益率也按涨跌标
        assertEquals(Tone.UP, toneOf("+21,131.79"))
    }

    @Test
    fun `M7-15_04 an empty ledger offers to create a portfolio and opens the editor`() {
        invest(base = USD)
        open()

        h.tap("先建一个组合", tappable("先建一个组合"))
        h.see("新建组合页", hasTestTag(INVEST_PORTFOLIO_EDITOR_TAG))
        seeAll(
            "名字" to (hasSetTextAction() and hasText("名字")),
            "币种" to hasText("币种"),
            "保存" to tappable("保存"),
        )
        // 币种默认是这本账本的本位币
        h.see("默认美元", hasText("美元 USD") and isSelectable())
        rule.onNode(hasText("美元 USD") and isSelectable()).assertIsSelected()
    }

    @Test
    fun `M7-15_05 tapping a portfolio opens its detail and back returns to the overview`() {
        val id = invest()
        seedFour(id)
        open()

        scrollTap("组合C", row("组合C", "₮4,950.00"))
        val detail = hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG)
        h.see("组合详情", detail)
        h.see("详情里是这个组合", hasText("组合C"))
        h.see("币种标签", hasText("USDT") and hasAnyAncestor(detail))
        h.see("市值", cell("市值（USDT）", "4,950.00") and hasAnyAncestor(detail))
        rule.onNode(hasText("持仓") and isSelectable()).assertIsSelected()
        assertEquals("总览不在了", 0, h.count(INVEST_OVERVIEW))

        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        h.see("返回回到总览", INVEST_OVERVIEW)
        assertEquals(0, h.count(detail))
    }

    @Test
    fun `M7-15_06 the return is a dash when net invested is not positive`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合甲", CNY))
            val s = okId(l.invest.createSecurity(p, "测试甲"))
            l.trade(BUY, s, "100", "10", at = UiFixture.at(2026, 12, 1, 10, 0))
            l.trade(SELL, s, "50", "24", at = UiFixture.at(2026, 12, 2, 10, 0))
            priceId(l.invest.enterPrice(s, 1_600_000_000))
        }
        open()

        seeAll(
            "浮动盈亏" to cell("浮动盈亏", "+1,000.00"),
            "收益率不显示" to cell("收益率", "—"),
            "组合行" to row("组合甲", "+1,000.00 · —", "实际 100% · 没设目标"),
            "现价都填了" to hasText("现价更新于 12月11日 10:00"),
        )
    }

    @Test
    fun `M7-15_06 r3 realized this year follows the ledger clock`() {
        val id = invest()
        seedFour(id)
        h.files.now = UiFixture.at(2027, 2, 1, 10, 0)
        open()

        h.see("2027 年还没有已实现", cell("今年已实现", "0.00"))
        h.see("总资产不变", hasText("¥223,839.20"))
        assertEquals(0, h.count(hasText("+6,322.12")))
    }

    @Test
    fun `a read failure shows a message instead of crashing and retry reads again`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合甲", CNY))
            val s = okId(l.invest.createSecurity(p, "测试甲"))
            l.trade(BUY, s, "100", "10", at = UiFixture.at(2026, 12, 1, 10, 0))
            // 绕过仓库的检查写一笔卖超的假数据：读快照时重放不通，会抛异常
            l.db.openHelper.writableDatabase.execSQL(
                "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) " +
                    "VALUES ($s, 'SELL', ${UiFixture.at(2026, 12, 2, 10, 0)}, 50000000000, 100000000, 0, 50000, '坏数据')",
            )
        }
        open()

        h.see("读不出时的提示", hasText("读取数据出错，总览暂时显示不了"))
        assertEquals("不显示算不出来的总资产", 0, h.count(hasText("总资产", substring = true)))

        h.on(id) { l -> l.db.openHelper.writableDatabase.execSQL("DELETE FROM invest_trade WHERE note = '坏数据'") }
        h.tap("重试", tappable("重试"))
        h.see("重试后显示总资产", hasText("¥1,000.00") and !hasClickAction())
        assertEquals(0, h.count(hasText("读取数据出错，总览暂时显示不了")))
    }
}
