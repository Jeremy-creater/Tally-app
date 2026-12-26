package app.tally.ui

import app.tally.ui.invest.InvestTone
import app.tally.core.invest.Tone
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.SELL
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.ExchangeSaveResult
import app.tally.data.invest.RateResult
import app.tally.data.invest.investDump
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.data.meta.LedgerCreateResult
import app.tally.ui.invest.INVEST_PORTFOLIO_DETAIL_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_EDITOR_TAG
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import app.tally.ui.settings.WIPE_INPUT_TAG
import java.io.File
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * M8 WI-11：投资账本的导出 CSV 和清空（PRD F13-4、F13-11）、总览的隐藏金额和组合页的编辑（F13-13），
 * 以及两处过时的文字。真文件、真 MainActivity，系统“保存文件”界面是假的，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestDataUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    // ---------- 数据 ----------

    private fun invest(name: String): Long = runBlocking {
        (h.hub.create(LedgerType.INVESTMENT, name, baseCurrency = CNY.code) as LedgerCreateResult.Created).id
    }

    /**
     * 两个组合（人民币、美元）加一个空组合，买卖各有，填了现价和参考汇率，两条兑换。
     * 人民币组：买 1000 × 4.025 费 5，现价 4.086 → 市值 4,086.00，盈亏 +56.00，+1.39%。
     */
    private fun seed(id: Long, prefix: String = "") = h.on(id) { l ->
        val cn = okId(l.invest.createPortfolio("${prefix}人民币组", CNY, 35))
        val us = okId(l.invest.createPortfolio("${prefix}美股组", USD, 40))
        okId(l.invest.createPortfolio("${prefix}空组", CNY))
        val market = okId(l.invest.createMarket("${prefix}上交所"))
        val etf = okId(l.invest.createSecurity(cn, "${prefix}沪深三百", "", market))
        val fund = okId(l.invest.createSecurity(us, "${prefix}指数基金"))
        savedId(l.invest.saveTrade(TradeDraft(BUY, etf, "1000", "4.025", "5", UiFixture.at(2026, 3, 2, 10, 0))))
        savedId(l.invest.saveTrade(TradeDraft(BUY, fund, "30", "400", "1", UiFixture.at(2026, 2, 10, 10, 0))))
        savedId(l.invest.saveTrade(TradeDraft(SELL, fund, "10", "450", "1", UiFixture.at(2026, 11, 20, 10, 0))))
        priceId(l.invest.enterPrice(etf, 408_600_000))
        priceId(l.invest.enterPrice(fund, 44_680_000_000))
        assertEquals(RateResult.Ok, l.invest.setRate(USD, 7_200_000))
        for (draft in listOf(
            ExchangeDraft(CNY, USDT, "10000", "1389.47", UiFixture.at(2026, 1, 5, 10, 0), "银行", ""),
            ExchangeDraft(USDT, CNY, "500", "3612.5", UiFixture.at(2026, 2, 5, 10, 0), "", "假的备注"),
        )) {
            assertTrue(l.invest.saveExchange(draft) is ExchangeSaveResult.Saved)
        }
    }

    /** 账本里的全部投资数据和设置。 */
    private fun dump(id: Long): List<String> =
        h.on(id) { l -> investDump(l.db) + l.db.rawRows("SELECT * FROM invest_exchange ORDER BY id") } + settings(id)

    private fun settings(id: Long): List<String> = h.on(id) { l -> l.db.rawRows("SELECT `key`, value FROM setting ORDER BY `key`") }

    private fun rows(id: Long, table: String): Int = h.on(id) { l -> l.db.rawRows("SELECT id FROM $table").size }

    // ---------- 界面 ----------

    private val settingsPage = hasTestTag(INVEST_SETTINGS_TAG)
    private val detail = hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG)
    private val editor = hasTestTag(INVEST_PORTFOLIO_EDITOR_TAG)
    private val wipeInput = hasTestTag(WIPE_INPUT_TAG)

    private fun inDialog(text: String): SemanticsMatcher = hasText(text, substring = true) and hasAnyAncestor(isDialog())

    private fun launchOn(id: Long) {
        h.switchTo(id)
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun openSettings() {
        h.tap("设置", bottomTab("设置"))
        h.see("设置页", settingsPage)
        // 组合和汇率是后台读的，读出来会把下面的入口往下推：等读完再点
        h.see("组合读出来了", hasText("个标的", substring = true))
        h.see("本位币读出来了", hasText("记账本位币"))
    }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun enabled(m: SemanticsMatcher) = rule.onNode(m).assertIsEnabled()

    /** 点 [button] 打开系统“保存文件”界面，返回它发出的请求。 */
    private fun startPicker(button: String): Intent {
        scrollTap(button, tappable(button))
        var request: Intent? = null
        checkNotNull(h.scenario).onActivity { request = shadowOf(it).nextStartedActivityForResult?.intent }
        assertNotNull("没有打开系统文件界面", request)
        return request!!
    }

    private fun deliver(request: Intent, file: File) {
        checkNotNull(h.scenario).onActivity {
            shadowOf(it).receiveResult(request, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        }
        rule.waitForIdle()
    }

    private fun lines(file: File): List<String> = file.readText(Charsets.UTF_8).split("\r\n").filter { it.isNotEmpty() }

    // ---------- 导出 ----------

    @Test
    fun `M8-11_1 the two export buttons write this ledger's full history under dated names`() {
        val id = invest("投资")
        seed(id)
        seed(invest("别的"), prefix = "别的")
        launchOn(id)
        openSettings()

        scrollTap("导出 CSV 入口", tappable("导出 CSV"))
        h.see("当前账本", hasText("当前账本：投资"))

        val trades = tmp.newFile("t.csv")
        val tradeRequest = startPicker("导出交易记录")
        assertEquals("tally-invest-trades-2026-12-08.csv", tradeRequest.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals("text/csv", tradeRequest.type)
        deliver(tradeRequest, trades)
        h.see("交易条数", hasText("已导出 3 笔交易"))
        val tradeLines = lines(trades)
        assertEquals("﻿日期,时间,类型,组合,标的,代码,市场,币种,数量,成交价,成交额,手续费,花费或拿回,备注", tradeLines.first())
        assertEquals(4, tradeLines.size)
        assertTrue(tradeLines.toString(), tradeLines.drop(1).all { "沪深三百" in it || "指数基金" in it })
        assertTrue("别的账本的数据不能出现", tradeLines.none { "别的" in it })

        val exchanges = tmp.newFile("e.csv")
        val exchangeRequest = startPicker("导出兑换记录")
        assertEquals("tally-invest-exchanges-2026-12-08.csv", exchangeRequest.getStringExtra(Intent.EXTRA_TITLE))
        deliver(exchangeRequest, exchanges)
        h.see("兑换条数", hasText("已导出 2 条兑换记录"))
        val exchangeLines = lines(exchanges)
        assertEquals("﻿日期,时间,换出币种,换出金额,换入币种,换入金额,汇率,汇率说明,渠道,备注", exchangeLines.first())
        assertEquals(3, exchangeLines.size)
        assertTrue(exchangeLines.toString(), "1389.47" in exchangeLines[1] && "3612.50" in exchangeLines[2])

        back()
        h.see("返回回到设置页", settingsPage)
    }

    @Test
    fun `M8-11_1b a file that cannot be written says so and the old result is gone on re-entry`() {
        val id = invest("投资")
        seed(id)
        launchOn(id)
        openSettings()
        scrollTap("导出 CSV 入口", tappable("导出 CSV"))

        deliver(startPicker("导出交易记录"), tmp.newFolder("是个文件夹"))
        h.see("失败的话", hasText("导出失败：没能写入这个文件，请换个位置再试"))

        back()
        h.see("设置页", settingsPage)
        scrollTap("导出 CSV 入口", tappable("导出 CSV"))
        h.see("导出页", tappable("导出交易记录"))
        assertEquals(0, h.count(hasText("导出失败", substring = true)))
    }

    @Test
    fun `M8-11_1c an export picked while the app locked is written only after unlocking`() {
        val id = invest("投资")
        seed(id)
        runBlocking { checkNotNull(h.container).lockSettings.setPin("123456") }
        h.switchTo(id)
        val s = h.launch()
        h.see("锁屏", hasText("输入密码"))
        h.enterPin("123456")
        h.see("总览", INVEST_OVERVIEW)
        openSettings()
        scrollTap("导出 CSV 入口", tappable("导出 CSV"))
        val request = startPicker("导出兑换记录")
        val file = tmp.newFile("e.csv")

        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        h.files.now += 61_000
        s.moveToState(Lifecycle.State.RESUMED)
        h.see("回来是锁屏", hasText("输入密码"))
        deliver(request, file)
        Thread.sleep(500) // 读写在后台线程：给“锁着时偷偷写”留出时间
        rule.waitForIdle()
        assertEquals("锁着时不写账目", 0L, file.length())

        h.enterPin("123456")
        h.see("解锁后写完", hasText("已导出 2 条兑换记录"))
        assertEquals(3, lines(file).size)
    }

    // ---------- 清空 ----------

    /** 第二步的“清空”按钮（不是填着这两个字的输入框）。 */
    private val confirmWipe = tappable("清空") and !hasSetTextAction()

    private fun startWipe() = scrollTap("清空全部记录", tappable("清空全部记录"))

    @Test
    fun `M8-11_2 wiping takes two confirmations, can be cancelled at each, and only touches this ledger`() {
        h.add(1, 1234, note = "假午饭")
        val id = invest("投资")
        seed(id)
        val other = invest("别的")
        seed(other, prefix = "别的")
        val before = dump(id)
        val otherBefore = dump(other)
        val portfolios = h.on(id) { l -> l.db.rawRows("SELECT * FROM invest_portfolio ORDER BY id") }
        val markets = h.on(id) { l -> l.db.rawRows("SELECT * FROM invest_market ORDER BY id") }
        val settingsBefore = settings(id)
        launchOn(id)
        openSettings()

        startWipe()
        h.see("账本名", inDialog("当前账本：投资"))
        h.see("写明标的也删", inDialog("标的也会删掉"))
        h.see("建议先备份", inDialog("建议先到「备份与恢复」备份一份"))
        h.tap("取消", inDialog("取消") and hasClickAction())
        assertEquals(0, h.count(wipeInput))
        assertEquals(before, dump(id))

        startWipe()
        h.tap("继续", inDialog("继续") and hasClickAction())
        rule.onNode(wipeInput).performScrollTo()
        rule.onNode(tappable("清空")).assertIsNotEnabled()
        rule.onNode(wipeInput).performTextInput("清")
        rule.onNode(tappable("清空")).assertIsNotEnabled()
        scrollTap("第二步取消", tappable("取消"))
        assertEquals(0, h.count(wipeInput))
        assertEquals(before, dump(id))

        startWipe()
        h.tap("继续", inDialog("继续") and hasClickAction())
        rule.onNode(wipeInput).performScrollTo().performTextInput("清空")
        rule.waitForIdle()
        enabled(confirmWipe)
        scrollTap("清空", confirmWipe)
        h.see("做完", hasText("已清空"))

        for (table in listOf("invest_trade", "invest_exchange", "invest_price", "invest_security")) {
            assertEquals(table, 0, rows(id, table))
        }
        assertEquals("组合保留", portfolios, h.on(id) { l -> l.db.rawRows("SELECT * FROM invest_portfolio ORDER BY id") })
        assertEquals("市场保留", markets, h.on(id) { l -> l.db.rawRows("SELECT * FROM invest_market ORDER BY id") })
        assertEquals("设置和参考汇率保留", settingsBefore, settings(id))
        assertEquals("另一本投资账本一行不动", otherBefore, dump(other))
        assertEquals("生活账本一笔不少", 1, rows(1, "entry"))

        h.tap("总览", bottomTab("总览"))
        h.see("总资产归零", hasText("¥0.00"))
        h.see("组合还在", hasText("人民币组") and hasClickAction())
        h.see("空组合还在", hasText("空组") and hasClickAction())
    }

    @Test
    fun `M8-11_2b leaving the settings tab drops a half-done wipe`() {
        val id = invest("投资")
        seed(id)
        val before = dump(id)
        launchOn(id)
        openSettings()
        startWipe()
        h.tap("继续", inDialog("继续") and hasClickAction())
        rule.onNode(wipeInput).performScrollTo().performTextInput("清空")
        rule.waitForIdle()

        h.tap("总览", bottomTab("总览"))
        h.see("总览", INVEST_OVERVIEW)
        openSettings()

        h.see("从头开始", tappable("清空全部记录"))
        assertEquals(0, h.count(wipeInput))
        assertEquals(before, dump(id))
    }

    // ---------- 隐藏金额 ----------

    private val any = SemanticsMatcher("any node") { true }

    /** 整棵树（不合并）上每个节点读得到的字：文字、读屏说明、输入内容。 */
    private fun everything(): List<String> = rule.onAllNodes(any, useUnmergedTree = true).fetchSemanticsNodes().flatMap { n ->
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)?.text) +
            listOfNotNull(n.config.getOrNull(SemanticsProperties.StateDescription))
    }

    /** 像金额的字：带货币符号、带“万”、千分位，或者两位小数（百分比和参考汇率不算）。 */
    private fun amounts(): List<String> {
        val amount = Regex("""[¥$₮]|万|\d,\d{3}|\d\.\d{2}(?![\d%])""")
        return everything().filter { amount.containsMatchIn(it.replace(Regex("""汇率 [\d.]+"""), "")) }
    }

    /** 还读得到的百分比；自己设的目标占比不算。 */
    private fun percentages(): List<String> =
        everything().filter { "%" in it.replace(Regex("""目标 \d+%"""), "") }

    private fun tones(): Set<Tone> =
        rule.onAllNodes(any, useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { it.config.getOrNull(InvestTone) }.toSet()

    private fun masks(): Int = everything().count { "****" in it }

    private val hide = hasContentDescription("隐藏金额") and hasClickAction()
    private val show = hasContentDescription("显示金额") and hasClickAction()

    /** 总览上藏着：读不到任何金额，百分比也藏（目标占比除外）。三个组合：总额、盈亏、已实现、环心、组合×2×3、币种合计×2；记过兑换后总览带资金，再加：总盈亏、净转入、仓位 vs 现金每币种 3 处、现金余额外币 2 处、本位币 1 处（本位币不再重复写折合，F18-3）、汇兑盈亏 1 处（F18-2）；藏百分比后再加：总收益率 1、组合实际占比 3、资产分布图例 6、USDT 的持仓和现金占比 2（另两个币种合计是负的，不写占比）；共 37 处。 */
    private fun assertHidden() {
        h.see("藏起来了", show)
        h.until("三十七处都是 ****") { masks() == 37 }
        assertEquals("还读得到金额", emptyList<String>(), amounts())
        assertEquals("还读得到百分比", emptyList<String>(), percentages())
        h.see("目标占比照常", hasText("目标 35%", substring = true))
    }

    @Test
    fun `M8-11_3 the eye hides every amount on the overview, hides percentages and can be undone`() {
        val id = invest("投资")
        seed(id)
        val before = dump(id)
        launchOn(id)
        h.see("金额在", hasText("¥4,086.00", substring = true))
        val shown = amounts().sorted()
        assertTrue("先确认这把尺子量得出金额：$shown", shown.size >= 12)
        assertEquals(0, masks())
        val shownPercentages = percentages().sorted()
        assertTrue("先确认量得出百分比：$shownPercentages", shownPercentages.any { "+1.39%" in it })

        h.tap("隐藏金额", hide)
        assertHidden()
        h.until("记在账本里") { "invest.hideAmounts" in settings(id).joinToString() }
        assertEquals("只多了这一个设置", before, dump(id).filterNot { "invest.hideAmounts" in it })

        // 换成按币种看也一样
        scrollTap("按币种", hasText("按币种") and isSelectable())
        assertEquals(emptyList<String>(), amounts())
        assertEquals(emptyList<String>(), percentages())
        assertEquals("藏着时不带涨跌色", emptySet<Tone>(), tones() - Tone.FLAT)
        scrollTap("按组合", hasText("按组合") and isSelectable())

        h.tap("显示金额", show)
        h.see("金额回来了", hasText("¥4,086.00", substring = true))
        assertEquals(0, masks())
        assertEquals(shown, amounts().sorted())
        assertEquals(shownPercentages, percentages().sorted())
    }

    @Test
    fun `M8-11_4 hidden survives leaving and restarting and another investment ledger is unaffected`() {
        val id = invest("投资")
        seed(id)
        val other = invest("别的")
        seed(other)
        launchOn(id)
        h.tap("隐藏金额", hide)
        assertHidden()

        openSettings()
        h.tap("总览", bottomTab("总览"))
        assertHidden()

        h.switchLedger("投资", "别的")
        h.see("另一本照常显示", hasText("¥4,086.00", substring = true))
        h.see("另一本的按钮是隐藏", hide)
        assertEquals(0, masks())

        h.switchLedger("别的", "投资")
        assertHidden()

        h.restart()
        h.see("总览", INVEST_OVERVIEW)
        assertHidden()
    }

    // ---------- 汇兑盈亏（F18-2） ----------

    private val fxRow = hasText("汇兑盈亏") and hasText("+20.00")
    private val priceRow = hasText("现价更新于", substring = true)

    /** 人民币 700 换 100 USDT，参考汇率 7.20；[holding] 时再买一个填了现价的 USDT 标的。 */
    private fun exchangeGain(holding: Boolean) {
        val id = invest("投资")
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合C", USDT))
            assertEquals(RateResult.Ok, l.invest.setRate(USDT, 7_200_000))
            val draft = ExchangeDraft(CNY, USDT, "700", "100", UiFixture.at(2026, 1, 5, 10, 0), "", "")
            assertTrue(l.invest.saveExchange(draft) is ExchangeSaveResult.Saved)
            if (holding) {
                val s = okId(l.invest.createSecurity(p, "测试币"))
                savedId(l.invest.saveTrade(TradeDraft(BUY, s, "1", "50", "0", UiFixture.at(2026, 3, 2, 10, 0))))
                priceId(l.invest.enterPrice(s, 6_000_000_000))
            }
        }
        launchOn(id)
        h.see("汇兑盈亏这一行", fxRow)
        assertEquals(1, h.count(hasText("汇兑盈亏")))
    }

    @Test
    fun `F18-2 the overview card shows the exchange gain even without a price line`() {
        exchangeGain(holding = false)
        assertEquals(0, h.count(priceRow))
    }

    @Test
    fun `F18-2 the exchange gain sits above the price update line`() {
        exchangeGain(holding = true)
        h.see("现价更新行", priceRow)
        fun top(m: SemanticsMatcher) = rule.onNode(m).fetchSemanticsNode().positionInRoot.y
        assertTrue("汇兑盈亏在现价更新上面", top(fxRow) < top(priceRow))
    }

    // ---------- 组合页的 ✎ ----------

    private val pencil = hasContentDescription("编辑组合") and hasClickAction()

    private fun openPortfolio(name: String) {
        scrollTap(name, hasText(name) and hasClickAction())
        h.see("组合页", detail)
    }

    private fun typeName(text: String) {
        val field = hasSetTextAction() and hasText("名字")
        h.see("名字框", field)
        rule.onNode(field).performTextClearance()
        rule.onNode(field).performTextInput(text)
        rule.waitForIdle()
    }

    private fun names(id: Long): List<String> = h.on(id) { l -> l.db.rawRows("SELECT name FROM invest_portfolio ORDER BY sortOrder") }

    @Test
    fun `M8-11_5 renaming from the portfolio page returns to it and the overview follows`() {
        val id = invest("投资")
        seed(id)
        launchOn(id)
        openPortfolio("人民币组")

        h.tap("编辑组合", pencil)
        h.see("组合编辑页", editor)
        typeName("改过的组")
        h.tap("保存", tappable("保存"))

        h.see("回到组合页", detail)
        h.see("新名字", hasText("改过的组") and hasAnyAncestor(detail))
        assertEquals(0, h.count(editor))
        assertTrue(names(id).toString(), "改过的组" in names(id).first())

        back()
        h.see("总览跟着变", hasText("改过的组") and hasClickAction())
        assertEquals(0, h.count(hasText("人民币组") and hasClickAction()))
    }

    @Test
    fun `M8-11_5b the currency rule holds and back from the editor changes nothing`() {
        val id = invest("投资")
        seed(id)
        val before = dump(id)
        launchOn(id)
        openPortfolio("人民币组")
        h.tap("编辑组合", pencil)
        h.see("组合编辑页", editor)

        scrollTap("改成美元", hasText("美元 USD") and hasClickAction())
        h.tap("保存", tappable("保存"))
        h.see("不让改", hasText("这个组合里已经有交易，不能改币种。"))
        assertEquals(before, dump(id))

        back()
        h.see("回到组合页", detail)
        assertEquals(0, h.count(editor))
        back()
        h.see("回到总览", INVEST_OVERVIEW)

        // 再点开编辑页，上一次没存的改动和提示不带过来
        openPortfolio("人民币组")
        h.tap("编辑组合", pencil)
        h.see("组合编辑页", editor)
        assertEquals(0, h.count(hasText("不能改币种", substring = true)))
        h.tap("返回", hasContentDescription("返回") and hasClickAction())
        h.see("回到组合页", detail)
        assertEquals(before, dump(id))
    }

    @Test
    fun `M8-11_5c deleting an empty portfolio from its page lands on the overview`() {
        val id = invest("投资")
        seed(id)
        launchOn(id)
        openPortfolio("空组")
        h.tap("编辑组合", pencil)
        h.see("组合编辑页", editor)

        scrollTap("删除这个组合", tappable("删除这个组合"))
        h.tap("确认删除", tappable("删除") and hasAnyAncestor(isDialog()))

        h.see("回到总览", INVEST_OVERVIEW)
        assertEquals(0, h.count(detail))
        assertEquals(0, h.count(editor))
        assertEquals(0, h.count(hasText("空组") and hasClickAction()))
        assertNotEquals("", names(id).joinToString())
        assertEquals(2, names(id).size)
    }

    // ---------- 过时的文字 ----------

    @Test
    fun `M8-11_6 the new-ledger page no longer says exchange is coming later`() {
        h.launch()
        h.see("首页", homeTab)
        h.tap("账本名", ledgerButton("生活账本"))
        h.tap("新建账本", tappable("新建账本"))

        h.see("投资账本的说明", hasText("持仓、买卖、分红、盈亏、货币兑换", substring = true))
        assertEquals(0, h.count(hasText("下一版", substring = true)))
    }
}
