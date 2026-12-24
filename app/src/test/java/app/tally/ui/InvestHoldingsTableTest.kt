package app.tally.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.HoldingSortKey
import app.tally.core.invest.HoldingSortKey.COST_PRICE
import app.tally.core.invest.HoldingSortKey.MARKET_VALUE
import app.tally.core.invest.HoldingSortKey.QUANTITY
import app.tally.core.invest.HoldingSortKey.RETURN_RATE
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.Tone
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.savedId
import app.tally.ledger.LedgerContainer
import app.tally.ui.invest.INVEST_PORTFOLIO_DETAIL_TAG
import app.tally.ui.invest.INVEST_SECURITY_TAG
import app.tally.ui.invest.InvestTone
import app.tally.ui.invest.holdingHeaderTag
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * PRD F15：组合详情“持仓”栏改成表格（表头四列、每只标的两行、点表头排序）。全部假数据。
 * 默认（录入）顺序是市值从大到小：红利 → 示例板 → 中证500 → 纳指 → 证券公司（没有现价，排最后）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestHoldingsTableTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() {
        h.setUp()
        h.files.now = UiFixture.at(2026, 12, 11, 10, 0)
    }

    @After
    fun tearDown() = h.tearDown()

    private suspend fun LedgerContainer.trade(type: TradeType, securityId: Long, qty: String, price: String, gross: String = "") =
        savedId(invest.saveTrade(TradeDraft(type, securityId, qty, price, "0", UiFixture.at(2026, 3, 2, 10, 0), gross = gross)))

    private fun seed() {
        val id = h.create("投资", type = LedgerType.INVESTMENT)
        h.switchTo(id)
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val nz = okId(l.invest.createSecurity(p, "纳指ETF", "513100"))
            val hl = okId(l.invest.createSecurity(p, "红利ETF", "510880"))
            val zz = okId(l.invest.createSecurity(p, "中证500ETF", "510500"))
            val cyb = okId(l.invest.createSecurity(p, "示例板ETF", "159009"))
            val zq = okId(l.invest.createSecurity(p, "证券公司ETF", "512880"))
            l.trade(BUY, nz, "2000", "1.980")
            l.trade(BUY, hl, "20200", "3.074")
            l.trade(BUY, zz, "3000", "5.912")
            l.trade(BUY, cyb, "10000", "2.000")
            l.trade(DIVIDEND, zq, "10000", "") // 只有分红、没买卖：没有任何价格
            priceId(l.invest.enterPrice(nz, 214_000_000))
            priceId(l.invest.enterPrice(hl, 315_600_000))
            priceId(l.invest.enterPrice(zz, 564_000_000))
        }
    }

    private val detail = hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG)
    private val securityPage = hasTestTag(INVEST_SECURITY_TAG)
    private val ups = Color(0xFFC64C44)

    private fun row(vararg texts: String): SemanticsMatcher =
        texts.map { hasText(it) }.reduce { a, b -> a and b } and hasClickAction() and hasAnyAncestor(detail)

    private fun header(key: HoldingSortKey) = hasTestTag(holdingHeaderTag(key)) and hasClickAction()

    private fun open() {
        seed()
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        enter()
    }

    private fun enter() {
        val portfolio = hasText("组合A") and hasText("目标", substring = true) and hasClickAction()
        h.see("总览上的组合", portfolio)
        rule.onNode(portfolio).performScrollTo().performClick()
        rule.waitForIdle()
        h.see("组合详情", detail)
        h.see("持仓表", header(MARKET_VALUE))
    }

    private fun tapHeader(key: HoldingSortKey) {
        h.tap("表头 $key", header(key))
    }

    private fun top(m: SemanticsMatcher): Float = rule.onNode(m).fetchSemanticsNode().positionInRoot.y

    private val names = listOf("红利ETF", "示例板ETF", "中证500ETF", "纳指ETF", "证券公司ETF")

    /** 持仓行从上到下的名称。 */
    private fun order(): List<String> = names.sortedBy { top(row(it)) }

    private fun mergedTexts(m: SemanticsMatcher): List<String> =
        rule.onNode(m).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun unmerged(text: String) = rule.onAllNodes(hasText(text) and !hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()

    private fun layout(text: String): TextLayoutResult {
        val node = unmerged(text).first()
        val out = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out) }
        return out.first()
    }

    private fun tones(text: String): List<Tone?> = unmerged(text).map { it.config.getOrNull(InvestTone) }

    // ---------- 用例 ----------

    @Test
    fun `header shows four labels, each with both sort arrows`() {
        open()
        val labels = mapOf(MARKET_VALUE to "名称/市值", RETURN_RATE to "盈亏比", QUANTITY to "持仓/占比", COST_PRICE to "成本/现价")
        for ((key, label) in labels) {
            val texts = mergedTexts(header(key))
            assertTrue("$key: $texts", label in texts && "▲▼" in texts)
        }
    }

    @Test
    fun `a holding is two lines - name with code, then market value - in the same font size`() {
        open()
        val nameTop = unmerged("纳指ETF").first().positionInRoot.y
        val codeTop = unmerged("513100").first().positionInRoot.y
        val valueTop = unmerged("4,280.00").first().positionInRoot.y
        assertTrue("代码和名称在同一行", kotlin.math.abs(nameTop - codeTop) < 20f)
        assertTrue("市值在名称下一行", valueTop > nameTop + 10f)
        assertEquals("名称 14sp", 14f, layout("纳指ETF").layoutInput.style.fontSize.value, 0.01f)
        assertEquals("市值 14sp，和第一行一样大", 14f, layout("4,280.00").layoutInput.style.fontSize.value, 0.01f)
        assertTrue("代码是更小的字", layout("513100").layoutInput.style.fontSize.value < 14f)
        assertEquals(androidx.compose.ui.text.font.FontWeight.SemiBold, layout("纳指ETF").layoutInput.style.fontWeight)
        assertNotEquals(androidx.compose.ui.text.font.FontWeight.SemiBold, layout("4,280.00").layoutInput.style.fontWeight)
    }

    @Test
    fun `each holding shows market value, profit, rate, quantity, share, cost and price`() {
        open()
        // 总市值 104,951.20（证券公司没有任何价格，不算进去）
        h.see("纳指", row("纳指ETF", "513100", "4,280.00", "+320.00", "+8.08%", "2,000", "4.1%", "1.980", "2.140"))
        h.see("红利", row("红利ETF", "510880", "63,751.20", "+1,656.40", "+2.67%", "20,200", "60.7%", "3.074", "3.156"))
        h.see("中证500", row("中证500ETF", "510500", "16,920.00", "−816.00", "−4.60%", "3,000", "16.1%", "5.912", "5.640"))
        h.see("示例板", row("示例板ETF", "159009", "20,000.00", "0.00", "0.00%", "10,000", "19.1%", "2.000"))
    }

    @Test
    fun `a long coin quantity is shown with six significant digits in the table`() {
        val id = h.create("投资", type = LedgerType.INVESTMENT)
        h.switchTo(id)
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", CNY, 35))
            val a = okId(l.invest.createSecurity(p, "甲币", "AAA"))
            val b = okId(l.invest.createSecurity(p, "乙币", "BBB"))
            l.trade(BUY, a, "4.32154321", "10")
            l.trade(BUY, b, "0.01234567", "10")
        }
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        enter()
        h.see("甲币数量", row("甲币", "4.32154"))
        h.see("乙币数量", row("乙币", "0.0123457"))
        assertTrue(unmerged("4.32154321").isEmpty())
    }

    @Test
    fun `profit and price are red above, green below, plain when equal`() {
        open()
        assertEquals(listOf<Tone?>(Tone.UP), tones("+320.00"))
        assertEquals(listOf<Tone?>(Tone.UP), tones("+8.08%"))
        assertEquals(listOf<Tone?>(Tone.DOWN), tones("−816.00"))
        assertEquals(listOf<Tone?>(Tone.DOWN), tones("−4.60%"))
        assertTrue("盈亏为 0 不上色", tones("0.00").isNotEmpty() && tones("0.00").all { it == Tone.FLAT })
        assertEquals("现价高于成本红", listOf<Tone?>(Tone.UP), tones("2.140"))
        assertEquals("现价低于成本绿", listOf<Tone?>(Tone.DOWN), tones("5.640"))
        // “2.000”出现两次：成本（不带颜色标记）和现价（带标记，应当不上色）
        assertEquals("现价等于成本不上色", listOf(Tone.FLAT), tones("2.000").filterNotNull())
    }

    @Test
    fun `a holding without a price shows dashes but keeps quantity and cost`() {
        open()
        val m = row("证券公司ETF", "512880", "10,000", "0.000")
        h.see("证券公司", m)
        val texts = mergedTexts(m)
        assertEquals("市值、盈亏、收益率、占比、现价都是破折号：$texts", 5, texts.count { it == "—" })
        assertEquals("没价格的排在最后", "证券公司ETF", order().last())
    }

    @Test
    fun `the traded-price tag appears only on the holding that falls back to the last trade price`() {
        open()
        h.see("示例板", row("示例板ETF", "用成交价"))
        assertEquals(1, h.count(hasText("用成交价") and hasAnyAncestor(detail)))
        assertEquals(0, h.count(row("纳指ETF", "用成交价")))
    }

    @Test
    fun `tapping a header sorts descending, then ascending, then back to entry order`() {
        open()
        val entry = listOf("红利ETF", "示例板ETF", "中证500ETF", "纳指ETF", "证券公司ETF")
        assertEquals("默认按市值从大到小", entry, order())

        tapHeader(RETURN_RATE)
        assertEquals(listOf("纳指ETF", "红利ETF", "示例板ETF", "中证500ETF", "证券公司ETF"), order())
        tapHeader(RETURN_RATE)
        assertEquals("升序，没价格的还是最后", listOf("中证500ETF", "示例板ETF", "红利ETF", "纳指ETF", "证券公司ETF"), order())
        tapHeader(RETURN_RATE)
        assertEquals("第三次回到录入顺序", entry, order())
    }

    @Test
    fun `each column sorts by its own key, ties keep entry order and no-price stays last`() {
        open()
        tapHeader(QUANTITY)
        assertEquals(
            "持仓数量大到小，示例板和证券公司同为 10,000，保持录入顺序",
            listOf("红利ETF", "示例板ETF", "证券公司ETF", "中证500ETF", "纳指ETF"),
            order(),
        )
        tapHeader(COST_PRICE)
        assertEquals(listOf("中证500ETF", "红利ETF", "示例板ETF", "纳指ETF", "证券公司ETF"), order())
        tapHeader(MARKET_VALUE)
        assertEquals("换列从大到小开始", listOf("红利ETF", "示例板ETF", "中证500ETF", "纳指ETF", "证券公司ETF"), order())
        tapHeader(MARKET_VALUE)
        assertEquals("市值升序，没价格的最后", listOf("纳指ETF", "中证500ETF", "示例板ETF", "红利ETF", "证券公司ETF"), order())
    }

    @Test
    fun `the active header shows one arrow in red, the others keep both arrows in grey`() {
        open()
        tapHeader(RETURN_RATE)
        var texts = mergedTexts(header(RETURN_RATE))
        assertTrue("$texts", "盈亏比" in texts && "▼" in texts && "▲▼" !in texts)
        assertEquals(ups, layout("盈亏比").layoutInput.style.color)
        assertTrue("其余列还是两个箭头", "▲▼" in mergedTexts(header(QUANTITY)))

        tapHeader(RETURN_RATE)
        texts = mergedTexts(header(RETURN_RATE))
        assertTrue("$texts", "▲" in texts && "▼" !in texts && "▲▼" !in texts)

        tapHeader(RETURN_RATE)
        assertTrue("回到录入顺序，箭头恢复", "▲▼" in mergedTexts(header(RETURN_RATE)))
    }

    @Test
    fun `tapping a sorted row opens that security, and leaving the page forgets the sort`() {
        open()
        tapHeader(RETURN_RATE)
        h.tap("第一行是纳指", row("纳指ETF", "513100"))
        h.see("标的页", securityPage)
        h.see("是纳指ETF", hasText("纳指ETF") and hasAnyAncestor(securityPage))
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        h.see("回到组合详情", detail)
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        h.see("回到总览", INVEST_OVERVIEW)
        enter()
        h.see("红利行", row("红利ETF", "510880"))
        assertEquals("重新进来是录入顺序", listOf("红利ETF", "示例板ETF", "中证500ETF", "纳指ETF", "证券公司ETF"), order())
    }
}
