package app.tally.ui

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.RateResult
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import app.tally.ui.invest.INVEST_EXCHANGE_TAG
import app.tally.ui.invest.INVEST_FLOW_TAG
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * WI-12：投资账本的外壳（PRD F12，取代 M6 的占位页 F11-10）。底栏 总览 / 流水 / ＋ / 兑换 / 设置，
 * 每格进自己的页面，＋ 进记一笔并记到当前账本；换账本时整块按新账本重建，不串数据。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestShellTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val flow = hasTestTag(INVEST_FLOW_TAG)
    private val settings = hasTestTag(INVEST_SETTINGS_TAG)
    private val exchange = hasTestTag(INVEST_EXCHANGE_TAG)
    private val tradeEntry = hasTestTag(INVEST_TRADE_ENTRY_TAG)

    /** 记一笔页数字键盘上的一个键。 */
    private fun key(label: String): SemanticsMatcher =
        hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))

    /** 生活账本记一笔 30.00（用来确认投资账本里看不到收支账本的东西），再建投资账本并切过去。 */
    private fun investCurrent(colorIndex: Int = 0): Long {
        h.add(1, 3000)
        val id = h.create("投资", type = LedgerType.INVESTMENT, color = LedgerPalette.colors[colorIndex])
        h.switchTo(id)
        return id
    }

    /** 账本 [id] 里建组合 [portfolio]（[currency]）和它下面的标的 [security]，返回标的 id。 */
    private fun seed(id: Long, portfolio: String, security: String, currency: InvestCurrency = InvestCurrency.CNY): Long = h.on(id) { l ->
        val p = okId(l.invest.createPortfolio(portfolio, currency))
        okId(l.invest.createSecurity(p, security))
    }

    private fun noCashbookTab(after: String) =
        assertEquals("$after：投资账本里不该有“记账”页签", 0, h.count(bottomTab("记账")))

    @Test
    fun `M7-12_01 every tab routes to its screen and plus opens trade entry`() {
        val id = investCurrent()
        seed(id, "P", "S")
        h.launch()
        h.see("打开就是总览", INVEST_OVERVIEW)
        noCashbookTab("打开")

        h.tap("流水", bottomTab("流水"))
        h.see("流水页", flow)
        assertEquals("流水页上不该还是总览", 0, h.count(INVEST_OVERVIEW))
        noCashbookTab("点流水")

        h.tap("兑换", bottomTab("兑换"))
        h.see("兑换页", exchange)
        h.see("兑换页标题", hasText("货币兑换"))
        // 规格变化（M8-9）：占位页换成了真正的兑换页（F13），原来断言“下一版开放”
        h.see("兑换空状态", hasText("还没有兑换记录"))
        noCashbookTab("点兑换")

        h.tap("设置", bottomTab("设置"))
        h.see("设置页", settings)
        h.see("设置页的组合区", hasText("组合（拖动调顺序）"))
        noCashbookTab("点设置")

        h.tap("总览", bottomTab("总览"))
        h.see("回到总览", INVEST_OVERVIEW)
        assertEquals("总览上不该还是设置页", 0, h.count(settings))
        noCashbookTab("点总览")

        h.tap("加号", plusButton)
        h.see("记一笔页", tradeEntry)
        h.see("默认买入", hasText("买入") and isSelected())
        h.see("保存键", tappable("保存"))
        assertEquals("记一笔页上不该还是总览", 0, h.count(INVEST_OVERVIEW))
        noCashbookTab("点加号")

        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        h.see("返回回到总览", INVEST_OVERVIEW)

        h.tap("账本名", ledgerButton("投资"))
        h.see("我的账本", hasText("我的账本"))
        h.tap("生活账本", panelRow("生活账本"))
        h.see("回到收支账本首页", homeTab)
        h.see("生活账本的账", summaryCell("支出", "30.00"))
        assertEquals(0, h.count(INVEST_OVERVIEW))
    }

    @Test
    fun `M7-12_02 plus always records into the current ledger`() {
        val a = h.create("投资甲", type = LedgerType.INVESTMENT)
        val b = h.create("投资乙", type = LedgerType.INVESTMENT)
        seed(a, "P", "S")
        seed(b, "P", "S")
        h.switchTo(b)
        h.launch()
        h.see("乙的总览", INVEST_OVERVIEW)
        h.see("当前是乙", ledgerButton("投资乙"))

        h.tap("加号", plusButton)
        h.see("记一笔页", tradeEntry)
        h.tap("标的 S", tappable("S"))
        h.tap("键盘 1", key("1"))
        h.tap("成交价那一行", hasText("成交价") and hasClickAction())
        h.tap("键盘 1", key("1"))
        h.tap("保存", tappable("保存"))

        h.until("乙的库里有一笔交易") { h.files.count("ledger_$b.db", "invest_trade") == 1 }
        h.see("存好回到总览", INVEST_OVERVIEW)
        assertEquals("甲的库里没有交易", 0, h.files.count("ledger_$a.db", "invest_trade"))
        assertEquals("乙的库里正好一笔", 1, h.files.count("ledger_$b.db", "invest_trade"))
    }

    @Test
    fun `M7-12_03 switching A to B to A rebuilds the screen without leaking data`() {
        val a = h.create("投资甲", type = LedgerType.INVESTMENT)
        val b = h.create("投资乙", type = LedgerType.INVESTMENT)
        val etf = seed(a, "组合A", "沪深300ETF")
        h.on(a) { l -> savedId(l.invest.saveTrade(TradeDraft(TradeType.BUY, etf, "30000", "4.086", "0", UiFixture.at(2026, 12, 1, 10, 0)))) }
        seed(b, "组合B", "标普500", InvestCurrency.USD)
        h.on(b) { l -> assertEquals(RateResult.Ok, l.invest.setRate(InvestCurrency.USD, 7_200_000)) }
        h.switchTo(a)
        h.launch()
        h.see("甲的组合", hasText("组合A"))
        h.see("甲的市值", hasText("¥122,580.00"))

        h.switchLedger("投资甲", "投资乙")
        h.see("乙的组合", hasText("组合B"))
        assertEquals("乙上看不到甲的组合", 0, h.count(hasText("组合A")))
        assertEquals("乙上看不到甲的市值", 0, h.count(hasText("¥122,580.00")))

        h.switchLedger("投资乙", "投资甲")
        h.see("回到甲的组合", hasText("组合A"))
        h.see("回到甲的市值", hasText("¥122,580.00"))
        assertEquals("甲上看不到乙的组合", 0, h.count(hasText("组合B")))
    }

    @Test
    fun `M7-12_04 a restart returns to the last used investment ledger on the overview`() {
        val b = h.create("投资乙", type = LedgerType.INVESTMENT)
        h.switchTo(b)
        h.launch()
        h.see("乙的总览", INVEST_OVERVIEW)
        h.tap("设置", bottomTab("设置"))
        h.see("设置页", settings)

        h.restart()
        h.see("重开后还是乙", ledgerButton("投资乙"))
        h.see("重开后在总览", INVEST_OVERVIEW)
        assertEquals("重开后不在设置页", 0, h.count(settings))
    }

    @Test
    fun `M7-12_05 the exchange placeholder and back do not crash`() {
        investCurrent()
        h.launch()
        h.tap("兑换", bottomTab("兑换"))
        // 规格变化（M8-9）：同上
        h.see("兑换空状态", hasText("还没有兑换记录"))

        val scenario = checkNotNull(h.scenario)
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        var finishing = false
        runCatching { scenario.onActivity { finishing = it.isFinishing } }.onFailure { finishing = true }
        assertTrue("返回后要么回到总览，要么正常退出", finishing || h.appears(INVEST_OVERVIEW))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `M7-12_06 the plus button uses the investment ledger's colour`() {
        investCurrent(colorIndex = 4)
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.see("加号", plusButton)
        val image = rule.onNode(plusButton).captureToImage().asAndroidBitmap()
        val r = image.width / 2f
        val d = 0.6f * r / sqrt(2f)
        val pixel = image.getPixel((r + d).roundToInt(), (image.height / 2f + d).roundToInt())
        val expected = LedgerPalette.colors[4].light.primary.toInt()
        val off = listOf(16, 8, 0).map { abs(((pixel shr it) and 0xFF) - ((expected shr it) and 0xFF)) }
        assertTrue("加号应为 #%08X，实际 #%08X".format(expected, pixel), off.all { it <= 1 })
    }
}
