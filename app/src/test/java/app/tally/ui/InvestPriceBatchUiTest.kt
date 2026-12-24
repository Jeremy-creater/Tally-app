package app.tally.ui

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.Tone
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.ledger.LedgerContainer
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_PRICES_TAG
import app.tally.ui.invest.INVEST_PRICE_ROW_TAG
import app.tally.ui.invest.InvestTone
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
 * M8 WI-10：批量更新现价页（PRD F12-6、F13-12，效果图 ⑦）。真文件、真 MainActivity，全部假数据。
 * 期望值是手算的。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestPriceBatchUiTest {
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

    private suspend fun LedgerContainer.trade(type: TradeType, securityId: Long, qty: String, price: String, day: Int) =
        savedId(invest.saveTrade(TradeDraft(type, securityId, qty, price, "0", UiFixture.at(2026, 12, day, 10, 0))))

    private data class Three(val etf: Long, val nasdaq: Long, val dividendEtf: Long)

    /** 人民币组合里三个持仓：两个填过现价（12月8日 09:00），红利ETF 没填过。市值 4,025 + 1,763 + 300 = 6,088。 */
    private fun seedThree(id: Long): Three = h.on(id) { l ->
        val p = okId(l.invest.createPortfolio("组合A", CNY))
        val etf = okId(l.invest.createSecurity(p, "沪深300ETF", "510300"))
        val nasdaq = okId(l.invest.createSecurity(p, "纳指ETF", "513100"))
        val dividend = okId(l.invest.createSecurity(p, "红利ETF", "510880"))
        l.trade(TradeType.BUY, etf, "1000", "4", 1)
        l.trade(TradeType.BUY, nasdaq, "1000", "1.7", 1)
        l.trade(TradeType.BUY, dividend, "100", "3", 1)
        h.files.now = UiFixture.at(2026, 12, 8, 9, 0)
        priceId(l.invest.enterPrice(etf, 402_500_000))
        priceId(l.invest.enterPrice(nasdaq, 176_300_000))
        h.files.now = now
        Three(etf, nasdaq, dividend)
    }

    /** 现价表：标的|价格|填写时间。 */
    private fun prices(id: Long): List<String> = h.on(id) { l ->
        l.db.rawRows("SELECT securityId, priceE8, enteredAt FROM invest_price ORDER BY id")
    }

    // ---------- 界面 ----------

    private val page = hasTestTag(INVEST_PRICES_TAG)
    private val priceRow = hasTestTag(INVEST_PRICE_ROW_TAG)
    private val goUpdate = hasText("去更新 ›") and hasClickAction()
    private val keypad = hasTestTag(INVEST_KEYPAD_TAG)
    private val discardText = hasText("填的现价还没保存，要放弃吗？")
    private val backArrow = hasContentDescription("返回") and hasClickAction()

    private fun key(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and hasAnyAncestor(keypad)

    private val backspace = hasContentDescription("退格") and hasAnyAncestor(keypad)

    private val done = key("完成")

    private fun save(n: Int): SemanticsMatcher = tappable("保存 $n 个")

    private fun row(name: String, vararg texts: String): SemanticsMatcher =
        texts.fold(priceRow and hasText(name)) { m, t -> m and hasText(t) }

    private fun inDialog(value: String): SemanticsMatcher = hasText(value) and hasClickAction() and hasAnyAncestor(isDialog())

    private fun focus(name: String) {
        h.see("$name 那一行", row(name))
        rule.onNode(row(name)).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun digits(value: String) {
        for (c in value) h.tap("键盘 $c", key(c.toString()))
    }

    private fun fill(name: String, value: String) {
        focus(name)
        digits(value)
    }

    private fun erase(times: Int) = repeat(times) { h.tap("退格", backspace) }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun tapUpdate() {
        h.see("去更新", goUpdate)
        rule.onNode(goUpdate).performScrollTo().performClick()
        rule.waitForIdle()
        h.see("更新现价页", page)
    }

    private fun openPage() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        tapUpdate()
        h.see("行读出来了", priceRow)
    }

    private fun closed() {
        h.until("回到总览") { h.count(page) == 0 && h.count(INVEST_OVERVIEW) > 0 }
    }

    /** 从上到下排的各行里的字。 */
    private fun rowTexts(): List<String> = rule.onAllNodes(priceRow).fetchSemanticsNodes()
        .sortedBy { it.positionInRoot.y }
        .map { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text).orEmpty().joinToString("|") { it.text }
        }

    private fun toneOf(value: String): Tone? =
        rule.onNode(hasText(value), useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(InvestTone)

    @Test
    fun `M8-10_01 only holdings are listed, grouped by portfolio in order, with the last price`() {
        val id = invest()
        h.on(id) { l ->
            val cny = okId(l.invest.createPortfolio("组合A", CNY))
            val usd = okId(l.invest.createPortfolio("组合B", USD))
            val empty = okId(l.invest.createPortfolio("空组合", CNY))
            // 故意先建后一个组合的标的：顺序按组合，不按标的建的先后
            val msft = okId(l.invest.createSecurity(usd, "微软", "MSFT"))
            val gift = okId(l.invest.createSecurity(usd, "送股标的"))
            val etf = okId(l.invest.createSecurity(cny, "沪深300ETF", "510300"))
            val closed = okId(l.invest.createSecurity(cny, "清仓标的"))
            okId(l.invest.createSecurity(cny, "没交易标的"))
            okId(l.invest.createSecurity(empty, "空组合标的"))
            l.trade(TradeType.BUY, msft, "10", "400", 1)
            l.trade(TradeType.DIVIDEND, gift, "5", "", 1)
            l.trade(TradeType.BUY, etf, "1000", "4", 1)
            l.trade(TradeType.BUY, closed, "100", "1", 1)
            l.trade(TradeType.SELL, closed, "100", "2", 2)
            priceId(l.invest.enterPrice(etf, 402_500_000))
        }
        openPage()

        assertEquals(
            listOf("沪深300ETF|上次 4.025|不改", "微软|成交价 400.00|不改", "送股标的|—|不改"),
            rowTexts(),
        )
        h.see("说明", hasText("打开行情 App 对着填，一屏搞定；不改的留空。填完自动算涨跌。"))
        val top = { m: SemanticsMatcher -> rule.onNode(m).fetchSemanticsNode().positionInRoot.y }
        val first = top(hasText("组合A"))
        val second = top(hasText("组合B"))
        assertTrue(first < top(row("沪深300ETF")))
        assertTrue(top(row("沪深300ETF")) < second)
        assertTrue(second < top(row("微软")))
        h.see("币种", hasText("CNY"))
        h.see("币种", hasText("USD"))
        assertEquals("没有持仓的组合不出现", 0, h.count(hasText("空组合")))

        // 没有上次价的填了也不算涨跌
        fill("送股标的", "8")
        h.see("填上了", row("送股标的", "8"))
        assertEquals(0, h.count(hasText("%", substring = true)))
    }

    @Test
    fun `M8-10_02 two filled and one blank saves exactly two prices and updates the overview`() {
        val id = invest()
        val s = seedThree(id)
        val before = prices(id)
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.see("原来的总资产", hasText("¥6,088.00") and !hasClickAction())
        h.see("原来的时间", hasText("现价更新于 12月8日 09:00 · 部分未填"))
        tapUpdate()

        fill("沪深300ETF", "4.086")
        h.see("涨", row("沪深300ETF", "+1.52%", "4.086"))
        h.see("填了一个", save(1))
        fill("纳指ETF", "1.742")
        h.see("跌", row("纳指ETF", "−1.19%", "1.742"))
        h.see("填了两个", save(2))
        h.see("第三个没动", row("红利ETF", "成交价 3.000", "不改"))
        assertEquals(Tone.UP, toneOf("+1.52%"))
        assertEquals(Tone.DOWN, toneOf("−1.19%"))
        assertEquals("保存前什么都没写", before, prices(id))

        h.tap("保存", save(2))
        closed()

        assertEquals(before + listOf("${s.etf}|408600000|$now", "${s.nasdaq}|174200000|$now"), prices(id))
        h.see("新的总资产", hasText("¥6,128.00") and !hasClickAction())
        h.see("新的时间", hasText("现价更新于 12月11日 10:00 · 部分未填"))
    }

    @Test
    fun `M8-10_03 nothing filled cannot be saved, done equals save and next moves the focus`() {
        val id = invest()
        val s = seedThree(id)
        val before = prices(id)
        openPage()

        rule.onNode(save(0)).assertIsNotEnabled()
        rule.onNode(done).assertIsNotEnabled()
        assertEquals("这里的键是下一个和完成", 0, h.count(key("下一项")) + h.count(key("保存")))

        rule.onNode(row("沪深300ETF")).assertIsSelected()
        h.tap("下一个", key("下一个"))
        rule.onNode(row("纳指ETF")).assertIsSelected()
        rule.onNode(row("沪深300ETF")).assertIsNotSelected()
        h.tap("下一个", key("下一个"))
        rule.onNode(row("红利ETF")).assertIsSelected()
        h.tap("下一个", key("下一个"))
        rule.onNode(row("沪深300ETF")).assertIsSelected()
        h.tap("下一个", key("下一个"))

        // 空的时候按 00 还是空的；填了又删光也回到 0 个
        h.tap("00", key("00"))
        h.see("还是 0 个", save(0))
        digits("5")
        h.see("1 个", save(1))
        erase(1)
        h.see("又是 0 个", save(0))
        rule.onNode(done).assertIsNotEnabled()

        digits("1.8")
        rule.onNode(done).assertIsEnabled()
        h.tap("完成", done)
        closed()
        assertEquals(before + "${s.nasdaq}|180000000|$now", prices(id))
    }

    @Test
    fun `M8-10_04 one bad entry marks it and saves nothing at all`() {
        val id = invest()
        val s = seedThree(id)
        val before = prices(id)
        openPage()

        fill("沪深300ETF", "4.1")
        fill("纳指ETF", "0")
        h.see("非法的也算填了", save(2))
        h.tap("保存", save(2))

        h.see("纳指那一行标出来", row("纳指ETF", "价格要大于 0"))
        h.see("总的提示", hasText("有填得不对的，一个都没有保存"))
        h.see("还在这一页", page)
        rule.onNode(row("纳指ETF")).assertIsSelected()
        assertEquals("好的那行不标", 0, h.count(row("沪深300ETF", "价格要大于 0")))
        assertEquals(before, prices(id))

        // 改了就不标了；再填一个小数位太多的，按“完成”同样整批不存
        erase(1)
        digits("1.8")
        assertEquals(0, h.count(hasText("价格要大于 0")))
        assertEquals(0, h.count(hasText("有填得不对的，一个都没有保存")))
        fill("红利ETF", "3.123456789")
        h.tap("完成", done)
        h.see("红利那一行标出来", row("红利ETF", "价格最多 8 位小数"))
        assertEquals(before, prices(id))

        erase(1)
        h.tap("完成", done)
        closed()
        assertEquals(
            before + listOf("${s.etf}|410000000|$now", "${s.nasdaq}|180000000|$now", "${s.dividendEtf}|312345678|$now"),
            prices(id),
        )
    }

    @Test
    fun `M8-10_05 back with input asks to discard, without input it just leaves`() {
        val id = invest()
        seedThree(id)
        val before = prices(id)
        openPage()

        back()
        closed()
        assertEquals(0, h.count(discardText))

        tapUpdate()
        fill("沪深300ETF", "4.086")
        back()
        h.see("确认框", discardText)
        h.tap("取消", inDialog("取消"))
        assertEquals(0, h.count(discardText))
        h.see("内容还在", row("沪深300ETF", "4.086"))

        h.tap("左上角返回", backArrow)
        h.see("确认框", discardText)
        h.tap("放弃", inDialog("放弃"))
        closed()
        assertEquals(before, prices(id))

        tapUpdate()
        h.see("重新打开是空的", row("沪深300ETF", "不改"))
        h.see("0 个", save(0))
        h.tap("左上角返回", backArrow)
        closed()
        assertEquals(0, h.count(discardText))
    }

    @Test
    fun `M8-10_05b what was typed survives lock and unlock`() {
        val id = invest()
        val s = seedThree(id)
        val before = prices(id)
        runBlocking { h.hub.lockSettings.setPin("123456") }
        val scenario = h.launch()
        h.see("锁屏", hasText("输入密码"))
        h.enterPin("123456")
        h.see("总览", INVEST_OVERVIEW)
        tapUpdate()
        fill("沪深300ETF", "4.086")
        fill("纳指ETF", "1.742")

        scenario.moveToState(Lifecycle.State.CREATED)
        h.files.now += 61_000
        scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        h.see("锁屏", hasText("输入密码"))
        assertEquals("锁着时不画这一页", 0, h.count(page))
        h.enterPin("123456")

        h.see("页面还在", page)
        h.see("第一个还在", row("沪深300ETF", "4.086"))
        h.see("第二个还在", row("纳指ETF", "1.742"))
        rule.onNode(row("纳指ETF")).assertIsSelected()
        h.tap("保存", save(2))
        closed()
        assertEquals(before + listOf("${s.etf}|408600000|${h.files.now}", "${s.nasdaq}|174200000|${h.files.now}"), prices(id))
    }

    @Test
    fun `M8-10_06 a double tap on save writes one batch`() {
        val id = invest()
        val s = seedThree(id)
        val before = prices(id)
        openPage()
        fill("沪深300ETF", "4.086")

        rule.mainClock.autoAdvance = false
        rule.onNode(save(1)).performClick()
        rule.onNode(save(1)).performClick()
        rule.onNode(done).performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        closed()
        assertEquals(before + "${s.etf}|408600000|$now", prices(id))
    }

    @Test
    fun `M8-10_06b while the write is in flight save is greyed out and back does nothing`() {
        val id = invest()
        seedThree(id)
        val before = prices(id)
        openPage()
        fill("沪深300ETF", "4.086")
        val db = h.on(id) { it.db }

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
            rule.onNode(save(1)).performClick()
            rule.waitForIdle()
            rule.onNode(save(1)).assertIsNotEnabled()
            rule.onNode(done).assertIsNotEnabled()
            back()
            h.see("页面还在", page)
            assertEquals(0, h.count(discardText))
        } finally {
            gate.complete(Unit)
            runBlocking { holder.join() }
        }
        closed()
        assertEquals(before.size + 1, prices(id).size)
    }

    @Test
    fun `M8-10_06c a holding deleted meanwhile rejects the whole batch with a message`() {
        val id = invest()
        val s = seedThree(id)
        openPage()
        fill("沪深300ETF", "4.086")
        fill("纳指ETF", "1.742")
        h.on(id) { l ->
            val db = l.db.openHelper.writableDatabase
            db.execSQL("DELETE FROM invest_price WHERE securityId = ${s.nasdaq}")
            db.execSQL("DELETE FROM invest_trade WHERE securityId = ${s.nasdaq}")
            db.execSQL("DELETE FROM invest_security WHERE id = ${s.nasdaq}")
        }
        val before = prices(id)

        h.tap("保存", save(2))

        h.see("提示", hasText("没有保存：有标的已经在别处删掉了，返回后再试"))
        h.see("还在这一页", page)
        assertEquals(before, prices(id))
    }

    @Test
    fun `M8-10_07 the entry shows while something is held, even with no price ever entered`() {
        val id = invest()
        val sec = h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", CNY))
            okId(l.invest.createSecurity(p, "沪深300ETF"))
        }
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.see("组合行", hasText("组合A") and hasClickAction())
        assertEquals("没有持仓时没有入口", 0, h.count(goUpdate))

        h.on(id) { it.trade(TradeType.BUY, sec, "1000", "4", 1) }
        h.tap("流水", bottomTab("流水"))
        h.tap("总览", bottomTab("总览"))
        h.see("还没填过", hasText("现价还没填过"))
        h.see("有持仓就有入口", goUpdate)

        h.on(id) { it.trade(TradeType.SELL, sec, "1000", "5", 2) }
        h.tap("流水", bottomTab("流水"))
        h.tap("总览", bottomTab("总览"))
        h.see("组合行", hasText("组合A") and hasClickAction())
        h.until("清仓后入口消失") { h.count(goUpdate) == 0 }
    }
}
