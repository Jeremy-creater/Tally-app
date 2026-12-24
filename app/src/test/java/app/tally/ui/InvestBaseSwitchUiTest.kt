package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.data.meta.LedgerCreateResult
import app.tally.ui.invest.INVEST_SETTINGS_TAG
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
 * WI-10：投资账本设置页里切换本位币（PRD F14-1，效果图 invest-f14-base ① ②）。
 * 夹具（真实方向）：本位币美元，1 人民币 = 0.138889 美元，1 港币 = 0.127778 美元；
 * 三个组合市值 人民币 10,000.00、美元 2,000.00、港币 1,000.00。手算：换成人民币后 美元 = 7.199994、港币 = 0.920001；
 * 总资产 $3,516.67 → ¥25,319.99。全部假数据，真库，真界面。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestBaseSwitchUiTest {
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

    private val settings = androidx.compose.ui.test.hasTestTag(INVEST_SETTINGS_TAG)
    private val inDialog = hasAnyAncestor(isDialog())

    /** 建一本美元本位的投资账本。[hkdRate] 为假时不填港币汇率，[cnyRate] 为假时不填人民币汇率。 */
    private fun seed(hkdRate: Boolean = true, cnyRate: Boolean = true): Long {
        val id = runBlocking {
            (h.hub.create(LedgerType.INVESTMENT, "投资", baseCurrency = "USD") as LedgerCreateResult.Created).id
        }
        h.switchTo(id)
        h.on(id) { l ->
            val a = okId(l.invest.createPortfolio("组合A", CNY))
            val b = okId(l.invest.createPortfolio("组合B", USD))
            val c = okId(l.invest.createPortfolio("港股", HKD))
            val sa = okId(l.invest.createSecurity(a, "沪深300ETF", "510300"))
            val sb = okId(l.invest.createSecurity(b, "假科技", "FAKE"))
            val sc = okId(l.invest.createSecurity(c, "假港股", "00001"))
            val t = UiFixture.at(2026, 12, 5, 10, 0)
            for ((s, price) in listOf(sa to "100", sb to "20", sc to "10")) {
                savedId(l.invest.saveTrade(TradeDraft(TradeType.BUY, s, "100", price, "0", t)))
            }
            priceId(l.invest.enterPrice(sa, 10_000_000_000))
            priceId(l.invest.enterPrice(sb, 2_000_000_000))
            priceId(l.invest.enterPrice(sc, 1_000_000_000))
            if (cnyRate) l.invest.setRate(CNY, 138_889)
            if (hkdRate) l.invest.setRate(HKD, 127_778)
        }
        return id
    }

    private fun openSettings() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("设置", bottomTab("设置"))
        h.see("设置页", settings)
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo()
        rule.waitForIdle()
        rule.onNode(m).performClick()
        rule.waitForIdle()
    }

    private fun baseRow(): SemanticsMatcher = tappable("记账本位币") and hasAnyAncestor(settings)

    private fun choose(label: String) {
        // 先等页面上方的行（组合、汇率）都读出来，免得点的时候这一行还在挪位置
        h.see("港股组合行", hasText("港股") and hasAnyAncestor(settings))
        h.see("汇率行", hasText("1 HKD =") and hasAnyAncestor(settings))
        scrollTap("记账本位币行", baseRow())
        h.tap("选 $label", tappable(label) and inDialog)
    }

    private fun raw(id: Long, sql: String): List<String> = h.on(id) { l -> l.db.rawRows(sql) }

    private fun settingsTable(id: Long) = raw(id, "SELECT `key`, value FROM setting ORDER BY `key`")

    private fun tradesTable(id: Long) = raw(id, "SELECT * FROM invest_trade ORDER BY id")

    private fun title(from: String, to: String) = hasText("把本位币从${from}换成${to}？") and inDialog

    /** 确认框里的一行：币种名、“现在”、“换完”都在同一个节点里。 */
    private fun dialogRow(name: String, now: String, after: String): SemanticsMatcher =
        hasText(name) and hasText(now) and hasText(after) and inDialog

    private val switched = listOf(
        "invest.baseCurrency|CNY",
        "invest.rate.HKD|920001",
        "invest.rate.USD|7199994",
    )

    private fun investSettings(id: Long) = raw(id, "SELECT `key`, value FROM setting WHERE `key` LIKE 'invest.%' ORDER BY `key`")

    private fun installFailure(id: Long, event: String, key: String) = h.on(id) { l ->
        l.db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER f1 BEFORE $event ON setting WHEN NEW.`key` = '$key' BEGIN SELECT RAISE(ABORT, 'boom'); END",
        )
    }

    private fun dropFailure(id: Long) = h.on(id) { l -> l.db.openHelper.writableDatabase.execSQL("DROP TRIGGER f1") }

    private val errorText = hasText("没有换成，本位币和汇率都没动，请再试一次")

    @Test
    fun `WI-10-01 the row is tappable and the chooser offers only CNY and USD`() {
        seed()
        openSettings()
        h.see("子标题", hasText("总资产、盈亏折合成这个币种"))
        h.see("说明", hasText("点“记账本位币”进入切换页；只能选人民币或美元"))
        h.see("当前本位币", baseRow() and hasText("美元 USD"))
        scrollTap("记账本位币行", baseRow())
        h.see("选项 人民币", tappable("人民币 CNY") and inDialog)
        h.see("选项 美元", tappable("美元 USD") and inDialog)
        for (other in listOf("港币 HKD", "USDT", "USDC")) {
            assertEquals("$other 不能当本位币", 0, h.count(hasText(other) and inDialog))
        }
    }

    @Test
    fun `WI-10-02 choosing CNY opens a dialog whose rows and totals match the hand numbers`() {
        val id = seed()
        openSettings()
        val before = settingsTable(id)
        choose("人民币 CNY")
        h.see("确认框标题", title("美元", "人民币"))
        h.see("美元行", dialogRow("美元", "（本位币）", "1 USD = 7.199994 CNY"))
        h.see("港币行", dialogRow("港币", "1 HKD = 0.127778 USD", "1 HKD = 0.920001 CNY"))
        h.see("人民币行", dialogRow("人民币", "1 CNY = 0.138889 USD", "（新本位币）"))
        h.see("总资产变化", hasText("总资产：$3,516.67 → 约 ¥25,319.99") and inDialog)
        h.see("取整提醒", hasText("再换回美元", substring = true) and hasText("第 6 位小数的取整", substring = true) and inDialog)
        h.see("取整提醒里的数", hasText("（1 人民币 = 0.138889 美元）", substring = true) and inDialog)
        assertEquals("没有要清空的", 0, h.count(hasText("会被清空", substring = true) and inDialog))
        h.see("取消", tappable("取消") and inDialog)
        h.see("换成人民币", tappable("换成人民币") and inDialog)
        assertEquals("弹框只是预览，没写库", before, settingsTable(id))
    }

    @Test
    fun `WI-10-03 confirm writes the settings and the overview uses the new base`() {
        val id = seed()
        openSettings()
        val trades = tradesTable(id)
        choose("人民币 CNY")
        h.tap("换成人民币", tappable("换成人民币") and inDialog)
        h.until("设置写好了") { investSettings(id) == switched }
        assertEquals("交易一条没动", trades, tradesTable(id))
        h.see("设置页显示人民币", baseRow() and hasText("人民币 CNY"))
        assertEquals("框关了", 0, h.count(isDialog()))
        h.see("美元汇率行用新本位币", hasText("7.199994 CNY"))

        h.tap("总览", bottomTab("总览"))
        h.see("总览用人民币", hasText("总资产 · 折合人民币"))
        h.see("总资产 ¥25,319.99", hasText("¥25,319.99"))
    }

    @Test
    fun `WI-10-04 cancel and the current base leave everything unchanged`() {
        val id = seed()
        openSettings()
        val before = settingsTable(id)
        val trades = tradesTable(id)

        choose("人民币 CNY")
        h.see("确认框", title("美元", "人民币"))
        h.tap("取消", tappable("取消") and inDialog)
        rule.waitForIdle()
        assertEquals("框关了", 0, h.count(isDialog()))
        assertEquals("取消后设置一点没变", before, settingsTable(id))
        h.see("还是美元", baseRow() and hasText("美元 USD"))

        choose("美元 USD")
        rule.waitForIdle()
        assertEquals("选当前本位币没有确认框", 0, h.count(hasText("把本位币从", substring = true)))
        assertEquals("选当前本位币没有任何框", 0, h.count(isDialog()))
        assertEquals("选当前本位币没写库", before, settingsTable(id))
        assertEquals(trades, tradesTable(id))
    }

    @Test
    fun `WI-10-05 confirm tapped twice without waiting applies the switch once`() {
        val id = seed()
        openSettings()
        h.on(id) { l ->
            l.db.openHelper.writableDatabase.execSQL("CREATE TABLE audit (n INTEGER)")
            l.db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER a1 AFTER UPDATE ON setting WHEN NEW.`key` = 'invest.baseCurrency' BEGIN INSERT INTO audit VALUES (1); END",
            )
        }
        choose("人民币 CNY")
        val confirm = tappable("换成人民币") and inDialog
        h.see("换成人民币", confirm)
        rule.onNode(confirm).performClick()
        // 第二下：框可能已经关了（那就是没有第二次），没关就必须是无效的
        runCatching { rule.onNode(confirm).performClick() }
        h.until("设置写好了") { investSettings(id) == switched }
        rule.waitForIdle()
        assertEquals("设置和一次切换的结果一样", switched, investSettings(id))
        assertEquals("本位币只被改了一次", listOf("1"), raw(id, "SELECT COUNT(*) FROM audit"))
    }

    @Test
    fun `WI-10-06 a failing write shows a message and changes nothing`() {
        val id = seed()
        openSettings()
        val before = settingsTable(id)
        val trades = tradesTable(id)
        installFailure(id, "UPDATE", "invest.rate.HKD")
        choose("人民币 CNY")
        h.tap("换成人民币", tappable("换成人民币") and inDialog)
        h.see("出错提示", errorText)
        assertEquals("全部不变", before, settingsTable(id))
        assertEquals(trades, tradesTable(id))
        assertEquals("框关了", 0, h.count(isDialog()))
        h.see("设置页还是美元", baseRow() and hasText("美元 USD"))
    }

    @Test
    fun `WI-10-07a currencies that get cleared are listed with the reason`() {
        val id = seed(cnyRate = false)
        openSettings()
        choose("人民币 CNY")
        h.see("确认框", title("美元", "人民币"))
        h.see("港币被清空", dialogRow("港币", "1 HKD = 0.127778 USD", "会被清空（要重新填）"))
        h.see("美元被清空", dialogRow("美元", "（本位币）", "会被清空（要重新填）"))
        h.tap("换成人民币", tappable("换成人民币") and inDialog)
        h.until("换完了") { investSettings(id) == listOf("invest.baseCurrency|CNY") }
        h.tap("总览", bottomTab("总览"))
        h.see("总览提示未计入", hasText("未计入", substring = true))
    }

    @Test
    fun `WI-10-07b a currency that was never filled stays unfilled and asks you to fill it`() {
        val id = seed(hkdRate = false)
        openSettings()
        choose("人民币 CNY")
        h.see("港币行", dialogRow("港币", "未填", "仍未填（要你填）"))
        assertEquals("没有要清空的", 0, h.count(hasText("会被清空", substring = true) and inDialog))
        h.tap("取消", tappable("取消") and inDialog)
        assertTrue(investSettings(id).none { it.startsWith("invest.rate.HKD") })
    }

    private fun failThenRecover(event: String, key: String) {
        val id = seed()
        openSettings()
        val before = settingsTable(id)
        val trades = tradesTable(id)
        installFailure(id, event, key)
        choose("人民币 CNY")
        h.tap("换成人民币", tappable("换成人民币") and inDialog)
        h.see("出错提示", errorText)
        assertEquals("失败后设置不变", before, settingsTable(id))

        dropFailure(id)
        choose("人民币 CNY")
        h.tap("再点换成人民币", tappable("换成人民币") and inDialog)
        h.until("第二次写好了") { investSettings(id) == switched }
        h.until("出错提示没了") { h.count(errorText) == 0 }
        h.see("设置页显示人民币", baseRow() and hasText("人民币 CNY"))
        assertEquals("交易没动", trades, tradesTable(id))
    }

    @Test
    fun `WI-10-09a after a failed confirm (update variant) the screen can confirm again`() =
        failThenRecover("UPDATE", "invest.rate.HKD")

    @Test
    fun `WI-10-09b after a failed confirm (insert variant) the screen can confirm again`() =
        failThenRecover("INSERT", "invest.rate.USD")
}
