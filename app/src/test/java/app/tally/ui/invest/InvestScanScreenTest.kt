package app.tally.ui.invest

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.TradeType
import app.tally.ui.theme.TallyTheme
import java.util.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** F20-3～F20-9 的界面（效果图 invest-import ② ③）。识别引擎是假的，其余是真的。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2000dp")
class InvestScanScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val ledger = ScanLedger()
    private var closed = 0
    private var manual = 0
    private lateinit var vm: InvestScanViewModel

    @After
    fun close() = ledger.close()

    private fun show(scan: FakeScan) {
        vm = InvestScanViewModel(ledger.repo, { ledger.now }, ledger.zone, scan.engine)
        vm.start(1, scan.images)
        rule.setContent { TallyTheme { InvestScanScreen(vm, onClose = { closed++ }, onManual = { manual++ }) } }
        until("recognised") { vm.state.value.phase == ScanPhase.REVIEW }
    }

    private fun until(what: String, condition: () -> Boolean) {
        rule.waitUntil(what, 10_000) { rule.waitForIdle(); condition() }
    }

    private fun tag(tag: String) = rule.onNode(hasTestTag(tag))
    private fun count(m: SemanticsMatcher) = rule.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun inRow(index: Int, text: String) =
        count(hasText(text) and hasAnyAncestor(hasTestTag(investScanRowTag(index))))

    private fun assertInRow(index: Int, vararg texts: String) =
        texts.forEach { assertEquals("第 ${index + 1} 笔应有“$it”", 1, inRow(index, it)) }

    private fun assertSaveButton(count: Int) {
        val button = tag(INVEST_SCAN_SAVE_TAG)
        button.assertTextEquals("保存 $count 笔")
        if (count > 0) button.assertIsEnabled() else button.assertIsNotEnabled()
    }

    private fun open(index: Int) {
        tag(investScanRowTag(index)).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun tap(text: String) {
        // 底部固定的按钮不在滚动区里，不能对它“滚到可见”
        val node = rule.onNode(hasText(text))
        if (count(hasText(text) and hasAnyAncestor(hasScrollAction())) > 0) node.performScrollTo()
        node.performClick()
        rule.waitForIdle()
    }

    private fun see(text: String) = assertEquals("应有“$text”", 1, count(hasText(text)))
    private fun dontSee(text: String) = assertEquals("不应有“$text”", 0, count(hasText(text)))

    // ---------- V-09 ----------

    private fun designRows(): FakeScan {
        val cny = ledger.withDefaults(ledger.portfolio())
        val etf = ledger.security(cny)
        val tech = ledger.security(ledger.portfolio("股票组合"), "示例科技", "")
        ledger.portfolio("USDT组合", USDT)
        ledger.trade(etf, TradeType.BUY, "500", "2.400", "2026-03-02 12:00")
        ledger.trade(tech, TradeType.OPENING, "900", "", "2026-03-31 10:00", gross = "2000")
        return FakeScan(
            FakePages.records(
                "示例ETF",
                FakePages.Record("2026-03-09", "2.500", "750.00", "300", "0.20"),
                FakePages.Record("2026-03-02", "2.400", "1,200.00", "500", "0.21"),
            ),
            FakePages.plan,
            FakePages.records("示例科技", FakePages.Record("2026-03-09", "3.000", "900.00", "300", "0.20")),
            FakePages.fills(FakePages.buyEtf),
        )
    }

    @Test
    fun `V-09 the list shows the design's amounts, tags and button`() {
        show(designRows())

        see("认出 5 笔")
        assertInRow(0, "买 示例ETF", "¥750.20", "300 × 2.500 · 含手续费 0.20", "3月9日 10:10", "图上没时间")
        assertInRow(1, "可能记过")
        assertInRow(2, "买 BBBB", "₮6.00", "0.15 × 40.00", "3月12日 21:07", "价格是算出来的", "选组合 ▾")
        assertInRow(3, "早于期初持仓")
        assertInRow(4, "¥750.20", "4月7日 10:11")
        assertEquals(0, inRow(4, "图上没时间"))
        assertEquals(0, inRow(0, "可能记过"))
        tag(investScanCheckTag(0)).assertIsOn()
        tag(investScanCheckTag(1)).assertIsOff()
        tag(investScanCheckTag(3)).assertIsOff()
        assertSaveButton(3)
        see("点某一笔可修改。合计里含手续费（有的话）。")
    }

    @Test
    fun `choosing a portfolio from the tag on the list`() {
        show(designRows())

        tap("选组合 ▾")
        rule.onNode(hasText("USDT组合")).performClick()
        rule.waitForIdle()

        assertEquals(0, inRow(2, "选组合 ▾"))
    }

    // ---------- V-10 ----------

    @Test
    fun `V-10 the button always counts the checked rows and is disabled at zero`() {
        ledger.security(ledger.portfolio())
        val rows = (1..4).map { FakePages.buyEtf.copy(date = "2026-05-0$it") }
        show(FakeScan(FakePages.fills(*rows.toTypedArray())))
        val checked = BooleanArray(4) { true }
        fun toggle(i: Int) {
            tag(investScanCheckTag(i)).performScrollTo().performClick()
            rule.waitForIdle()
            checked[i] = !checked[i]
            assertSaveButton(checked.count { it })
        }

        assertSaveButton(4)
        for (i in 0..3) toggle(i) // 走到 0
        val random = Random(20)
        repeat(20) { toggle(random.nextInt(4)) }
    }

    // ---------- V-11 / X-10 ----------

    @Test
    fun `V-11 filling the missing date makes the row saveable`() {
        ledger.security(ledger.portfolio())
        // 账本时钟是今天 10:00：认出的钟点要早于它，补上今天的日期才不算晚于现在
        show(FakeScan(FakePages.fills(FakePages.buyEtf.copy(date = "看不清", time = "09:11:12"))))
        assertInRow(0, "请填日期")

        open(0)
        see("修改这一笔")
        see("和图上金额一致 ✓")
        rule.onNodeWithContentDescription("原图这一笔").assertExists()
        tag(INVEST_SCAN_TIME_TAG).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNode(hasText("确定")).performClick()
        rule.waitForIdle()
        rule.onNode(hasText("确定")).performClick() // 钟点
        rule.waitForIdle()
        tap("改好了")

        assertEquals(0, inRow(0, "请填日期"))
        tag(INVEST_SCAN_SAVE_TAG).performClick()
        until("saved") { vm.state.value.phase == ScanPhase.DONE }
        until("closed") { closed == 1 }
        assertEquals(1, ledger.tradeCount())
    }

    @Test
    fun `the amount line follows the edit`() {
        ledger.security(ledger.withDefaults(ledger.portfolio()))
        show(FakeScan(FakePages.fills(FakePages.buyEtf)))
        open(0)

        tag(INVEST_SCAN_QTY_TAG).performTextReplacement("200")
        rule.waitForIdle()

        dontSee("和图上金额一致 ✓")
        see("和图上金额对不上，请核对")
        see("¥500.20")
        tap("改好了")
        assertInRow(0, "金额对不上", "200 × 2.500 · 含手续费 0.20")
    }

    @Test
    fun `a USDT row offers only USDT portfolios`() {
        ledger.portfolio()
        ledger.portfolio("USDT组合", USDT)
        show(FakeScan(FakePages.plan))
        open(0)

        tag(INVEST_SCAN_PORTFOLIO_TAG).performScrollTo().performClick()
        rule.waitForIdle()

        see("USDT组合")
        dontSee("组合A")
    }

    @Test
    fun `X-10 choosing dividend on the edit page hides price, fee and total`() {
        ledger.security(ledger.portfolio())
        show(FakeScan(FakePages.fills(FakePages.buyEtf)))
        open(0)

        tag(INVEST_SCAN_TYPE_TAG).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNode(hasText("分红")).performClick()
        rule.waitForIdle()

        see("多得份额")
        dontSee("成交价")
        dontSee("手续费")
        dontSee("合计花费")
    }

    @Test
    fun `W3 the scan type choices do not offer cash dividend`() {
        ledger.security(ledger.portfolio())
        show(FakeScan(FakePages.fills(FakePages.buyEtf)))
        open(0)

        tag(INVEST_SCAN_TYPE_TAG).performScrollTo().performClick()
        rule.waitForIdle()

        see("分红")
        dontSee("现金分红")
        dontSee("现金")
    }

    // ---------- V-06 / V-08 ----------

    @Test
    fun `a refused save says which row and keeps the page`() {
        ledger.security(ledger.portfolio())
        show(FakeScan(FakePages.fills(FakePages.buyEtf.copy(side = "证券卖出"))))

        tag(INVEST_SCAN_SAVE_TAG).performClick()
        until("refused") { vm.state.value.message != null }

        see("第 1 笔（卖 示例ETF）：卖出超过当时的持仓。整批都没有保存。")
        assertSaveButton(1)
        assertEquals(0, closed)
        assertEquals(0, ledger.tradeCount())
    }

    @Test
    fun `V-08 nothing recognised explains and offers manual entry`() {
        show(FakeScan(emptyList()))

        see("没认出交易记录")
        assertEquals(0, count(hasTestTag(INVEST_SCAN_SAVE_TAG)))
        tap("返回手动记")
        assertEquals(1, manual)
    }

    @Test
    fun `V-07 the notice about an unreadable image is shown`() {
        ledger.security(ledger.portfolio())
        val scan = FakeScan(FakePages.fills(FakePages.buyEtf), emptyList())
        scan.failing += 1
        show(scan)

        see("有 1 张图读不出来")
        see("认出 1 笔")
    }
}
