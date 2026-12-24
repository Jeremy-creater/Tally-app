package app.tally.ui

import android.os.Bundle
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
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
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.investDump
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_DETAIL_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_OPTION_TAG
import app.tally.ui.invest.INVEST_SECURITY_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * WI-17：单个标的页、填现价、改标的（PRD F12-6/F12-8/F12-11，效果图 ⑨ ⑭ ⑮）。全部假数据。
 * 最后几条是记一笔页那一项里要等有了标的页才能查的屏幕数字（M7-14.02、14.06、14.11）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestSecurityTest {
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

    private fun portfolio(id: Long, name: String, currency: InvestCurrency = CNY): Long =
        h.on(id) { l -> okId(l.invest.createPortfolio(name, currency)) }

    private fun security(id: Long, portfolioId: Long, name: String, code: String = ""): Long =
        h.on(id) { l -> okId(l.invest.createSecurity(portfolioId, name, code)) }

    private fun trade(id: Long, securityId: Long, type: TradeType, qty: String, price: String, fee: String, at: Long): Long =
        h.on(id) { l -> savedId(l.invest.saveTrade(TradeDraft(type, securityId, qty, price, fee, at))) }

    private fun price(id: Long, securityId: Long, priceE8: Long) = h.on(id) { l -> priceId(l.invest.enterPrice(securityId, priceE8)) }

    private fun prices(id: Long): List<String> = h.on(id) { l ->
        l.db.rawRows("SELECT securityId, priceE8, enteredAt FROM invest_price ORDER BY id")
    }

    private fun securities(id: Long): List<String> = h.on(id) { l ->
        l.db.rawRows("SELECT id, portfolioId, name, code, marketId, sortOrder FROM invest_security ORDER BY id")
    }

    private fun tradeRows(id: Long): List<String> = h.on(id) { l ->
        l.db.rawRows("SELECT id, securityId, type, qtyE8, priceE8, fee, gross FROM invest_trade ORDER BY id")
    }

    private fun dump(id: Long): List<String> = h.on(id) { l -> investDump(l.db) }

    private class Etf(val ledger: Long, val portfolio: Long, val security: Long)

    /** M7-17.01：510300 买了 30,000 @ 3.912，没填过现价。 */
    private fun seedEtf(): Etf {
        val id = invest()
        val p = portfolio(id, "组合A")
        val s = security(id, p, "沪深300ETF", "510300")
        trade(id, s, BUY, "30000", "3.912", "", UiFixture.at(2026, 3, 2, 10, 0))
        return Etf(id, p, s)
    }

    private class Btc(val ledger: Long, val portfolio: Long, val security: Long, val eth: Long)

    /** 比特币（M7-2.01 的三笔，现价填过两次）+ 以太坊；另有一个美元组合。 */
    private fun seedBtc(): Btc {
        val id = invest()
        val p = portfolio(id, "组合C", USDT)
        val s = security(id, p, "比特币", "BTC")
        val eth = security(id, p, "以太坊", "ETH")
        portfolio(id, "组合B", USD)
        trade(id, s, BUY, "0.03", "76900", "1.20", UiFixture.at(2026, 1, 15, 10, 0))
        trade(id, s, BUY, "0.04", "80500", "1.20", UiFixture.at(2026, 4, 1, 10, 0))
        trade(id, s, SELL, "0.015", "91200", "1.20", UiFixture.at(2026, 10, 8, 10, 0))
        trade(id, eth, BUY, "1", "3000", "", UiFixture.at(2026, 5, 1, 10, 0))
        h.files.now = UiFixture.at(2026, 9, 1, 10, 0)
        price(id, s, 8_000_000_000_000)
        h.files.now = now
        price(id, s, 9_000_000_000_000)
        return Btc(id, p, s, eth)
    }

    // ---------- 界面 ----------

    private val page = hasTestTag(INVEST_SECURITY_TAG)
    private val detail = hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG)
    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)
    private val keypad = hasTestTag(INVEST_KEYPAD_TAG)
    private val option = hasTestTag(INVEST_PORTFOLIO_OPTION_TAG)

    private fun text(vararg texts: String): SemanticsMatcher = texts.map { hasText(it) }.reduce { a, b -> a and b }

    /** 头部卡片里的一格。 */
    private fun cell(vararg texts: String): SemanticsMatcher = text(*texts) and hasAnyAncestor(page)

    /** 页面上可点的一行交易。 */
    private fun tradeRow(vararg texts: String): SemanticsMatcher = text(*texts) and hasClickAction() and hasAnyAncestor(page)

    private val priceCell: SemanticsMatcher = hasText("现价") and hasClickAction() and hasAnyAncestor(page)

    /** 对话框卡片上的保存（键盘上还有一个大的保存）。 */
    private val cardSave: SemanticsMatcher = hasText("保存") and hasClickAction() and hasAnyAncestor(isDialog()) and !hasAnyAncestor(keypad)
    private val keypadSave: SemanticsMatcher = hasText("保存") and hasClickAction() and hasAnyAncestor(keypad)

    private val editButton = hasContentDescription("改标的") and hasClickAction()

    private fun key(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and hasAnyAncestor(keypad)

    private fun digits(text: String) {
        for (c in text) h.tap("键盘 $c", key(c.toString()))
    }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** 交易记录在懒加载列表下面：先滚到那一行。 */
    private fun reveal(m: SemanticsMatcher) {
        h.see("标的页", page)
        h.until("列表里有这一行") {
            try {
                rule.onNode(hasScrollToNodeAction() and hasAnyAncestor(page)).performScrollToNode(m)
                true
            } catch (e: AssertionError) {
                false
            }
        }
    }

    private fun toTop() = reveal(hasText("持仓数量"))

    private fun tapTrade(vararg texts: String) {
        reveal(tradeRow(*texts))
        rule.onNode(tradeRow(*texts)).performClick()
        rule.waitForIdle()
        h.see("记一笔页", entry)
        // 页面框架先出来、这笔交易后读出来；读出来之前点类型会被读到的旧值盖掉
        h.see("这笔交易读出来了", tappable("删除"))
    }

    private fun openPortfolio(name: String) {
        val card = hasText(name) and hasText("目标", substring = true) and hasClickAction()
        h.see("总览上的 $name", card)
        rule.onNode(card).performScrollTo().performClick()
        rule.waitForIdle()
        h.see("组合详情", detail)
    }

    /** 打开 App：总览 → 组合 → 标的页。 */
    private fun openSecurity(portfolio: String, name: String) {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        openPortfolio(portfolio)
        scrollTap(name, hasText(name) and hasClickAction() and hasAnyAncestor(detail))
        h.see("标的页", page)
    }

    private fun openPrice(title: String) {
        h.tap("现价", priceCell)
        h.see("对话框标题", hasText(title) and hasAnyAncestor(isDialog()))
    }

    private fun dialogGone() = h.until("对话框关了") { rule.waitForIdle(); h.count(isDialog()) == 0 }

    private fun openEditor() {
        h.tap("改标的", editButton)
        h.see("改标的页", hasText("名称", substring = true) and hasSetTextAction())
    }

    private fun type(label: String, value: String) {
        val field = hasSetTextAction() and hasText(label, substring = true)
        h.see("$label 框", field)
        rule.onNode(field).performScrollTo().performTextReplacement(value)
        rule.waitForIdle()
    }

    private fun pickPortfolio(name: String) {
        scrollTap("所属组合", hasText("所属组合") and hasClickAction())
        h.tap("选 $name", option and hasText(name))
    }

    private fun save() = h.tap("保存", tappable("保存"))

    private fun confirmDeleteButton(label: String) = hasText(label) and hasClickAction() and hasAnyAncestor(isDialog())

    // ---------- M7-17 ----------

    /** F18-5：市值右边是本标的的净投入（本轮买入花费 − 卖出拿回，同组合页口径）。 */
    @Test
    fun `security header shows the net invested amount of this security`() {
        val e = seedEtf()
        openSecurity("组合A", "沪深300ETF")
        h.see("标的页净投入", hasText("净投入") and hasText("117,360.00") and hasAnyAncestor(hasTestTag(INVEST_SECURITY_TAG)))
    }

    @Test
    fun `M7-17_01 entering a price stores it with the clock time and updates the market value`() {
        val etf = seedEtf()
        openSecurity("组合A", "沪深300ETF")
        h.see("市值", cell("持仓市值（人民币）", "117,360.00"))
        h.see("没填过现价", cell("现价", "3.912", "用成交价"))

        openPrice("填沪深300ETF的现价（人民币）")
        assertEquals("第一次填没有“上次”", 0, h.count(hasText("上次", substring = true)))
        h.see("说明", hasText("保存后记下现在的时间，以前填过的都留着，用来画走势线"))
        digits("4.086")
        h.see("填的数", hasText("4.086") and hasAnyAncestor(isDialog()))
        h.tap("保存", cardSave)
        dialogGone()
        h.see("市值更新", cell("持仓市值（人民币）", "122,580.00"))
        h.see("现价更新", cell("现价", "4.086"))
        assertEquals(0, h.count(hasText("用成交价")))
        assertEquals(listOf("${etf.security}|408600000|$now"), prices(etf.ledger))

        h.files.now = UiFixture.at(2026, 12, 11, 10, 5)
        openPrice("填沪深300ETF的现价（人民币）")
        h.see("上次填的", hasText("上次 4.086 · 12月11日 10:00 填的"))
        digits("4.100")
        h.tap("键盘上的保存", keypadSave)
        dialogGone()
        h.see("市值再更新", cell("持仓市值（人民币）", "123,000.00"))
        assertEquals(
            "历史两条都在",
            listOf("${etf.security}|408600000|$now", "${etf.security}|410000000|${UiFixture.at(2026, 12, 11, 10, 5)}"),
            prices(etf.ledger),
        )

        back()
        h.see("组合详情", detail)
        back()
        h.see("总览上的更新时间", hasText("现价更新于 12月11日 10:05", substring = true))
    }

    @Test
    fun `M7-17_01b a price that cannot be stored says why, writes nothing and can be fixed`() {
        val etf = seedEtf()
        openSecurity("组合A", "沪深300ETF")
        openPrice("填沪深300ETF的现价（人民币）")
        h.tap("什么都没填就保存", cardSave)
        h.see("提示", hasText("请填价格") and hasAnyAncestor(isDialog()))
        digits("0")
        h.tap("填 0 保存", cardSave)
        h.see("提示", hasText("价格要大于 0") and hasAnyAncestor(isDialog()))
        assertEquals(emptyList<String>(), prices(etf.ledger))
        h.tap("退格", hasContentDescription("退格") and hasAnyAncestor(keypad))
        digits("4")
        h.tap("保存", cardSave)
        dialogGone()
        assertEquals(listOf("${etf.security}|400000000|$now"), prices(etf.ledger))

        openPrice("填沪深300ETF的现价（人民币）")
        digits("5")
        h.tap("取消", confirmDeleteButton("取消"))
        dialogGone()
        assertEquals("取消不写", 1, prices(etf.ledger).size)
    }

    @Test
    fun `M7-17_02 rename and move within the same currency are saved and shown under the new portfolio`() {
        val etf = seedEtf()
        val spare = portfolio(etf.ledger, "A股备用")
        val market = h.on(etf.ledger) { l -> okId(l.invest.createMarket("A股")) }
        val trades = tradeRows(etf.ledger)
        openSecurity("组合A", "沪深300ETF")

        openEditor()
        type("名称", "沪深300")
        type("代码", "000300")
        scrollTap("市场", hasText("市场") and hasClickAction())
        h.tap("选 A股", option and hasText("A股"))
        pickPortfolio("A股备用")
        save()

        h.see("回到标的页，新名字", hasText("沪深300") and hasAnyAncestor(page))
        h.see("在新组合里", hasText("000300 · A股备用"))
        assertEquals(listOf("${etf.security}|$spare|沪深300|000300|$market|0"), securities(etf.ledger))
        assertEquals("交易没动", trades, tradeRows(etf.ledger))

        back()
        h.see("返回到新组合", hasText("A股备用") and hasAnyAncestor(detail))
        h.see("新组合里有它", hasText("沪深300") and hasClickAction() and hasAnyAncestor(detail))
        back()
        h.see("总览", INVEST_OVERVIEW)
        openPortfolio("组合A")
        h.see("旧组合空了", hasText("现在没有持仓。点下面的 ＋ 记一笔。"))
        assertEquals(0, h.count(hasText("沪深300", substring = true)))
    }

    @Test
    fun `M7-17_03 a move to another currency is refused, and deleting shows the counts first`() {
        val btc = seedBtc()
        openSecurity("组合C", "比特币")

        // 移到别的币种：连改的名字也不写
        openEditor()
        type("名称", "大饼")
        pickPortfolio("组合B")
        val before = dump(btc.ledger)
        save()
        h.see("拒绝的原因", hasText("“组合B”是美元组合，比特币已经有 USDT 的交易，不能移过去。只能移到同币种的组合。"))
        assertEquals(before, dump(btc.ledger))

        scrollTap("删除这个标的", tappable("删除这个标的"))
        h.see("确认标题", hasText("删除比特币?") and hasAnyAncestor(isDialog()))
        h.see("删几条", hasText("将同时删除 3 笔交易和 2 条现价，删了不能恢复。其他标的不受影响。"))
        h.tap("取消", confirmDeleteButton("取消"))
        dialogGone()
        assertEquals(before, dump(btc.ledger))

        scrollTap("删除这个标的", tappable("删除这个标的"))
        h.tap("删除", confirmDeleteButton("删除"))
        h.see("回到组合详情", detail)
        h.see("以太坊还在", hasText("以太坊") and hasClickAction() and hasAnyAncestor(detail))
        h.until("比特币没了") { h.count(hasText("比特币", substring = true)) == 0 }
        assertEquals(listOf("${btc.eth}|${btc.portfolio}|以太坊|ETH|NULL|0"), securities(btc.ledger).map { it.replace("|null|", "|NULL|") })
        assertEquals(listOf("4|${btc.eth}|BUY|100000000|300000000000|0|300000"), tradeRows(btc.ledger))
        assertEquals(emptyList<String>(), prices(btc.ledger))
    }

    @Test
    fun `M7-17_03b a name or code already in the target portfolio is refused until it is changed`() {
        val etf = seedEtf()
        val spare = portfolio(etf.ledger, "A股备用")
        security(etf.ledger, spare, "沪深300ETF", "159919")
        openSecurity("组合A", "沪深300ETF")
        openEditor()
        pickPortfolio("A股备用")
        val before = dump(etf.ledger)
        save()
        h.see("同名", hasText("“A股备用”里已经有同名标的，不能移过去。"))
        assertEquals(before, dump(etf.ledger))

        type("名称", "沪深300联接")
        type("代码", "159919")
        save()
        h.see("同代码", hasText("“A股备用”里已经有同代码的标的，不能移过去。"))
        assertEquals(before, dump(etf.ledger))

        type("代码", "510300")
        save()
        h.see("改好就能移", hasText("510300 · A股备用"))
        assertEquals("${etf.security}|$spare|沪深300联接|510300|null|1", securities(etf.ledger).first())
    }

    @Test
    fun `M7-17_03c bad names and codes are refused in the editor`() {
        val etf = seedEtf()
        security(etf.ledger, etf.portfolio, "纳指ETF", "513100")
        openSecurity("组合A", "沪深300ETF")
        openEditor()
        val before = dump(etf.ledger)
        type("名称", "  ")
        save()
        h.see("名称必填", hasText("请填名称"))
        type("名称", "纳指ETF")
        save()
        h.see("名称重复", hasText("名称已存在"))
        type("名称", "沪深300ETF")
        type("代码", "513100")
        save()
        h.see("代码重复", hasText("代码已存在"))
        assertEquals(before, dump(etf.ledger))
        back()
        h.see("返回回到标的页，没改", hasText("沪深300ETF") and hasAnyAncestor(page))
        assertEquals(before, dump(etf.ledger))
    }

    @Test
    fun `M7-17_04 the header, the chart title and the trades with realized profit per sell`() {
        seedBtc()
        openSecurity("组合C", "比特币")

        h.see("代码和组合", hasText("BTC · 组合C"))
        h.see("市值", cell("持仓市值（USDT）", "4,950.00"))
        h.see("持仓数量", cell("持仓数量", "0.055"))
        h.see("摊薄成本", cell("摊薄成本", "75,683.64"))
        h.see("现价", cell("现价", "90,000.00"))
        h.see("浮动盈亏", cell("浮动盈亏", "+787.40"))
        h.see("收益率", cell("收益率", "+18.92%"))
        h.see("已实现", cell("已实现", "+181.93"))
        h.see("走势图标题", hasText("成本线 vs 你填过的现价"))
        h.see("成本线的字", hasText("成本 75,683.64"))
        h.see("横轴起点", hasText("9月"))
        h.see("横轴终点", hasText("12月"))

        val rows = listOf(
            tradeRow("出", "卖出", "0.015 BTC × 91,200.00 · 手续费 1.20", "10月8日", "已实现 +181.93"),
            tradeRow("入", "买入", "0.04 BTC × 80,500.00 · 手续费 1.20", "4月1日", "₮3,221.20"),
            tradeRow("入", "买入", "0.03 BTC × 76,900.00 · 手续费 1.20", "1月15日", "₮2,308.20"),
        )
        rows.forEach { reveal(it) }
        h.see("笔数", hasText("3 笔"))
        reveal(rows[2])
        val tops = rows.map { rule.onNode(it).fetchSemanticsNode().positionInRoot.y }
        assertEquals("新的在上", tops.sorted(), tops)
    }

    @Test
    fun `M7-17_04b a security without trades or prices shows dashes and no rows`() {
        val id = invest()
        security(id, portfolio(id, "组合A"), "纳指ETF", "513100")
        openSecurity("组合A", "纳指ETF")

        h.see("持仓数量", cell("持仓数量", "0"))
        h.see("没有成本", cell("摊薄成本", "—"))
        h.see("没有现价", cell("现价", "—"))
        h.see("没有收益率", cell("收益率", "—"))
        h.see("图上没有点", hasText("还没填过现价"))
        reveal(hasText("还没有交易记录"))
    }

    @Test
    fun `M7-17_05 a double tap on the price save writes one price`() {
        val etf = seedEtf()
        openSecurity("组合A", "沪深300ETF")
        openPrice("填沪深300ETF的现价（人民币）")
        digits("4.086")

        rule.mainClock.autoAdvance = false
        rule.onNode(cardSave).performClick()
        rule.onNode(cardSave).performClick()
        rule.onNode(keypadSave).performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        dialogGone()
        h.see("市值更新", cell("持仓市值（人民币）", "122,580.00"))
        assertEquals(listOf("${etf.security}|408600000|$now"), prices(etf.ledger))
    }

    // ---------- 进程重建、别处删掉、读不出 ----------

    @Test
    fun `the page loads its own data after the process is recreated`() {
        seedEtf()
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        h.see("总览", INVEST_OVERVIEW)
        openPortfolio("组合A")
        scrollTap("沪深300ETF", hasText("沪深300ETF") and hasClickAction() and hasAnyAncestor(detail))
        h.see("标的页", page)

        // 像系统杀掉进程再回来：只带着保存的界面状态，新的界面和新的 ViewModel
        val saved = Bundle()
        first.saveInstanceState(saved).pause().stop().destroy()
        val second = Robolectric.buildActivity(MainActivity::class.java).create(saved).start().restoreInstanceState(saved)
            .resume().visible()
        try {
            h.see("还在标的页", page)
            h.see("名字不是空的", hasText("沪深300ETF") and hasAnyAncestor(page))
            h.see("市值", cell("持仓市值（人民币）", "117,360.00"))
        } finally {
            second.pause().stop().destroy()
        }
    }

    @Test
    fun `saving a price or an edit for a security deleted elsewhere shows a message`() {
        val etf = seedEtf()
        openSecurity("组合A", "沪深300ETF")
        openPrice("填沪深300ETF的现价（人民币）")
        digits("4")
        h.on(etf.ledger) { l -> l.invest.deleteSecurity(etf.security) }
        h.tap("保存", cardSave)
        h.see("没保存的提示", hasText("没有保存", substring = true) and hasAnyAncestor(isDialog()))
        rule.onNode(cardSave).assertIsEnabled()
        assertEquals(emptyList<String>(), prices(etf.ledger))
        h.tap("取消", confirmDeleteButton("取消"))
        dialogGone()

        openEditor()
        type("名称", "改名")
        save()
        h.see("没保存的提示", hasText("没有保存", substring = true))
        scrollTap("删除这个标的", tappable("删除这个标的"))
        h.see("没删成的提示", hasText("没有删除", substring = true))
        assertEquals(emptyList<String>(), securities(etf.ledger))
    }

    @Test
    fun `a security gone by the time the page reloads says so`() {
        val etf = seedEtf()
        openSecurity("组合A", "沪深300ETF")
        tapTrade("30,000 份 × 3.912")
        h.on(etf.ledger) { l -> l.invest.deleteSecurity(etf.security) }
        back()
        h.see("提示", hasText("这个标的已经不在了"))
        back()
        h.see("返回组合详情", detail)
    }

    @Test
    fun `a read failure shows a message and retry reads again`() {
        val etf = seedEtf()
        openSecurity("组合A", "沪深300ETF")
        tapTrade("30,000 份 × 3.912")
        // 绕过仓库的检查写一笔卖超的假数据：读快照时重放不通，会抛异常
        h.on(etf.ledger) { l ->
            l.db.openHelper.writableDatabase.execSQL(
                "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) " +
                    "VALUES (${etf.security}, 'SELL', $now, 9000000000000, 100000000, 0, 9000000, '坏数据')",
            )
        }
        back()
        h.see("读不出时的提示", hasText("读取数据出错，这个标的暂时显示不了"))
        assertEquals(0, h.count(hasText("持仓市值", substring = true)))

        h.on(etf.ledger) { l -> l.db.openHelper.writableDatabase.execSQL("DELETE FROM invest_trade WHERE note = '坏数据'") }
        h.tap("重试", tappable("重试"))
        h.see("重试后显示市值", cell("持仓市值（人民币）", "117,360.00"))
    }

    // ---------- 记一笔页那一项留下的屏幕数字 ----------

    @Test
    fun `M7-14_02 after saving the security page shows the previewed quantity and cost`() {
        seedEtf()
        openSecurity("组合A", "沪深300ETF")
        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
        scrollTap("标的", hasText("沪深300ETF") and isSelectable() and hasAnyAncestor(entry))
        digits("5000")
        h.tap("下一项", key("下一项"))
        digits("4.080")
        h.tap("下一项", key("下一项"))
        digits("0.20")
        h.see("预览", hasText("买入后：持仓 35,000 份 · 摊薄成本 3.936（原 3.912）"))
        h.tap("保存", tappable("保存"))

        h.see("回到标的页", page)
        h.see("持仓数量", cell("持仓数量", "35,000"))
        h.see("摊薄成本", cell("摊薄成本", "3.936"))
    }

    /** M7-10.06 的数据：BUY 100 @ 10，SELL 40 @ 12。 */
    private fun seedTesta(buyQty: String = "100", buyPrice: String = "10", second: TradeType = SELL): Long {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股", "TESTA")
        trade(id, s, BUY, buyQty, buyPrice, "", UiFixture.at(2026, 12, 1, 9, 30))
        val (qty, price) = if (second == SELL) "40" to "12" else "5" to "6"
        trade(id, s, second, qty, price, "", UiFixture.at(2026, 12, 2, 9, 30))
        return id
    }

    @Test
    fun `M7-14_06 editing and deleting from the security page recompute it`() {
        val id = seedTesta()
        openSecurity("组合A", "测试股")

        tapTrade("100 TESTA × 10.00")
        h.tap("成交价那一行", hasText("成交价") and hasClickAction())
        repeat(2) { h.tap("退格", hasContentDescription("退格") and hasAnyAncestor(keypad)) }
        digits("11")
        h.tap("保存", tappable("保存"))
        h.see("回到标的页", page)
        reveal(tradeRow("100 TESTA × 11.00"))
        toTop()
        h.see("已实现", cell("已实现", "+40.00"))
        h.see("摊薄成本", cell("摊薄成本", "10.33"))

        tapTrade("40 TESTA × 12.00")
        h.tap("删除", tappable("删除"))
        h.tap("取消", confirmDeleteButton("取消"))
        back()
        reveal(tradeRow("40 TESTA × 12.00"))
        assertEquals(2, tradeRows(id).size)

        tapTrade("40 TESTA × 12.00")
        h.tap("删除", tappable("删除"))
        h.tap("确认删除", confirmDeleteButton("删除"))
        h.see("回到标的页", page)
        h.until("卖出那一行没了") { h.count(hasText("40 TESTA × 12.00")) == 0 }
        toTop()
        h.see("持仓数量", cell("持仓数量", "100"))
        h.see("已实现归零", cell("已实现", "0.00"))
        assertEquals(1, tradeRows(id).size)
    }

    @Test
    fun `M7-14_11 changing the type from the security page recomputes the quantity`() {
        val id = seedTesta(buyQty = "10", buyPrice = "5", second = BUY)
        openSecurity("组合A", "测试股")
        h.see("持仓数量", cell("持仓数量", "15"))

        tapTrade("5 TESTA × 6.00")
        h.tap("卖出", hasText("卖出") and isSelectable())
        h.tap("保存", tappable("保存"))
        h.see("回到标的页", page)
        h.see("持仓数量", cell("持仓数量", "5"))

        tapTrade("出", "5 TESTA × 6.00")
        h.tap("分红", hasText("分红") and isSelectable())
        h.until("价格手续费行隐藏") { h.count(hasText("成交价")) == 0 && h.count(hasText("手续费")) == 0 }
        h.tap("保存", tappable("保存"))
        h.see("回到标的页", page)
        h.see("持仓数量", cell("持仓数量", "15"))
        reveal(tradeRow("红", "分红", "+5 TESTA", "不花钱"))
        assertEquals("${DIVIDEND.name}|500000000|0|0|0", tradeRows(id)[1].split('|').drop(2).joinToString("|"))
    }
}
