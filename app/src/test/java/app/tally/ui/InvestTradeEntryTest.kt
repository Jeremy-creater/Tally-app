package app.tally.ui

import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.room.withTransaction
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.TradeResult
import app.tally.data.invest.investDump
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.ledger.LedgerContainer
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_CHIP_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_OPTION_TAG
import app.tally.ui.invest.INVEST_TIME_CHIP_TAG
import app.tally.ui.invest.INVEST_TIME_ERROR_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import app.tally.ui.invest.InvestTradeEntryScreen
import app.tally.ui.invest.InvestTradeEntryViewModel
import app.tally.ui.theme.TallyTheme
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * WI-14：记一笔交易页（PRD F12-3/F12-9/F12-11，效果图 ⑥ ⑰）。全部假数据。
 * 改交易的入口（流水页、标的页）在后面的工作项才有，这里直接把记一笔页按“改这一笔”放进 MainActivity。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestTradeEntryTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    /** 每个测试的“现在”：2026-12-11 10:00:30。 */
    private val nowMinute = UiFixture.at(2026, 12, 11, 10, 0)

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

    private fun portfolio(id: Long, name: String, currency: InvestCurrency = InvestCurrency.CNY): Long =
        h.on(id) { l -> okId(l.invest.createPortfolio(name, currency)) }

    private fun security(id: Long, portfolioId: Long, name: String, code: String = ""): Long =
        h.on(id) { l -> okId(l.invest.createSecurity(portfolioId, name, code)) }

    private fun trade(
        id: Long,
        securityId: Long,
        type: TradeType,
        qty: String,
        price: String = "",
        fee: String = "",
        day: Int = 1,
        month: Int = 12,
        note: String? = null,
    ): Long = h.on(id) { l ->
        savedId(l.invest.saveTrade(TradeDraft(type, securityId, qty, price, fee, UiFixture.at(2026, month, day, 9, 30), note)))
    }

    /** id|标的|类型|时间|数量|价格|手续费|成交额|备注。 */
    private fun rows(id: Long): List<String> = h.on(id) { l ->
        l.db.rawRows("SELECT id, securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note FROM invest_trade ORDER BY id")
    }

    private fun row(id: Long, securityId: Long, type: String, at: Long, qtyE8: Long, priceE8: Long, fee: Long, gross: Long, note: String = "") =
        "$id|$securityId|$type|$at|$qtyE8|$priceE8|$fee|$gross|$note"

    private fun dump(id: Long): List<String> = h.on(id) { l -> investDump(l.db) }

    private fun tradeCount(id: Long): Int = h.files.count("ledger_$id.db", "invest_trade")

    private fun position(id: Long, securityId: Long) = h.on(id) { l -> l.invest.snapshot().security(securityId).metrics }

    // ---------- 界面 ----------

    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)
    private val portfolioChip = hasTestTag(INVEST_PORTFOLIO_CHIP_TAG)
    private val timeChip = hasTestTag(INVEST_TIME_CHIP_TAG)
    private val option = hasTestTag(INVEST_PORTFOLIO_OPTION_TAG)
    private val save = tappable("保存")
    private val noteField = hasSetTextAction() and hasText("备注（可不填）", substring = true)

    private fun key(label: String): SemanticsMatcher =
        hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))

    private val backspace = hasContentDescription("退格") and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))

    /** 标的那一排里的一个选项。 */
    private fun securityChip(name: String): SemanticsMatcher = hasText(name) and isSelectable() and hasAnyAncestor(entry)

    /** “数量 / 成交价 / 手续费 / 多得份额”这样的可点的一行。 */
    private fun fieldRow(label: String): SemanticsMatcher = hasText(label) and hasClickAction()

    private fun typeTab(label: String): SemanticsMatcher = hasText(label) and isSelectable()

    private fun inDialog(text: String): SemanticsMatcher = hasText(text) and hasClickAction() and hasAnyAncestor(isDialog())

    /** 页面里可滚动区域的节点：先滚到看得见再点。 */
    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun digits(text: String) {
        for (c in text) h.tap("键盘 $c", key(c.toString()))
    }

    private fun erase(times: Int) = repeat(times) { h.tap("退格", backspace) }

    private fun message(text: String): SemanticsMatcher = hasText(text, substring = true)

    /** 打开 App，点 ＋。 */
    private fun openNew() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
    }

    private class Editor(val vm: InvestTradeEntryViewModel) {
        @Volatile
        var closed = false
    }

    private var sessions = 100

    /** 直接打开账本 [id] 的记一笔页；[tradeId] 不为 null 时是改这一笔。 */
    private fun openEditor(id: Long, tradeId: Long?): Editor {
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

    /** 保存在后台做完后要回主线程才关页面：每次查之前先让界面跑到空闲（只轮询标志不会推进主线程）。 */
    private fun closes(editor: Editor) = h.until("页面关闭") { rule.waitForIdle(); editor.closed }

    private fun stays(editor: Editor) {
        rule.waitForIdle()
        assertTrue("页面不该关", !editor.closed)
        h.see("还在记一笔页", entry)
    }

    // ---------- M7-14 ----------

    @Test
    fun `M7-14_01 a common buy takes at most four non-digit taps`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "沪深300ETF")
        openNew()
        var nonDigit = 0
        h.tap("标的", securityChip("沪深300ETF")).also { nonDigit++ }
        digits("5000")
        h.tap("成交价那一行", fieldRow("成交价")).also { nonDigit++ }
        digits("4.080") // 小数点也算填数字
        h.tap("保存", save).also { nonDigit++ }

        h.until("库里有一笔") { tradeCount(id) == 1 }
        assertEquals(3, nonDigit)
        assertTrue(nonDigit <= 4)
        assertEquals(listOf(row(1, s, "BUY", nowMinute, 500_000_000_000, 408_000_000, 0, 2_040_000)), rows(id))
        h.see("回到总览", INVEST_OVERVIEW)
    }

    @Test
    fun `M7-14_02 total and preview show the mockup numbers before saving`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "沪深300ETF", "510300")
        trade(id, s, TradeType.BUY, "30000", "3.912")
        openNew()
        h.tap("标的", securityChip("沪深300ETF"))
        digits("5000")
        h.tap("下一项", key("下一项"))
        digits("4.080")
        h.tap("下一项", key("下一项"))
        digits("0.20")

        h.see("合计花费", hasText("合计花费") and hasText("¥20,400.20"))
        h.see("预览", hasText("买入后：持仓 35,000 份 · 摊薄成本 3.936（原 3.912）"))
        assertEquals("保存前库里还是一笔", 1, tradeCount(id))

        h.tap("保存", save)
        h.until("库里两笔") { tradeCount(id) == 2 }
        assertEquals(row(2, s, "BUY", nowMinute, 500_000_000_000, 408_000_000, 20, 2_040_000), rows(id)[1])
        val m = position(id, s)
        assertEquals("保存结果和预览一致", 3_500_000_000_000 to 393_600_571L, m.position.qtyE8 to m.dilutedCostE8)
        h.see("总览市值", hasText("¥142,800.00"))
    }

    @Test
    fun `M7-14_03 an oversell shows the available quantity, saves nothing, and can be fixed and saved`() {
        val id = invest()
        val p = portfolio(id, "组合C", InvestCurrency.USDT)
        val s = security(id, p, "比特币", "BTC")
        trade(id, s, TradeType.BUY, "0.03", "76900", "1.20", day = 12, month = 9)
        trade(id, s, TradeType.BUY, "0.04", "80500", "1.20", day = 8, month = 10)
        trade(id, s, TradeType.SELL, "0.015", "91200", "1.20", day = 20, month = 11)
        openNew()
        h.tap("卖出", typeTab("卖出"))
        h.tap("标的", securityChip("比特币"))
        digits("0.06")
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("90000")
        h.see("合计拿回", hasText("合计拿回") and hasText("₮5,400.00"))

        val before = dump(id)
        h.tap("保存", save)
        h.see("卖超提示", message("卖不了：12月11日这时只持有 0.055 BTC，想卖 0.06。"))
        h.see("卖超提示第二句", message("补录以前的卖出、或者删改买入，也会这样检查，没通过就不保存。"))
        h.see("还在记一笔页", entry)
        assertEquals(before, dump(id))

        rule.onNode(save).assertIsEnabled()
        h.tap("数量那一行", fieldRow("数量"))
        erase(1)
        digits("5")
        h.tap("保存", save)
        h.until("库里四笔") { tradeCount(id) == 4 }
        assertEquals(row(4, s, "SELL", nowMinute, 5_000_000, 9_000_000_000_000, 0, 450_000), rows(id)[3])
        h.see("回到总览", INVEST_OVERVIEW)
    }

    @Test
    fun `an oversell of a security with an all-digit code counts in shares, not in the code`() {
        val id = invest()
        val p = portfolio(id, "组合A")
        val s = security(id, p, "沪深300ETF", "510300")
        trade(id, s, TradeType.BUY, "30000", "3.912")
        openNew()

        scrollTap("沪深300ETF", securityChip("沪深300ETF"))
        h.tap("卖出", typeTab("卖出"))
        digits("40000")
        scrollTap("成交价", fieldRow("成交价"))
        digits("4")
        h.tap("保存", save)

        h.see("卖超提示按份说", message("卖不了：12月11日这时只持有 30,000 份，想卖 40,000。"))
        assertEquals(1, tradeCount(id))
    }

    @Test
    fun `M7-14_04 dividend hides price and fee, previews the dilution and saves zeros`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "红利ETF", "510880")
        trade(id, s, TradeType.BUY, "20000", "3.105")
        openNew()
        h.tap("分红", typeTab("分红"))
        h.tap("标的", securityChip("红利ETF"))
        h.see("多得份额", fieldRow("多得份额"))
        assertEquals(0, h.count(hasText("成交价")))
        assertEquals(0, h.count(hasText("手续费")))
        assertEquals(0, h.count(hasText("合计", substring = true)))
        digits("200")
        h.see("分红预览", hasText("分红后：持仓 20,200 份 · 摊薄成本 3.074（原 3.105）"))
        h.see("分红说明", hasText("分红不花钱，所以成本被摊薄"))
        h.tap("保存", save)
        h.until("库里两笔") { tradeCount(id) == 2 }
        assertEquals(row(2, s, "DIVIDEND", nowMinute, 20_000_000_000, 0, 0, 0), rows(id)[1])
    }

    @Test
    fun `M7-14_05 a new security is added inline and selected, and a duplicate code is refused`() {
        val id = invest()
        val p = portfolio(id, "组合A")
        security(id, p, "沪深300ETF", "510300")
        openNew()
        scrollTap("新标的", tappable("＋ 新标的"))
        addSecurity("纳指ETF", "513100")
        h.see("新标的被选中", securityChip("纳指ETF") and isSelected())
        assertEquals(
            listOf("$p|沪深300ETF|510300|0", "$p|纳指ETF|513100|1"),
            h.on(id) { l -> l.db.rawRows("SELECT portfolioId, name, code, sortOrder FROM invest_security ORDER BY id") },
        )

        val before = dump(id)
        scrollTap("新标的", tappable("＋ 新标的"))
        addSecurity("别名", "513100")
        h.see("代码重复", hasText("代码已存在"))
        assertEquals(before, dump(id))
    }

    private fun addSecurity(name: String, code: String) {
        val nameField = hasSetTextAction() and hasText("名称", substring = true)
        val codeField = hasSetTextAction() and hasText("代码", substring = true)
        h.see("名称框", nameField)
        rule.onNode(nameField).performTextInput(name)
        rule.onNode(codeField).performTextInput(code)
        rule.waitForIdle()
        h.tap("添加", tappable("添加"))
    }

    /** M7-10.06 的数据：BUY 100 @ 10，SELL 40 @ 12。 */
    private fun buyAndSell(id: Long): Long {
        val s = security(id, portfolio(id, "组合A"), "测试股", "TESTA")
        trade(id, s, TradeType.BUY, "100", "10", day = 1)
        trade(id, s, TradeType.SELL, "40", "12", day = 2)
        return s
    }

    @Test
    fun `M7-14_06 editing and deleting a trade, with confirmation`() {
        val id = invest()
        val s = buyAndSell(id)
        val buyAt = UiFixture.at(2026, 12, 1, 9, 30)

        val first = openEditor(id, 1)
        h.see("预填数量", fieldRow("数量") and hasText("100"))
        h.see("预填价格", fieldRow("成交价") and hasText("10"))
        h.tap("成交价那一行", fieldRow("成交价"))
        erase(2)
        digits("11")
        h.tap("保存", save)
        closes(first)
        assertEquals(row(1, s, "BUY", buyAt, 10_000_000_000, 1_100_000_000, 0, 110_000), rows(id)[0])
        val afterEdit = position(id, s)
        assertEquals(4_000L, afterEdit.position.realizedTotalMinor)
        assertEquals(1_033_333_333L, afterEdit.dilutedCostE8)

        val second = openEditor(id, 2)
        h.see("预填卖出数量", fieldRow("数量") and hasText("40"))
        h.see("默认选中卖出", typeTab("卖出") and isSelected())
        val before = dump(id)
        h.tap("删除", tappable("删除"))
        h.see("确认框", inDialog("取消"))
        h.tap("取消", inDialog("取消"))
        stays(second)
        assertEquals(before, dump(id))
        h.tap("删除", tappable("删除"))
        h.tap("确认删除", inDialog("删除"))
        closes(second)
        assertEquals(1, tradeCount(id))
        val afterDelete = position(id, s)
        assertEquals(10_000_000_000L to 0L, afterDelete.position.qtyE8 to afterDelete.position.realizedTotalMinor)
    }

    @Test
    fun `M7-14_07 moving a sell before its buy is refused`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股", "TESTA")
        trade(id, s, TradeType.BUY, "10", "5", day = 1)
        trade(id, s, TradeType.SELL, "5", "6", day = 5)
        val editor = openEditor(id, 2)
        h.see("时间按钮是原来的时间", timeChip and hasText("12月5日 09:30"))
        val before = dump(id)
        rule.runOnIdle { editor.vm.setDate(LocalDate.of(2026, 11, 30)) }
        h.see("时间按钮改了", timeChip and hasText("11月30日 09:30"))
        h.tap("保存", save)
        h.see("卖超提示", message("卖不了：11月30日这时只持有 0 TESTA，想卖 5。"))
        stays(editor)
        assertEquals(before, dump(id))
    }

    @Test
    fun `M7-14_08 defaults are the last used portfolio, buy and now`() {
        val id = invest()
        security(id, portfolio(id, "组合A"), "沪深300ETF")
        security(id, portfolio(id, "组合B", InvestCurrency.USD), "标普500")
        openNew()
        h.see("第一次默认第一个组合", portfolioChip and hasText("组合A"))
        h.tap("组合按钮", portfolioChip)
        h.tap("选组合B", option and hasText("组合B"))
        h.tap("标的", securityChip("标普500"))
        digits("1")
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("500")
        h.tap("保存", save)
        h.see("回到总览", INVEST_OVERVIEW)

        fun checkDefaults() {
            h.tap("加号", plusButton)
            h.see("组合是上次用的", portfolioChip and hasText("组合B"))
            h.see("默认买入", typeTab("买入") and isSelected())
            h.see("时间是现在", timeChip and hasText("12月11日 10:00"))
        }
        checkDefaults()
        h.restart()
        h.see("总览", INVEST_OVERVIEW)
        checkDefaults()
    }

    @Test
    fun `M7-14_09 a future time is refused and shown on the time field`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        val editor = openEditor(id, null)
        h.tap("标的", securityChip("测试股"))
        digits("1")
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("2")
        rule.runOnIdle { editor.vm.setTime(11, 0) }
        h.see("时间按钮", timeChip and hasText("12月11日 11:00"))
        val before = dump(id)
        h.tap("保存", save)
        h.see("时间错误", hasTestTag(INVEST_TIME_ERROR_TAG) and hasText("时间不能晚于现在"))
        stays(editor)
        assertEquals(before, dump(id))

        // 改回过去的时间后能存
        rule.runOnIdle { editor.vm.setTime(9, 0) }
        h.until("时间错误消失") { h.count(hasTestTag(INVEST_TIME_ERROR_TAG)) == 0 }
        h.tap("保存", save)
        closes(editor)
        assertEquals(listOf(row(1, s, "BUY", UiFixture.at(2026, 12, 11, 9, 0), 100_000_000, 200_000_000, 0, 200)), rows(id))
    }

    @Test
    fun `M7-14_09b editing a stored future trade shows the time error`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        trade(id, s, TradeType.BUY, "1", "2", day = 5)
        h.files.now = UiFixture.at(2026, 12, 3, 10, 0)
        val editor = openEditor(id, 1)
        h.see("预填", fieldRow("数量") and hasText("1"))
        val before = dump(id)
        h.tap("保存", save)
        h.see("时间错误", hasTestTag(INVEST_TIME_ERROR_TAG) and hasText("时间不能晚于现在"))
        stays(editor)
        assertEquals(before, dump(id))
    }

    @Test
    fun `M7-14_09c the time chip opens a date picker and then a time picker`() {
        val id = invest()
        security(id, portfolio(id, "组合A"), "测试股")
        openEditor(id, null)
        h.see("时间按钮", timeChip and hasText("12月11日 10:00"))
        h.tap("时间按钮", timeChip)
        h.tap("日期确定", inDialog("确定"))
        h.tap("时间确定", inDialog("确定"))
        h.until("对话框关了") { h.count(inDialog("确定")) == 0 }
        h.see("时间没变", timeChip and hasText("12月11日 10:00"))
    }

    @Test
    fun `M7-14_10 a double tap on save records exactly one trade`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "沪深300ETF")
        openNew()
        h.tap("标的", securityChip("沪深300ETF"))
        digits("5000")
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("4.080")
        val before = tradeCount(id)

        rule.mainClock.autoAdvance = false
        rule.onNode(save).performClick()
        rule.onNode(save).performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        h.see("回到总览", INVEST_OVERVIEW)
        assertEquals(before + 1, tradeCount(id))
        assertEquals(listOf(row(1, s, "BUY", nowMinute, 500_000_000_000, 408_000_000, 0, 2_040_000)), rows(id))
    }

    @Test
    fun `M7-14_10b save is greyed out while the write is in flight`() {
        val id = invest()
        security(id, portfolio(id, "组合A"), "沪深300ETF")
        val editor = openEditor(id, null)
        h.tap("标的", securityChip("沪深300ETF"))
        digits("1")
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("1")
        val db = h.on(id) { it.db }

        // 占住写事务，让这次保存停在半路
        val entered = CountDownLatch(1)
        val gate = CompletableDeferred<Unit>()
        val holder = CoroutineScope(Dispatchers.IO).launch {
            db.withTransaction {
                entered.countDown()
                gate.await()
            }
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            rule.onNode(save).assertIsEnabled()
            rule.onNode(save).performClick()
            rule.waitForIdle()
            rule.onNode(save).assertIsNotEnabled()
            assertTrue(!editor.closed)
        } finally {
            gate.complete(Unit)
            runBlocking { holder.join() }
        }
        closes(editor)
        assertEquals(1, tradeCount(id))
    }

    @Test
    fun `M7-14_11 the edit screen can change the type`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股", "TESTA")
        trade(id, s, TradeType.BUY, "10", "5", day = 1)
        trade(id, s, TradeType.BUY, "5", "6", day = 2)
        val at2 = UiFixture.at(2026, 12, 2, 9, 30)

        val toSell = openEditor(id, 2)
        h.see("预填", fieldRow("数量") and hasText("5"))
        h.tap("卖出", typeTab("卖出"))
        h.tap("保存", save)
        closes(toSell)
        assertEquals(row(2, s, "SELL", at2, 500_000_000, 600_000_000, 0, 3_000), rows(id)[1])
        assertEquals(500_000_000L, position(id, s).position.qtyE8)

        val toDividend = openEditor(id, 2)
        h.see("预填", fieldRow("数量") and hasText("5"))
        h.tap("分红", typeTab("分红"))
        h.until("价格手续费行隐藏") { h.count(hasText("成交价")) == 0 && h.count(hasText("手续费")) == 0 }
        h.tap("保存", save)
        closes(toDividend)
        assertEquals(row(2, s, "DIVIDEND", at2, 500_000_000, 0, 0, 0), rows(id)[1])
        assertEquals(1_500_000_000L, position(id, s).position.qtyE8)

        // 第一笔买入改成卖出：当时没有持仓
        val refused = openEditor(id, 1)
        h.see("预填", fieldRow("数量") and hasText("10"))
        h.tap("卖出", typeTab("卖出"))
        val before = dump(id)
        h.tap("保存", save)
        h.see("卖超提示", message("卖不了：12月1日这时只持有 0 TESTA，想卖 10。"))
        stays(refused)
        assertEquals(before, dump(id))
    }

    @Test
    fun `M7-14_12 editing offers only portfolios of the same currency`() {
        val id = invest()
        val a = portfolio(id, "组合A")
        val etf = security(id, a, "沪深300ETF")
        trade(id, etf, TradeType.BUY, "100", "4")
        val b = portfolio(id, "A股备用")
        val other = security(id, b, "沪深300")
        portfolio(id, "组合B", InvestCurrency.USD)
        portfolio(id, "组合C", InvestCurrency.USDT)

        val editor = openEditor(id, 1)
        h.see("组合是这笔的组合", portfolioChip and hasText("组合A"))
        h.tap("组合按钮", portfolioChip)
        h.see("可选 A股备用", option and hasText("A股备用"))
        assertEquals(2, h.count(option))
        assertEquals(1, h.count(option and hasText("组合A")))
        assertEquals(0, h.count(hasText("组合B")))
        assertEquals(0, h.count(hasText("组合C")))
        h.tap("A股备用", option and hasText("A股备用"))
        h.tap("标的", securityChip("沪深300"))
        h.tap("保存", save)
        closes(editor)
        assertEquals(row(1, other, "BUY", UiFixture.at(2026, 12, 1, 9, 30), 10_000_000_000, 400_000_000, 0, 40_000), rows(id)[0])
        assertEquals(0L, position(id, etf).position.qtyE8)
        assertEquals(10_000_000_000L, position(id, other).position.qtyE8)

        openEditor(id, null)
        h.tap("组合按钮", portfolioChip)
        h.until("新记一笔时四个组合都在") { h.count(option) == 4 }
    }

    @Test
    fun `M7-14_12b editing a USD trade offers only USD portfolios`() {
        val id = invest()
        security(id, portfolio(id, "组合A"), "沪深300ETF")
        val us = security(id, portfolio(id, "组合B", InvestCurrency.USD), "标普500")
        portfolio(id, "美股备用", InvestCurrency.USD)
        trade(id, us, TradeType.BUY, "1", "500")
        openEditor(id, 1)
        h.see("组合是组合B", portfolioChip and hasText("组合B"))
        h.tap("组合按钮", portfolioChip)
        h.until("只有两个美元组合") { h.count(option) == 2 }
        assertEquals(1, h.count(option and hasText("美股备用")))
        assertEquals(0, h.count(hasText("组合A")))
    }

    // ---------- 备注 ----------

    @Test
    fun `note is saved trimmed with a new trade`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        openNew()
        h.tap("标的", securityChip("测试股"))
        digits("1")
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("2")
        h.see("备注框", noteField)
        rule.onNode(noteField).performScrollTo().performTextInput("  定投 第3期 ")
        rule.waitForIdle()
        h.tap("保存", save)
        h.until("库里一笔") { tradeCount(id) == 1 }
        assertEquals(listOf(row(1, s, "BUY", nowMinute, 100_000_000, 200_000_000, 0, 200, "定投 第3期")), rows(id))
    }

    @Test
    fun `note is read back when editing and can be changed or cleared`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        trade(id, s, TradeType.BUY, "1", "2", note = "原备注")
        val at = UiFixture.at(2026, 12, 1, 9, 30)

        val first = openEditor(id, 1)
        h.see("读出备注", noteField and hasText("原备注"))
        rule.onNode(noteField).performScrollTo().performTextReplacement("新备注")
        rule.waitForIdle()
        h.tap("保存", save)
        closes(first)
        assertEquals(row(1, s, "BUY", at, 100_000_000, 200_000_000, 0, 200, "新备注"), rows(id).single())

        val second = openEditor(id, 1)
        h.see("读出新备注", noteField and hasText("新备注"))
        rule.onNode(noteField).performScrollTo().performTextReplacement("")
        rule.waitForIdle()
        h.tap("保存", save)
        closes(second)
        assertEquals(row(1, s, "BUY", at, 100_000_000, 200_000_000, 0, 200), rows(id).single())
    }

    @Test
    fun `repository keeps the old note when a draft has no note`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        trade(id, s, TradeType.BUY, "1", "2", note = "留着")
        h.on(id) { l ->
            savedId(l.invest.updateTrade(1, TradeDraft(TradeType.BUY, s, "3", "2", "", nowMinute)))
            assertEquals("留着", l.invest.trade(1)?.note)
            assertEquals(300_000_000L, l.invest.trade(1)?.qtyE8)
            assertNull(l.invest.trade(99))
            val refused = l.invest.updateTrade(1, TradeDraft(TradeType.BUY, s, "3", "2", "", nowMinute + 3_600_000, "不该写进去"))
            assertTrue(refused is TradeResult.Refused)
            assertEquals("留着", l.invest.trade(1)?.note)
        }
    }

    @Test
    fun `typed numbers show thousands separators and are saved unchanged`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        openNew()
        h.tap("标的", securityChip("测试股"))
        digits("5000.")
        h.see("数量带千分位，末尾的小数点还在", fieldRow("数量") and hasText("5,000."))
        digits("50")
        h.see("小数部分不分组，末尾的 0 不吞", fieldRow("数量") and hasText("5,000.50"))
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("1234")
        h.see("价格带千分位", fieldRow("成交价") and hasText("1,234"))
        h.tap("保存", save)
        h.until("库里一笔") { tradeCount(id) == 1 }
        assertEquals(listOf(row(1, s, "BUY", nowMinute, 500_050_000_000, 123_400_000_000, 0, 617_061_700)), rows(id))
    }

    // ---------- 分红清空价格和手续费 ----------

    @Test
    fun `switching to dividend clears price and fee so hidden input never blocks saving`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        openNew()
        h.tap("标的", securityChip("测试股"))
        digits("7")
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("123")
        h.tap("手续费那一行", fieldRow("手续费"))
        digits("1.234") // 手续费三位小数本来存不了
        h.tap("分红", typeTab("分红"))
        h.tap("买入", typeTab("买入"))
        h.see("价格清空了", fieldRow("成交价"))
        assertEquals(0, h.count(hasText("123")))
        assertEquals(0, h.count(hasText("1.234")))
        h.tap("分红", typeTab("分红"))
        h.tap("保存", save)
        h.until("库里一笔") { tradeCount(id) == 1 }
        assertEquals(listOf(row(1, s, "DIVIDEND", nowMinute, 700_000_000, 0, 0, 0)), rows(id))
    }

    // ---------- 删除被拒、别处删掉了、读不出来 ----------

    @Test
    fun `deleting a buy that a later sell depends on is refused`() {
        val id = invest()
        buyAndSell(id)
        val editor = openEditor(id, 1)
        h.see("预填", fieldRow("数量") and hasText("100"))
        val before = dump(id)
        h.tap("删除", tappable("删除"))
        h.tap("确认删除", inDialog("删除"))
        h.see("卖超提示", message("卖不了：12月2日这时只持有 0 TESTA，想卖 40。"))
        stays(editor)
        assertEquals(before, dump(id))
    }

    @Test
    fun `saving for a security deleted elsewhere shows a message instead of crashing`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        openNew()
        h.tap("标的", securityChip("测试股"))
        digits("1")
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("2")
        h.on(id) { l -> l.invest.deleteSecurity(s) }
        h.tap("保存", save)
        h.see("没保存的提示", message("没有保存"))
        h.see("还在记一笔页", entry)
        rule.onNode(save).assertIsEnabled()
        assertEquals(0, tradeCount(id))
    }

    @Test
    fun `saving or deleting a trade deleted elsewhere shows a message`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        trade(id, s, TradeType.BUY, "1", "2")
        val editor = openEditor(id, 1)
        h.see("预填", fieldRow("数量") and hasText("1"))
        h.on(id) { l -> l.invest.deleteTrade(1) }
        h.tap("保存", save)
        h.see("没保存的提示", message("没有保存"))
        stays(editor)
        assertEquals(0, tradeCount(id))
        h.tap("删除", tappable("删除"))
        h.tap("确认删除", inDialog("删除"))
        h.see("没删成的提示", message("没有删除"))
        stays(editor)
    }

    @Test
    fun `adding a security to a portfolio deleted elsewhere shows a message`() {
        val id = invest()
        val p = portfolio(id, "组合A")
        openNew()
        scrollTap("新标的", tappable("＋ 新标的"))
        h.on(id) { l -> l.invest.deletePortfolio(p) }
        addSecurity("纳指ETF", "513100")
        h.see("没添加的提示", message("没有添加"))
        assertEquals(0, h.files.count("ledger_$id.db", "invest_security"))
    }

    @Test
    fun `editing a trade that no longer exists never records a new one`() {
        val id = invest()
        security(id, portfolio(id, "组合A"), "测试股")
        openEditor(id, 42)
        h.see("提示", message("这笔交易已经不在了"))
        rule.onNode(save).assertIsNotEnabled()
        assertEquals(0, tradeCount(id))
    }

    @Test
    fun `a failing snapshot shows a message instead of crashing`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        // 库里塞一笔卖超的坏数据，让 snapshot() 抛异常
        h.on(id) { l ->
            l.db.openHelper.writableDatabase.execSQL(
                "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) " +
                    "VALUES ($s, 'SELL', 1, 100000000, 100000000, 0, 100, '')",
            )
        }
        h.tap("加号", plusButton)
        h.see("读取失败的提示", message("读取失败"))
        rule.onNode(save).assertIsNotEnabled()
    }

    @Test
    fun `saving without a quantity says so, and filling it in saves`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        openNew()
        h.tap("标的", securityChip("测试股"))
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("2")
        h.tap("保存", save)
        h.see("提示", message("请填数量"))
        h.see("页面不关", entry)
        assertEquals(0, tradeCount(id))

        h.tap("数量那一行", fieldRow("数量"))
        digits("3")
        h.tap("再保存", save)
        h.until("库里一笔") { tradeCount(id) == 1 }
        assertEquals(listOf(row(1, s, "BUY", nowMinute, 300_000_000, 200_000_000, 0, 600)), rows(id))
    }

    @Test
    fun `the 00 key appends two zeros and does nothing on an empty field`() {
        val id = invest()
        val s = security(id, portfolio(id, "组合A"), "测试股")
        openNew()
        h.tap("标的", securityChip("测试股"))
        h.tap("空的时候按 00", key("00"))
        digits("5")
        h.tap("00", key("00"))
        h.tap("成交价那一行", fieldRow("成交价"))
        digits("2")
        h.tap("保存", save)
        h.until("库里一笔") { tradeCount(id) == 1 }
        assertEquals(listOf(row(1, s, "BUY", nowMinute, 50_000_000_000, 200_000_000, 0, 100_000)), rows(id))
    }

    @Test
    fun `without any portfolio the screen says to create one first`() {
        val id = invest()
        openNew()
        h.see("提示", hasText("先建一个组合"))
        assertEquals(0, h.count(hasText("＋ 新标的")))
        assertEquals(0, tradeCount(id))
    }
}
