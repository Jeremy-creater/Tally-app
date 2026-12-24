package app.tally.ui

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
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.ExchangeError
import app.tally.core.invest.ExchangeField
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestInputError
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.ExchangeSaveResult
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.ui.invest.INVEST_EXCHANGE_CARD_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_CHANNEL_OPTION_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_CURRENCY_OPTION_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_FROM_CURRENCY_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_FROM_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_MONTH_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_PANEL_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_ROW_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_TIME_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_TO_CURRENCY_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_TO_TAG
import app.tally.ui.invest.INVEST_FLOW_TAG
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import app.tally.ui.invest.exchangeMessage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * M8 WI-9：投资账本的“兑换”页（PRD F13-1、F13-5 至 F13-8，效果图 ⑧）。真文件、真 MainActivity，全部假数据。
 * 期望值是手算的。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestExchangeTest {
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

    private fun invest(name: String = "投资"): Long {
        val id = h.create(name, type = LedgerType.INVESTMENT)
        h.switchTo(id)
        return id
    }

    private fun exchange(
        id: Long,
        from: InvestCurrency,
        fromAmount: String,
        to: InvestCurrency,
        toAmount: String,
        month: Int,
        day: Int,
        channel: String = "",
        note: String = "",
    ): Long = h.on(id) { l ->
        val r = l.invest.saveExchange(
            ExchangeDraft(from, to, fromAmount, toAmount, UiFixture.at(2026, month, day, 9, 30), channel, note),
        )
        (r as ExchangeSaveResult.Saved).id
    }

    /** 四笔假数据（X4）。 */
    private fun seedX4(id: Long) {
        exchange(id, InvestCurrency.CNY, "10000", InvestCurrency.USDT, "1389.47", 12, 9, "C2C")
        exchange(id, InvestCurrency.CNY, "20000", InvestCurrency.USDT, "2785.52", 11, 15, "C2C")
        exchange(id, InvestCurrency.USDT, "500", InvestCurrency.CNY, "3612.50", 12, 2, "C2C")
        exchange(id, InvestCurrency.USD, "1000", InvestCurrency.USDT, "998.60", 11, 28, "券商出金")
    }

    /** id|时间|换出币种|换出分|换入币种|换入 E8（放大 1e8）|渠道|备注。[row] 的换入金额按“分”写，里面乘 1e6。 */
    private fun rows(id: Long): List<String> = h.on(id) { l ->
        l.db.rawRows(
            "SELECT id, occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note FROM invest_exchange ORDER BY id",
        )
    }

    private fun row(id: Long, at: Long, from: String, fromMinor: Long, to: String, toMinor: Long, channel: String = "", note: String = "") =
        "$id|$at|$from|$fromMinor|$to|${toMinor * 1_000_000L}|$channel|$note"

    // ---------- 界面 ----------

    private val page = hasTestTag(INVEST_EXCHANGE_TAG)
    private val panel = hasTestTag(INVEST_EXCHANGE_PANEL_TAG)
    private val inPanel = hasAnyAncestor(panel)
    private val card = hasTestTag(INVEST_EXCHANGE_CARD_TAG)
    private val listRow = hasTestTag(INVEST_EXCHANGE_ROW_TAG)
    private val month = hasTestTag(INVEST_EXCHANGE_MONTH_TAG)
    private val fromRow = hasTestTag(INVEST_EXCHANGE_FROM_TAG)
    private val toRow = hasTestTag(INVEST_EXCHANGE_TO_TAG)
    private val fromCurrency = hasTestTag(INVEST_EXCHANGE_FROM_CURRENCY_TAG)
    private val toCurrency = hasTestTag(INVEST_EXCHANGE_TO_CURRENCY_TAG)
    private val timeChip = hasTestTag(INVEST_EXCHANGE_TIME_TAG)
    private val tradeEntry = hasTestTag(INVEST_TRADE_ENTRY_TAG)
    private val addButton = tappable("新增兑换")
    private val save = tappable("保存") and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))
    private val delete = tappable("删除") and inPanel
    private val swap = hasContentDescription("交换换出和换入") and hasClickAction()
    private val close = hasContentDescription("关闭") and hasClickAction() and inPanel
    private val channelField = hasSetTextAction() and hasText("渠道（可不填）", substring = true)
    private val noteField = hasSetTextAction() and hasText("备注（可不填）", substring = true)

    private fun key(label: String): SemanticsMatcher =
        hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))

    private val backspace = hasContentDescription("退格") and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))

    private fun text(value: String): SemanticsMatcher = hasText(value, substring = true)

    private fun inDialog(value: String): SemanticsMatcher = hasText(value) and hasClickAction() and hasAnyAncestor(isDialog())

    private fun digits(value: String) {
        for (c in value) h.tap("键盘 $c", key(c.toString()))
    }

    private fun erase(times: Int) = repeat(times) { h.tap("退格", backspace) }

    /** 面板里可滚动区域的节点：先滚到看得见再点。 */
    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** 渠道、备注默认收成小按钮（效果图 ⑧），要打字先点开。 */
    private fun open(chip: String) = scrollTap("小按钮", hasTestTag(chip))

    private fun type(field: SemanticsMatcher, value: String) {
        if (h.count(field) == 0) open(if (field == channelField) "exchangeChannelChip" else "exchangeNoteChip")
        h.see("输入框", field)
        rule.onNode(field).performScrollTo().performTextReplacement(value)
        rule.waitForIdle()
    }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** 打开 App，进兑换页。 */
    private fun openExchange() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("兑换", bottomTab("兑换"))
        h.see("兑换页", page)
    }

    private fun openNew() {
        h.tap("加号", plusButton)
        h.see("面板", panel)
        h.see("面板标题", hasText("新增兑换") and inPanel)
    }

    /** 填换出、换入两个金额（面板刚打开时焦点在换出）。 */
    private fun fill(from: String, to: String) {
        h.tap("换出行", fromRow)
        digits(from)
        h.tap("换入行", toRow)
        digits(to)
    }

    private fun pickCurrency(button: SemanticsMatcher, code: String) {
        scrollTap("币种按钮", button)
        h.tap("币种 $code", hasText(code) and hasTestTag(INVEST_EXCHANGE_CURRENCY_OPTION_TAG))
    }

    private fun closed() = h.until("面板关了") { h.count(panel) == 0 }

    private fun assertEmptyForm() {
        h.see("换出 CNY", fromCurrency and hasText("CNY", substring = true))
        h.see("换入 USDT", toCurrency and hasText("USDT", substring = true))
        h.see("换出没填", fromRow and text("填金额"))
        h.see("换入没填", toRow and text("填金额"))
        assertEquals("上一次的渠道不该还在", 0, h.count(channelField and text("旧渠道")))
        assertEquals("上一次的备注不该还在", 0, h.count(noteField and text("旧备注")))
        assertEquals("不该是修改", 0, h.count(hasText("修改兑换")))
        assertEquals("新增时没有删除", 0, h.count(delete))
    }

    // ---------- 用例 ----------

    @Test
    fun `channel and note start as small chips and the chip shows the chosen channel`() {
        val id = invest()
        seedX4(id)
        openExchange()
        openNew()
        assertEquals(0, h.count(channelField))
        assertEquals(0, h.count(noteField))
        h.see("渠道小按钮", hasTestTag("exchangeChannelChip") and hasText("渠道"))
        h.see("备注小按钮", hasTestTag("exchangeNoteChip") and hasText("备注"))

        type(channelField, "柜台")
        h.see("按钮上写着渠道", hasTestTag("exchangeChannelChip") and hasText("渠道：柜台"))
        type(channelField, "")
        assertEquals("清空了输入框也不收起", 1, h.count(channelField))
    }

    @Test
    fun `the amount received keeps 8 decimals from typing to the list and the card`() {
        val id = invest()
        openExchange()
        h.tap("新增兑换", addButton)
        h.see("面板", panel)
        fill("7230.5", "1003.12345678")
        h.see("换入金额原样显示 8 位", toRow and text("1,003.12345678"))
        h.tap("保存", save)
        closed()

        assertEquals(listOf("1|$nowMinute|CNY|723050|USDT|100312345678|"), rows(id).map { it.substringBeforeLast("|") })
        h.see("换入", listRow and text("+1,003.12345678"))
        h.see("净换入", card and text("净换入 1,003.12345678 USDT"))
        h.see("花费", card and text("花费 ¥7,230.50"))
    }

    @Test
    fun `M8-9_01 the empty state adds the first exchange and the list and card show it`() {
        val id = invest()
        openExchange()
        h.see("标题", hasText("货币兑换"))
        h.see("空状态", hasText("还没有兑换记录"))
        assertEquals(0, h.count(card))
        assertEquals("不做搜索", 0, h.count(hasContentDescription("搜索")))

        h.tap("新增兑换", addButton)
        h.see("面板", panel)
        assertEmptyForm()
        h.see("默认时间是现在", timeChip and text("12月11日 10:00"))
        fill("10000", "1389.47")
        h.see("换出金额", fromRow and text("10,000"))
        h.see("换入金额", toRow and text("1,389.47"))
        h.tap("保存", save)
        closed()

        assertEquals(listOf(row(1, nowMinute, "CNY", 1_000_000, "USDT", 138_947)), rows(id))
        h.see("记录行", listRow and text("CNY → USDT"))
        h.see("行上的日期和汇率", listRow and text("12月11日 · 汇率 7.197"))
        h.see("换出", listRow and text("−10,000.00"))
        h.see("换入", listRow and text("+1,389.47"))
        h.see("卡片标题", card and text("CNY ⇄ USDT"))
        h.see("净换入", card and text("净换入 1,389.47 USDT"))
        h.see("花费", card and text("花费 ¥10,000.00"))
        h.see("只有一个平均价", card and text("平均 7.197"))
        assertEquals("没卖过就不显示拿回", 0, h.count(card and text("拿回")))
        h.see("月份", month and text("2026年12月") and text("1 笔"))
        assertEquals(0, h.count(hasText("还没有兑换记录")))
    }

    @Test
    fun `M8-9_02 pair cards and monthly list show the core figures`() {
        val id = invest()
        seedX4(id)
        openExchange()

        h.see("第一对", card and text("CNY ⇄ USDT"))
        h.see("净换入", card and text("净换入 3,674.99 USDT"))
        h.see("花费和拿回", card and text("花费 ¥30,000.00 · 拿回 ¥3,612.50"))
        h.see("两个均价", card and text("平均买价 7.186 · 卖价 7.225"))
        h.see("第二对", card and text("USDT ⇄ USD"))
        h.see("净换出", card and text("净换出 1,000.00 USD"))
        h.see("只有卖出", card and text("拿回 ₮998.60"))
        h.see("一个均价", card and text("平均 0.9986"))
        assertEquals(2, h.count(card))
        assertTrue("最近用过的币种对在前", left(card and text("CNY ⇄ USDT")) < left(card and text("USDT ⇄ USD")))

        h.see("12 月", month and text("2026年12月") and text("2 笔"))
        h.see("11 月", month and text("2026年11月") and text("2 笔"))
        assertEquals(4, h.count(listRow))
        h.see("r1", listRow and text("12月9日 · 汇率 7.197 · C2C"))
        h.see("r3", listRow and text("12月2日 · 汇率 7.225 · C2C") and text("−500.00") and text("+3,612.50"))
        h.see("r4", listRow and text("11月28日 · 汇率 0.9986 · 券商出金") and text("USD → USDT"))
        h.see("r2", listRow and text("11月15日 · 汇率 7.180 · C2C") and text("−20,000.00") and text("+2,785.52"))
        val order = listOf(
            top(month and text("2026年12月")),
            top(listRow and text("12月9日")),
            top(listRow and text("12月2日")),
            top(month and text("2026年11月")),
            top(listRow and text("11月28日")),
            top(listRow and text("11月15日")),
        )
        assertEquals("新的在上", order.sorted(), order)
    }

    private fun top(m: SemanticsMatcher): Float = rule.onNode(m).fetchSemanticsNode().positionInRoot.y

    private fun left(m: SemanticsMatcher): Float = rule.onNode(m).fetchSemanticsNode().positionInRoot.x

    @Test
    fun `M8-9_03 the rate follows typing and swapping exchanges both sides but not the rate`() {
        val id = invest()
        openExchange()
        openNew()
        h.see("没填时没有汇率", text("汇率 1 USDT = — CNY（自动算）"))
        digits("10000")
        h.see("只填一边还没有汇率", text("汇率 1 USDT = — CNY（自动算）"))
        h.tap("换入行", toRow)
        digits("1000")
        h.see("汇率", text("汇率 1 USDT = 10.000 CNY（自动算）"))
        erase(4)
        digits("1389.47")
        h.see("改了就跟着变", text("汇率 1 USDT = 7.197 CNY（自动算）"))

        scrollTap("交换", swap)
        h.see("换出成了 USDT", fromCurrency and text("USDT"))
        h.see("换入成了 CNY", toCurrency and text("CNY"))
        h.see("金额也换了", fromRow and text("1,389.47"))
        h.see("金额也换了", toRow and text("10,000"))
        h.see("汇率不变", text("汇率 1 USDT = 7.197 CNY（自动算）"))

        h.tap("保存", save)
        closed()
        assertEquals(listOf(row(1, nowMinute, "USDT", 138_947, "CNY", 1_000_000)), rows(id))
        h.see("行上的汇率", listRow and text("汇率 7.197"))
    }

    @Test
    fun `M8-9_04 editing reuses the panel and changes only that record, delete asks first`() {
        val id = invest()
        exchange(id, InvestCurrency.CNY, "10000", InvestCurrency.USDT, "1389.47", 12, 9, "C2C", "第一笔")
        exchange(id, InvestCurrency.CNY, "20000", InvestCurrency.USDT, "2785.52", 11, 15, "C2C")
        val at1 = UiFixture.at(2026, 12, 9, 9, 30)
        val at2 = UiFixture.at(2026, 11, 15, 9, 30)
        val second = row(2, at2, "CNY", 2_000_000, "USDT", 278_552, "C2C")
        openExchange()

        h.tap("第一笔", listRow and text("12月9日"))
        h.see("修改面板", hasText("修改兑换") and inPanel)
        h.see("换出预填", fromRow and text("10,000.00"))
        h.see("换入预填", toRow and text("1,389.47"))
        h.see("时间预填", timeChip and text("12月9日 09:30"))
        h.see("渠道预填", channelField and text("C2C"))
        h.see("备注预填", noteField and text("第一笔"))
        h.tap("换入行", toRow)
        erase(7)
        digits("1400")
        h.tap("保存", save)
        closed()
        assertEquals(listOf(row(1, at1, "CNY", 1_000_000, "USDT", 140_000, "C2C", "第一笔"), second), rows(id))
        h.see("列表跟着变", listRow and text("+1,400.00"))
        h.see("卡片跟着变", card and text("净换入 4,185.52 USDT"))

        h.tap("第一笔", listRow and text("12月9日"))
        scrollTap("删除", delete)
        h.see("确认框", hasText("确定删除这笔兑换？"))
        h.tap("取消", inDialog("取消"))
        assertEquals(2, rows(id).size)
        h.see("面板还在", panel)

        scrollTap("删除", delete)
        h.tap("确认删除", inDialog("删除"))
        closed()
        assertEquals(listOf(second), rows(id))
        h.until("列表少一行") { h.count(listRow) == 1 }
        h.see("卡片跟着变", card and text("净换入 2,785.52 USDT"))
    }

    @Test
    fun `M8-9_05 bad input shows the reason and writes nothing`() {
        val id = invest()
        openExchange()
        openNew()

        fun refused(reason: String) {
            h.tap("保存", save)
            h.see(reason, text(reason))
            h.see("面板还在", panel)
            assertEquals("$reason：库里不该有东西", emptyList<String>(), rows(id))
        }

        refused("请填换出金额")
        h.see("换入也要填", text("请填换入金额"))

        fill("100", "10")
        pickCurrency(toCurrency, "CNY")
        h.see("同币种没有汇率", text("汇率 —（自动算）"))
        refused("换出和换入不能是同一种币")
        pickCurrency(toCurrency, "USDT")

        h.tap("换出行", fromRow)
        erase(3)
        digits("0.01")
        h.tap("换入行", toRow)
        erase(2)
        digits("1000000")
        refused("两边金额相差太大")

        h.tap("换出行", fromRow)
        erase(4)
        digits("1.234")
        refused("换出金额最多 2 位小数")

        erase(5)
        digits("0")
        refused("换出金额要大于 0")

        erase(1)
        digits("1000000000000")
        refused("换出金额太大了")

        erase(13)
        digits("100")
        h.tap("换入行", toRow)
        erase(7)
        digits("10")
        type(channelField, "一二三四五六七八九十一二三四五六七八九十一")
        refused("渠道最多 20 字")
        type(channelField, "")

        h.files.now = nowMinute - 86_400_000
        refused("时间不能晚于现在")

        h.files.now = nowMinute + 30_000
        h.tap("保存", save)
        closed()
        assertEquals(listOf(row(1, nowMinute, "CNY", 10_000, "USDT", 1_000)), rows(id))
    }

    @Test
    fun `M8-9_06 a used channel can be picked from the history and is saved with the note`() {
        val id = invest()
        seedX4(id)
        openExchange()
        openNew()
        val option = hasTestTag(INVEST_EXCHANGE_CHANNEL_OPTION_TAG)
        open("exchangeChannelChip")
        h.see("C2C", option and text("C2C"))
        assertEquals("不重复", 2, h.count(option))
        fill("100", "10")
        scrollTap("券商出金", option and text("券商出金"))
        h.see("填进渠道框", channelField and text("券商出金"))
        type(noteField, "出金备注")
        h.tap("保存", save)
        closed()
        assertEquals(row(5, nowMinute, "CNY", 10_000, "USDT", 1_000, "券商出金", "出金备注"), rows(id).last())
    }

    @Test
    fun `M8-9_07 plus opens the exchange panel on the exchange tab and trade entry elsewhere`() {
        invest()
        openExchange()
        openNew()
        assertEquals("兑换页的＋不该进记一笔", 0, h.count(tradeEntry))
        back()
        closed()
        h.see("返回只关面板", page)

        for ((tab, screen) in listOf("总览" to INVEST_OVERVIEW, "流水" to hasTestTag(INVEST_FLOW_TAG), "设置" to hasTestTag(INVEST_SETTINGS_TAG))) {
            h.tap(tab, bottomTab(tab))
            h.see(tab, screen)
            h.tap("加号", plusButton)
            h.see("$tab 上的＋是记一笔", tradeEntry)
            assertEquals(0, h.count(panel))
            back()
            h.see("回到$tab", screen)
        }
    }

    @Test
    fun `M8-9_08 a double tap on save writes exactly one row`() {
        val id = invest()
        openExchange()
        openNew()
        fill("10000", "1389.47")

        rule.mainClock.autoAdvance = false
        rule.onNode(save).performClick()
        rule.onNode(save).performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        closed()
        assertEquals(listOf(row(1, nowMinute, "CNY", 1_000_000, "USDT", 138_947)), rows(id))
    }

    @Test
    fun `M8-9_08b save is greyed out while the write is in flight`() {
        val id = invest()
        openExchange()
        openNew()
        fill("100", "10")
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
            h.see("面板还在", panel)
        } finally {
            gate.complete(Unit)
            runBlocking { holder.join() }
        }
        closed()
        assertEquals(1, rows(id).size)
    }

    @Test
    fun `M8-9_09a a half filled panel survives lock and unlock`() {
        val id = invest()
        runBlocking { h.hub.lockSettings.setPin("123456") }
        val scenario = h.launch()
        h.see("锁屏", hasText("输入密码"))
        h.enterPin("123456")
        h.see("总览", INVEST_OVERVIEW)
        h.tap("兑换", bottomTab("兑换"))
        openNew()
        fill("10000", "1389.47")
        type(channelField, "C2C")
        type(noteField, "半路上")

        scenario.moveToState(Lifecycle.State.CREATED)
        h.files.now += 61_000
        scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        h.see("锁屏", hasText("输入密码"))
        assertEquals("锁着时不画面板", 0, h.count(panel))
        h.enterPin("123456")

        h.see("面板还在", panel)
        h.see("换出还在", fromRow and text("10,000"))
        h.see("换入还在", toRow and text("1,389.47"))
        h.see("渠道还在", channelField and text("C2C"))
        h.see("备注还在", noteField and text("半路上"))
        h.tap("保存", save)
        closed()
        assertEquals(listOf(row(1, nowMinute, "CNY", 1_000_000, "USDT", 138_947, "C2C", "半路上")), rows(id))
    }

    @Test
    fun `M8-9_09b an old form never comes back after leaving, managing ledgers or switching`() {
        val id = invest()
        val other = h.create("投资乙", type = LedgerType.INVESTMENT)
        exchange(id, InvestCurrency.USD, "1000", InvestCurrency.HKD, "7800", 12, 9, "旧渠道", "旧备注")
        val before = rows(id)
        openExchange()

        // 改一笔改到一半，返回
        h.tap("那一笔", listRow and text("USD → HKD"))
        h.see("修改面板", hasText("修改兑换"))
        h.tap("关闭", close)
        closed()
        openNew()
        assertEmptyForm()

        // 新增填到一半，返回
        fill("5", "6")
        type(channelField, "旧渠道")
        type(noteField, "旧备注")
        back()
        closed()
        openNew()
        assertEmptyForm()
        back()

        // 改一笔 → 返回 → 管理账本 → 回来点＋
        h.tap("那一笔", listRow and text("USD → HKD"))
        h.see("修改面板", hasText("修改兑换"))
        back()
        h.tap("总览", bottomTab("总览"))
        h.tap("账本名", ledgerButton("投资"))
        h.tap("管理账本", tappable("管理账本"))
        h.see("管理账本页", hasText("管理账本"))
        back()
        h.see("回到总览", INVEST_OVERVIEW)
        h.tap("兑换", bottomTab("兑换"))
        h.see("兑换页", page)
        openNew()
        assertEmptyForm()
        fill("5", "6")
        back()

        // 换账本再换回来
        h.tap("总览", bottomTab("总览"))
        h.switchLedger("投资", "投资乙")
        h.tap("兑换", bottomTab("兑换"))
        h.see("乙没有记录", hasText("还没有兑换记录"))
        assertEquals("乙上看不到甲的记录", 0, h.count(listRow))
        openNew()
        assertEmptyForm()
        back()
        h.tap("总览", bottomTab("总览"))
        h.switchLedger("投资乙", "投资")
        h.tap("兑换", bottomTab("兑换"))
        openNew()
        assertEmptyForm()

        assertEquals("一路上什么都没写", before, rows(id))
        assertEquals(emptyList<String>(), rows(other))
    }

    @Test
    fun `M8-9_10 an exchange leaves the holdings alone, shows up in the flow tab and moves cash on the overview`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", InvestCurrency.CNY))
            val s = okId(l.invest.createSecurity(p, "沪深300ETF"))
            savedId(l.invest.saveTrade(TradeDraft(TradeType.BUY, s, "30000", "4.086", "0", UiFixture.at(2026, 12, 1, 10, 0))))
        }
        h.launch()
        h.see("总资产", hasText("¥122,580.00"))

        h.tap("兑换", bottomTab("兑换"))
        openNew()
        fill("10000", "1389.47")
        h.tap("保存", save)
        closed()
        assertEquals(1, rows(id).size)

        h.tap("流水", bottomTab("流水"))
        h.see("流水里有买卖那一笔", hasText("沪深300ETF", substring = true))
        h.see("流水里有兑换", hasText("换入 USDT"))
        h.see("转入徽标", hasText("转入"))
        h.see("金额", hasText("+₮1,389.47"))
        h.see("汇率和花费", hasText("汇率 7.197 · 花费 ¥10,000.00"))
        assertEquals("人民币那一侧不显示", 0, h.count(hasText("转出", substring = true)))
        h.see("两笔", hasText("2 笔", substring = true))

        h.tap("总览", bottomTab("总览"))
        h.see("持仓市值不动，现金出现了", hasText("现金余额", substring = true))
    }

    @Test
    fun `M8-9_12 an exchange can be backdated with the date picker`() {
        val id = invest()
        openExchange()
        openNew()
        fill("100", "10")
        scrollTap("时间按钮", timeChip)
        h.tap("日期 12 月 1 日", hasText("December 1, 2026", substring = true) and hasClickAction())
        h.tap("日期确定", inDialog("确定"))
        h.tap("时间确定", inDialog("确定"))
        h.see("时间按钮", timeChip and text("12月1日 10:00"))
        h.tap("保存", save)
        closed()
        assertEquals(listOf(row(1, UiFixture.at(2026, 12, 1, 10, 0), "CNY", 10_000, "USDT", 1_000)), rows(id))
    }

    @Test
    fun `M8-9_11 every validation error has its own plain message`() {
        for ((field, side) in listOf(ExchangeField.FROM_AMOUNT to "换出", ExchangeField.TO_AMOUNT to "换入")) {
            val expected = mapOf(
                InvestInputError.Empty to "请填${side}金额",
                InvestInputError.NotPositive to "${side}金额要大于 0",
                InvestInputError.Negative to "${side}金额不能是负数",
                InvestInputError.TooManyDecimals to "${side}金额最多 ${if (field == ExchangeField.TO_AMOUNT) 8 else 2} 位小数",
                InvestInputError.NotANumber to "${side}金额不是数字",
                InvestInputError.OverCap to "${side}金额太大了",
            )
            for ((error, message) in expected) assertEquals(message, exchangeMessage(field, ExchangeError.Input(error)))
        }
        assertEquals("请选好换出和换入的币种", exchangeMessage(ExchangeField.CURRENCY, ExchangeError.NoCurrency))
        assertEquals("换出和换入不能是同一种币", exchangeMessage(ExchangeField.CURRENCY, ExchangeError.SameCurrency))
        assertEquals("时间不能晚于现在", exchangeMessage(ExchangeField.TIME, ExchangeError.FutureTime))
        assertEquals("渠道最多 20 字", exchangeMessage(ExchangeField.CHANNEL, ExchangeError.ChannelTooLong))
        assertEquals("两边金额相差太大", exchangeMessage(ExchangeField.RATE, ExchangeError.RateOutOfRange))
    }

    // ---------- F16-3：兑换自动计入资金（0.12.0） ----------

    @Test
    fun `the exchange panel has no source or destination choice, only what the cash will do`() {
        val id = invest()
        openExchange()
        openNew()
        fill("9000", "1234.56781234")
        h.see("换入现金和净转入", text("USDT现金 +1,234.56781234，净转入 +9,000.00（人民币）"))
        assertEquals(0, h.count(hasText("来自", substring = true)))
        assertEquals(0, h.count(hasText("账本外", substring = true)))
        assertEquals(0, h.count(hasText("去向", substring = true)))
    }

    @Test
    fun `an exchange recorded long ago with the old outside flags is cash now, with no notice and shown in the flow`() {
        val id = invest()
        h.on(id) { l ->
            l.invest.saveExchange(ExchangeDraft(InvestCurrency.CNY, InvestCurrency.USDT, "80000", "11111.22223333", UiFixture.at(2026, 11, 1, 9, 30), "", "", fromExternal = true, toExternal = true))
        }
        openExchange()
        h.see("列表", listRow)
        assertEquals(0, h.count(text("还是旧记录")))
        assertEquals(0, h.count(hasText("一键", substring = true)))
        h.tap("流水", bottomTab("流水"))
        h.see("流水里有这笔", hasText("换入 USDT"))
        h.see("转入 USDT", hasText("+₮11,111.22223333"))
        assertEquals("人民币那一侧不显示", 0, h.count(hasText("转出", substring = true)))
    }
}
