package app.tally.ui

import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.investDump
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.ledger.LedgerContainer
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_OPENING_WARNING_TAG
import app.tally.ui.invest.INVEST_TIME_CHIP_TAG
import app.tally.ui.invest.INVEST_TIME_ERROR_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import app.tally.ui.invest.InvestTradeEntryScreen
import app.tally.ui.invest.InvestTradeEntryViewModel
import app.tally.ui.invest.TradeField
import app.tally.ui.invest.investFieldErrorTag
import app.tally.ui.theme.TallyTheme
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * WI-8：记一笔页的第四段“期初”（PRD F14-2 ～ F14-6，效果图 invest-f14-opening ④ ⑤ ⑥）。全部假数据。
 * 页面直接放进 MainActivity，和 InvestTradeEntryTest 一样。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestOpeningEntryTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)
    private val nowMinute = UiFixture.at(2026, 12, 11, 10, 0)
    private val jan1 = UiFixture.at(2026, 1, 1, 0, 0)

    @Before
    fun setUp() {
        h.setUp()
        h.files.now = nowMinute + 30_000
    }

    @After
    fun tearDown() = h.tearDown()

    // ---------- 数据 ----------

    private fun invest(): Long {
        val id = h.create("投资", type = LedgerType.INVESTMENT)
        h.switchTo(id)
        return id
    }

    private fun portfolio(id: Long, name: String = "组合A"): Long =
        h.on(id) { l -> okId(l.invest.createPortfolio(name, InvestCurrency.CNY)) }

    private fun security(id: Long, portfolioId: Long, name: String, code: String = ""): Long =
        h.on(id) { l -> okId(l.invest.createSecurity(portfolioId, name, code)) }

    private fun storeOpening(id: Long, securityId: Long, qty: String, gross: String, fee: String, at: Long): Long = h.on(id) { l ->
        savedId(l.invest.saveTrade(TradeDraft(TradeType.OPENING, securityId, qty, "", fee, at, gross = gross)))
    }

    private fun storeTrade(id: Long, securityId: Long, type: TradeType, qty: String, price: String, at: Long): Long = h.on(id) { l ->
        savedId(l.invest.saveTrade(TradeDraft(type, securityId, qty, price, "", at)))
    }

    /** id|标的|类型|时间|数量|价格|手续费|成交额|备注。 */
    private fun rows(id: Long): List<String> = h.on(id) { l ->
        l.db.rawRows("SELECT id, securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note FROM invest_trade ORDER BY id")
    }

    private fun dump(id: Long): List<String> = h.on(id) { l -> investDump(l.db) }

    // ---------- 界面 ----------

    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)
    private val timeChip = hasTestTag(INVEST_TIME_CHIP_TAG)
    private val save = tappable("保存")
    private val help = hasContentDescription("成本怎么填") and hasClickAction()
    private val warning = hasTestTag(INVEST_OPENING_WARNING_TAG)

    private fun key(label: String): SemanticsMatcher =
        hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))

    private val backspace = hasContentDescription("退格") and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))
    private fun securityChip(name: String) = hasText(name) and isSelectable() and hasAnyAncestor(entry)
    private fun fieldRow(label: String) = hasText(label) and hasClickAction()
    private fun typeTab(label: String) = hasText(label) and isSelectable()
    private fun inDialog(text: String) = hasText(text, substring = true) and hasAnyAncestor(isDialog())
    private fun digits(text: String) = text.forEach { h.tap("键盘 $it", key(it.toString())) }
    private fun erase(times: Int) = repeat(times) { h.tap("退格", backspace) }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** F14-7：期初页默认按单价填；这些用例测的是按总额填，所以先切过去。 */
    private fun toTotalMode() = scrollTap("按总额填", tappable("按总额填"))

    private fun fill(row: String, text: String) {
        scrollTap(row, fieldRow(row))
        digits(text)
    }

    private class Editor(val vm: InvestTradeEntryViewModel) {
        @Volatile
        var closed = false
    }

    private var sessions = 300

    private fun openEditor(id: Long, tradeId: Long? = null): Editor {
        if (h.scenario == null) {
            h.launch()
            h.see("总览", INVEST_OVERVIEW)
        }
        val ledger: LedgerContainer = h.on(id) { it }
        val editor = Editor(InvestTradeEntryViewModel(ledger.invest, ledger.clock, ledger.zone))
        val session = ++sessions
        checkNotNull(h.scenario).onActivity { activity ->
            activity.setContent {
                TallyTheme {
                    key(session) {
                        InvestTradeEntryScreen(editor.vm, session = session, onDone = { editor.closed = true }, tradeId = tradeId)
                    }
                }
            }
        }
        rule.waitForIdle()
        h.see("记一笔页", entry)
        return editor
    }

    private fun closes(editor: Editor) = h.until("页面关闭") { rule.waitForIdle(); editor.closed }

    private fun setDay(editor: Editor, date: LocalDate, hour: Int, minute: Int) {
        rule.runOnIdle { editor.vm.setDate(date); editor.vm.setTime(hour, minute) }
        rule.waitForIdle()
    }

    private fun setup(): Triple<Long, Long, Editor> {
        val id = invest()
        val s = security(id, portfolio(id), "沪深300ETF", "510300")
        return Triple(id, s, openEditor(id))
    }

    // ---------- 用例 ----------

    @Test
    fun `WI-8-01 a valid opening saves exactly one row with the entered cost`() {
        val (id, s, editor) = setup()
        h.tap("期初", typeTab("期初"))
        toTotalMode()
        h.tap("标的", securityChip("沪深300ETF"))
        setDay(editor, LocalDate.of(2026, 1, 1), 0, 0)
        digits("100")
        fill("持仓成本", "1000")
        fill("累计手续费", "5")
        h.tap("保存", save)
        closes(editor)
        assertEquals(listOf("1|$s|OPENING|$jan1|10000000000|1000000000|500|100000|"), rows(id))
    }

    @Test
    fun `WI-8-02 field errors show on their own rows and nothing is saved`() {
        val (id, _, editor) = setup()
        h.tap("期初", typeTab("期初"))
        toTotalMode()
        h.tap("标的", securityChip("沪深300ETF"))
        digits("0")
        fill("持仓成本", "0")
        rule.runOnIdle { editor.vm.setTime(11, 0) }
        val before = dump(id)
        h.tap("保存", save)
        h.see("数量错误", hasTestTag(investFieldErrorTag(TradeField.QUANTITY)) and hasText("数量要大于 0"))
        h.see("成本错误", hasTestTag(investFieldErrorTag(TradeField.COST)) and hasText("成本要大于 0"))
        h.see("时间错误", hasTestTag(INVEST_TIME_ERROR_TAG) and hasText("时间不能晚于现在"))
        assertEquals(0, h.count(hasText("成交价")))
        assertEquals(before, dump(id))
        assertTrue(rows(id).isEmpty())
    }

    @Test
    fun `WI-8-03 the price field is hidden and the display price follows the cost`() {
        val (_, _, _) = setup()
        h.tap("期初", typeTab("期初"))
        toTotalMode()
        h.tap("标的", securityChip("沪深300ETF"))
        digits("30000")
        fill("持仓成本", "1000")
        assertEquals(0, h.count(hasText("成交价")))
        h.see("显示价", hasText("算出的成本价 0.033", substring = true))
        erase(4)
        digits("2000")
        h.see("显示价随成本变", hasText("算出的成本价 0.067", substring = true))
    }

    @Test
    fun `WI-8-03b the total line is cost plus fee, never quantity times the rounded price`() {
        val (_, _, _) = setup()
        h.tap("期初", typeTab("期初"))
        toTotalMode()
        h.tap("标的", securityChip("沪深300ETF"))
        digits("30000")
        fill("持仓成本", "1000")
        val total = { amount: String -> hasText("合计成本", substring = true) and hasText(amount) }
        h.see("没填手续费", total("¥1,000.00"))
        rule.onNode(hasText("999.99", substring = true)).assertDoesNotExist()
        fill("累计手续费", "0")
        h.see("手续费 0", total("¥1,000.00"))
        rule.onNode(hasText("999.99", substring = true)).assertDoesNotExist()
        erase(1)
        digits("5")
        h.see("手续费 5", total("¥1,005.00"))
        rule.onNode(hasText("999.99", substring = true)).assertDoesNotExist()
        h.see("显示价和合计并存", hasText("算出的成本价 0.033", substring = true))
    }

    @Test
    fun `the preview line shows holding, net invested and diluted cost like the mockup`() {
        val (_, _, _) = setup()
        h.tap("期初", typeTab("期初"))
        toTotalMode()
        h.tap("标的", securityChip("沪深300ETF"))
        digits("600")
        fill("持仓成本", "1800")
        fill("累计手续费", "12.5")
        h.see("预览", hasText("记入后：持仓 600 份 · 净投入 ¥1,812.50 · 摊薄成本 3.021"))
        h.see("显示价", hasText("算出的成本价 3.000（成本 ÷ 数量，只用来显示）"))
        h.see("期初说明", hasText("“期初”= 这个日期之前的所有历史，合并成一条。", substring = true))
    }

    @Test
    fun `WI-8-04 the question mark opens the cost explanation and it can be closed`() {
        val (_, _, _) = setup()
        h.tap("期初", typeTab("期初"))
        scrollTap("问号", help)
        h.see("标题", inDialog("持仓成本填哪个数？"))
        h.see("例子", inDialog("例：2026 年买了 1,000 份花 3,000 元，卖了 400 份拿回 1,400 元。现在剩 600 份。"))
        h.see("口径一", inDialog("只算剩下的：1,800.00"))
        h.see("口径一说明", inDialog("现在还持有的这部分的成本"))
        h.see("口径二", inDialog("总花费 − 卖出拿回：1,600.00"))
        h.see("口径二说明", inDialog("净投入"))
        h.tap("知道了", hasText("知道了") and hasClickAction())
        h.until("弹窗关了") { h.count(isDialog()) == 0 }
    }

    @Test
    fun `the question mark is only there on the opening segment`() {
        val (_, _, _) = setup()
        assertEquals(0, h.count(help))
        h.tap("期初", typeTab("期初"))
        h.see("问号", help)
        h.tap("买入", typeTab("买入"))
        h.until("问号消失") { h.count(help) == 0 }
    }

    @Test
    fun `WI3-15 the mode switch is on the opening segment only and flips the price and cost rows`() {
        val (_, _, editor) = setup()
        assertEquals(0, h.count(tappable("按总额填")))
        h.tap("期初", typeTab("期初"))
        h.see("成本价行", fieldRow("成本价（单价）"))
        assertEquals(0, h.count(fieldRow("持仓成本")))
        h.tap("按总额填", tappable("按总额填"))
        h.see("成本行", fieldRow("持仓成本"))
        assertEquals(0, h.count(fieldRow("成本价（单价）")))
        h.see("切回按钮", tappable("按单价填"))
        assertEquals(false, editor.vm.state.value.openingByUnitPrice)
        h.tap("按单价填", tappable("按单价填"))
        h.see("成本价行又出现", fieldRow("成本价（单价）"))
        h.tap("买入", typeTab("买入"))
        h.until("买入没有切换键") { h.count(tappable("按单价填")) == 0 && h.count(tappable("按总额填")) == 0 }
    }

    @Test
    fun `WI3-16 the fee hint and the cash line are on screen`() {
        val (_, _, _) = setup()
        h.tap("期初", typeTab("期初"))
        h.tap("标的", securityChip("沪深300ETF"))
        digits("100")
        fill("成本价（单价）", "30")
        fill("累计手续费", "5")
        h.see("现金一行", hasText("现金 −¥3,005.00"))
        h.see("手续费提示", hasText("已含", substring = true) and hasText("备注", substring = true) and hasText("手续费", substring = true))
    }

    @Test
    fun `WI-8-05 two saves back to back record one row`() {
        val (id, _, editor) = setup()
        h.tap("期初", typeTab("期初"))
        toTotalMode()
        h.tap("标的", securityChip("沪深300ETF"))
        digits("100")
        fill("持仓成本", "1000")
        rule.runOnIdle {
            editor.vm.save { editor.closed = true }
            editor.vm.save { editor.closed = true }
        }
        closes(editor)
        assertEquals(1, rows(id).size)
    }

    @Test
    fun `WI-8-05 two rapid taps on save record one row`() {
        val (id, _, editor) = setup()
        h.tap("期初", typeTab("期初"))
        toTotalMode()
        h.tap("标的", securityChip("沪深300ETF"))
        digits("100")
        fill("持仓成本", "1000")
        rule.mainClock.autoAdvance = false
        rule.onNode(save).performClick()
        rule.onNode(save).performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        closes(editor)
        assertEquals(1, rows(id).size)
    }

    @Test
    fun `WI-8-06 entering a trade before an opening shows a reminder and can still be saved`() {
        val id = invest()
        val p = portfolio(id)
        val s = security(id, p, "沪深300ETF", "510300")
        val s2 = security(id, p, "红利ETF", "510880")
        storeOpening(id, s, "100", "1000", "5", jan1)
        val editor = openEditor(id)
        h.tap("标的", securityChip("沪深300ETF"))
        setDay(editor, LocalDate.of(2025, 12, 31), 23, 59)
        h.see("提醒", hasAnyAncestor(warning) and hasText("之前补录了一笔沪深300ETF 买入", substring = true))
        h.see("提醒带期初日期", hasAnyAncestor(warning) and hasText("“期初”（1月1日）之前", substring = true))
        h.see("提醒原文", hasAnyAncestor(warning) and hasText("期初已经包含了那之前的全部历史，再补录会重复算。要继续保存吗？", substring = true))

        digits("1")
        fill("成交价", "2")
        h.tap("保存", save)
        closes(editor)
        assertEquals(2, rows(id).size)
        assertEquals("1|$s|OPENING|$jan1|10000000000|1000000000|500|100000|", rows(id)[0])

        // 同一天之后：没有提醒；别的标的：没有提醒
        val e2 = openEditor(id)
        h.tap("标的", securityChip("沪深300ETF"))
        setDay(e2, LocalDate.of(2026, 1, 2), 9, 0)
        h.until("晚于期初没有提醒") { h.count(warning) == 0 }
        setDay(e2, LocalDate.of(2025, 12, 31), 23, 59)
        h.see("又出现", warning)
        h.tap("红利ETF", securityChip("红利ETF"))
        h.until("别的标的没有提醒") { h.count(warning) == 0 }
        assertTrue(s2 > 0)
    }

    @Test
    fun `an opening itself never shows the reminder, and neither does an opening-free security`() {
        val (id, s, editor) = setup()
        storeOpening(id, s, "100", "1000", "", jan1)
        h.tap("标的", securityChip("沪深300ETF"))
        setDay(editor, LocalDate.of(2025, 12, 31), 23, 59)
        h.see("买入有提醒", warning)
        h.tap("期初", typeTab("期初"))
        h.until("期初没有提醒") { h.count(warning) == 0 }
    }

    @Test
    fun `WI-8-07 switching segments keeps security, time and typed numbers`() {
        val (_, _, editor) = setup()
        h.tap("标的", securityChip("沪深300ETF"))
        setDay(editor, LocalDate.of(2026, 1, 1), 0, 0)
        digits("5")
        fill("成交价", "2")
        fun same() {
            h.see("标的还选着", securityChip("沪深300ETF") and isSelected())
            h.see("时间没变", timeChip and hasText("1月1日 00:00"))
            h.see("数量留着", fieldRow(if (h.count(typeTab("期初") and isSelected()) == 1) "持仓数量" else "数量") and hasText("5"))
        }
        h.tap("期初", typeTab("期初"))
        toTotalMode()
        same()
        fill("持仓成本", "100")
        h.tap("卖出", typeTab("卖出"))
        same()
        h.see("成交价留着", fieldRow("成交价") and hasText("2"))
        h.tap("期初", typeTab("期初"))
        same()
        h.see("成本留着", fieldRow("持仓成本") and hasText("100"))
    }

    @Test
    fun `WI-8-09 editing an opening loads its fields and saves a new cost`() {
        val id = invest()
        val s = security(id, portfolio(id), "沪深300ETF", "510300")
        storeOpening(id, s, "100", "1000", "5", jan1)
        val editor = openEditor(id, 1)
        h.see("期初选中", typeTab("期初") and isSelected())
        h.see("数量", fieldRow("持仓数量") and hasText("100"))
        h.see("成本", fieldRow("持仓成本") and hasText("1,000.00"))
        h.see("手续费", fieldRow("累计手续费") and hasText("5.00"))
        scrollTap("成本", fieldRow("持仓成本"))
        erase(7)
        digits("1200")
        h.tap("保存", save)
        closes(editor)
        assertEquals(listOf("1|$s|OPENING|$jan1|10000000000|1200000000|500|120000|"), rows(id))
    }

    @Test
    fun `WI-8-10 the save guard is released after a field error`() {
        val (id, s, editor) = setup()
        h.tap("期初", typeTab("期初"))
        toTotalMode()
        h.tap("标的", securityChip("沪深300ETF"))
        setDay(editor, LocalDate.of(2026, 1, 1), 0, 0)
        digits("0")
        fill("持仓成本", "1000")
        fill("累计手续费", "5")
        h.tap("保存", save)
        h.see("数量错误", hasTestTag(investFieldErrorTag(TradeField.QUANTITY)))
        assertTrue(rows(id).isEmpty())
        scrollTap("数量", fieldRow("持仓数量"))
        erase(1)
        digits("100")
        h.tap("保存", save)
        closes(editor)
        assertEquals(listOf("1|$s|OPENING|$jan1|10000000000|1000000000|500|100000|"), rows(id))
    }

    @Test
    fun `WI-8-10 the save guard is released after a refused edit`() {
        val id = invest()
        val s = security(id, portfolio(id), "沪深300ETF", "510300")
        storeOpening(id, s, "100", "1000", "5", jan1)
        storeTrade(id, s, TradeType.SELL, "40", "12", UiFixture.at(2026, 1, 2, 9, 30))
        val editor = openEditor(id, 1)
        h.see("预填", fieldRow("持仓数量") and hasText("100"))
        scrollTap("数量", fieldRow("持仓数量"))
        erase(3)
        digits("39.99999999")
        val before = dump(id)
        h.tap("保存", save)
        h.see("卖超提示", hasText("卖不了：", substring = true))
        assertEquals(before, dump(id))
        scrollTap("数量", fieldRow("持仓数量"))
        erase(11)
        digits("40")
        h.tap("保存", save)
        closes(editor)
        val after = rows(id)
        assertEquals(2, after.size)
        assertEquals("1|$s|OPENING|$jan1|4000000000|2500000000|500|100000|", after[0])
        assertTrue(after[1].contains("|SELL|"))
    }
}
