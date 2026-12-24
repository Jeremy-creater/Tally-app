package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.invest.rawRows
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ledger.LedgerHub
import app.tally.ledger.backed
import app.tally.ledger.liveIds
import app.tally.ledger.liveNames
import app.tally.ui.invest.INVEST_EXCHANGE_CARD_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_FROM_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_PANEL_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_ROW_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_TAG
import app.tally.ui.invest.INVEST_EXCHANGE_TO_TAG
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_CHIP_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_EDITOR_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_OPTION_TAG
import app.tally.ui.invest.INVEST_PRICES_TAG
import app.tally.ui.invest.INVEST_PRICE_ROW_TAG
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
import app.tally.ui.settings.WIPE_INPUT_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * M8 WI-12（用例 12.1）：整机备份 → 清空投资账本 → 恢复 → 进程重开，数字不变。
 * 真文件、真 MainActivity，全程只点界面（只有系统的选文件界面是假的，时钟用测试的）。全部假数据。
 *
 * 手算：买 1000 份 × 4.025 = 4,025.00，加手续费 5.00，投入 4,030.00；现价 4.086，市值 4,086.00；
 * 盈亏 4,086.00 − 4,030.00 = +56.00；收益率 56 ÷ 4030 = 1.3896%，即 +1.39%。
 * 兑换 10,000.00 人民币得 1,389.47 USDT：10000 ÷ 1389.47 = 7.196989，显示 7.197。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class BackupWipeRestoreSmokeTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    // ---------- 界面 ----------

    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)
    private val settings = hasTestTag(INVEST_SETTINGS_TAG)
    private val keypad = hasTestTag(INVEST_KEYPAD_TAG)
    private val pricesPage = hasTestTag(INVEST_PRICES_TAG)
    private val exchangePage = hasTestTag(INVEST_EXCHANGE_TAG)
    private val exchangePanel = hasTestTag(INVEST_EXCHANGE_PANEL_TAG)

    private fun key(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and hasAnyAncestor(keypad)

    private fun inDialog(text: String): SemanticsMatcher = hasText(text, substring = true) and hasAnyAncestor(isDialog())

    /** 总览首页卡里不能点的一格。 */
    private fun cell(label: String, value: String): SemanticsMatcher = hasText(label) and hasText(value) and !hasClickAction()

    private fun digits(value: String) {
        for (c in value) h.tap("键盘 $c", key(c.toString()))
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun type(label: String, value: String) {
        val field = hasSetTextAction() and hasText(label, substring = true)
        h.see("$label 框", field)
        rule.onNode(field).performTextReplacement(value)
        rule.waitForIdle()
    }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun openBackupPage() {
        h.tap("设置", bottomTab("设置"))
        h.see("投资设置页", settings)
        // 组合和本位币是后台读的，读出来会把下面的入口往下推：等读完再点
        h.see("本位币读出来了", hasText("记账本位币"))
        scrollTap("备份与恢复", tappable("备份与恢复"))
        h.see("备份页", tappable("从文件恢复"))
    }

    private fun dismiss(text: String) {
        h.see("结果提示 $text", inDialog(text))
        h.tap("知道了", tappable("知道了"))
        h.until("提示关掉了") { h.count(hasText(text, substring = true)) == 0 }
    }

    private fun assertFigures() {
        h.see("总览", INVEST_OVERVIEW)
        // 记过兑换，总览就带资金：顶上是总盈亏，持仓的浮动盈亏在卡片下面的小字里（PRD F16-5）
        h.see("持仓浮动盈亏", hasText("持仓浮动盈亏 +56.00", substring = true))
    }

    private fun assertExchange() {
        h.tap("兑换", bottomTab("兑换"))
        h.see("兑换页", exchangePage)
        h.see("记录行上的汇率", hasTestTag(INVEST_EXCHANGE_ROW_TAG) and hasText("汇率 7.197", substring = true))
        h.see("币种对卡片的平均价", hasTestTag(INVEST_EXCHANGE_CARD_TAG) and hasText("平均 7.197", substring = true))
        h.tap("总览", bottomTab("总览"))
        h.see("总览", INVEST_OVERVIEW)
    }

    /** 投资账本里进备份的行数：交易、兑换、现价、标的、组合。 */
    private fun investCounts(id: Long): List<Int> = h.on(id) { l ->
        listOf("invest_trade", "invest_exchange", "invest_price", "invest_security", "invest_portfolio")
            .map { l.db.rawRows("SELECT id FROM $it").size }
    }

    // ---------- 12.1 ----------

    @Test
    fun `M8-12_1 figures survive backup, wipe, restore and restart`() {
        h.launch()
        h.see("首页", homeTab)

        // 生活账本记 30.00
        h.tap("记一笔", plusButton)
        h.see("餐饮", tappable("餐饮"))
        for (k in listOf("3", "0")) h.tap("键 $k", tappable(k))
        h.tap("餐饮", tappable("餐饮"))
        h.tap("保存", tappable("保存"))
        h.see("首页支出 30.00", summaryCell("支出", "30.00"))

        // 新建投资账本
        h.tap("账本名 生活账本", ledgerButton("生活账本"))
        h.tap("新建账本", tappable("新建账本"))
        h.see("新建账本页", hasText("账本类型"))
        scrollTap("投资账本", hasText("投资账本") and isSelectable())
        type("名", "投资")
        h.tap("创建", tappable("创建"))
        h.see("切到投资", ledgerButton("投资"))
        h.see("投资总览", INVEST_OVERVIEW)

        // 组合和标的，买 1000 @ 4.025，手续费 5
        h.tap("设置", bottomTab("设置"))
        h.see("设置页", settings)
        scrollTap("新建组合", tappable("＋ 新建组合"))
        h.see("新建组合页", hasTestTag(INVEST_PORTFOLIO_EDITOR_TAG))
        type("名字", "组合A")
        h.tap("币种", tappable("人民币 CNY"))
        h.tap("保存", tappable("保存"))
        h.see("列表里的组合", hasText("组合A") and hasClickAction() and hasAnyAncestor(settings))
        h.tap("总览", bottomTab("总览"))
        h.see("总览", INVEST_OVERVIEW)
        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
        h.tap("组合按钮", hasTestTag(INVEST_PORTFOLIO_CHIP_TAG))
        h.tap("选组合", hasTestTag(INVEST_PORTFOLIO_OPTION_TAG) and hasText("组合A"))
        scrollTap("新标的", tappable("＋ 新标的"))
        type("名称", "沪深300ETF")
        type("代码", "510300")
        h.tap("添加", tappable("添加"))
        val security = hasText("沪深300ETF") and isSelectable() and hasAnyAncestor(entry)
        h.tap("买入", hasText("买入") and isSelectable())
        scrollTap("标的", security)
        digits("1000")
        scrollTap("成交价那一行", hasText("成交价") and hasClickAction())
        digits("4.025")
        scrollTap("手续费那一行", hasText("手续费") and hasClickAction())
        digits("5")
        h.tap("保存", tappable("保存"))
        h.see("回到总览", INVEST_OVERVIEW)

        // 兑换 10,000 CNY → 1,389.47 USDT
        h.tap("兑换", bottomTab("兑换"))
        h.see("兑换页", exchangePage)
        h.tap("新增兑换", tappable("新增兑换"))
        h.see("面板", exchangePanel)
        h.tap("换出行", hasTestTag(INVEST_EXCHANGE_FROM_TAG))
        digits("10000")
        h.tap("换入行", hasTestTag(INVEST_EXCHANGE_TO_TAG))
        digits("1389.47")
        h.tap("保存", tappable("保存") and hasAnyAncestor(keypad))
        h.until("面板关了") { h.count(exchangePanel) == 0 }
        h.tap("总览", bottomTab("总览"))
        h.see("总览", INVEST_OVERVIEW)

        // 批量填现价 4.086
        scrollTap("去更新", hasText("去更新 ›") and hasClickAction())
        h.see("更新现价页", pricesPage)
        val priceRow = hasTestTag(INVEST_PRICE_ROW_TAG) and hasText("沪深300ETF")
        scrollTap("标的那一行", priceRow)
        digits("4.086")
        h.tap("保存 1 个", tappable("保存 1 个"))
        h.until("回到总览") { h.count(pricesPage) == 0 && h.count(INVEST_OVERVIEW) > 0 }
        assertFigures()
        assertExchange()

        val invest = h.files.liveIds().single { it != 1L }
        assertEquals(listOf(1, 1, 1, 1, 1), investCounts(invest))
        val cashbookBefore = h.files.backed(TALLY)
        val investBefore = h.files.backed(LedgerHub.fileName(invest))
        val idsBefore = h.files.liveIds()

        // 整机备份到文件
        openBackupPage()
        val file = tmp.newFile("full.json")
        h.pick("备份到文件", file)
        h.see("备份完成", hasText("已备份到文件"))
        back()
        h.see("回到投资设置页", settings)

        // 清空投资账本
        scrollTap("清空全部记录", tappable("清空全部记录"))
        h.tap("继续", hasText("继续") and hasClickAction() and hasAnyAncestor(isDialog()))
        rule.onNode(hasTestTag(WIPE_INPUT_TAG)).performScrollTo().performTextInput("清空")
        rule.waitForIdle()
        scrollTap("清空", tappable("清空") and !hasSetTextAction())
        h.see("清空做完", hasText("已清空"))
        assertEquals("清空后只剩组合", listOf(0, 0, 0, 0, 1), investCounts(invest))
        h.tap("总览", bottomTab("总览"))
        h.see("总资产归零", hasText("¥0.00"))

        // 从文件恢复
        openBackupPage()
        h.pick("从文件恢复", file)
        h.see("确认框", inDialog("从备份恢复？"))
        h.tap("恢复", tappable("恢复"))
        dismiss("已恢复 2 本账本")
        h.see("停在投资账本", ledgerButton("投资"))
        assertFigures()
        assertExchange()

        // 进程重开
        h.restart()
        h.see("重开后还是投资", ledgerButton("投资"))
        assertFigures()
        assertExchange()

        assertEquals(listOf("生活账本", "投资"), h.files.liveNames())
        val ids = h.files.liveIds()
        assertTrue("恢复建的是新账本 $ids，旧的是 $idsBefore", ids.all { it > idsBefore.max() })
        assertEquals(listOf(1, 1, 1, 1, 1), investCounts(ids[1]))
        assertEquals("投资账本每一行和备份前一样", investBefore, h.files.backed(LedgerHub.fileName(ids[1])))
        assertEquals("生活账本每一行和备份前一样", cashbookBefore, h.files.backed(LedgerHub.fileName(ids[0])))

        h.switchLedger("投资", "生活账本")
        h.see("生活账本首页支出 30.00", summaryCell("支出", "30.00"))
        assertEquals(listOf(3000L), h.files.cents(LedgerHub.fileName(ids[0])))
    }
}
