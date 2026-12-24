package app.tally.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.investDump
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.data.meta.LedgerCreateResult
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * WI-13：投资账本的设置页（PRD F12-10/F12-11，效果图 ⑫ ⑬）——组合的新建/修改/删除/排序、市场、参考汇率、
 * 只读的本位币；有“备份与恢复”（M8 起整机备份）、导出和清空（细节见 InvestDataUiTest）。被拒绝时显示原因，库里什么都不变。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestSettingsTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val settings = hasTestTag(INVEST_SETTINGS_TAG)

    /** 建一本投资账本（本位币 [base]）并切过去。 */
    private fun invest(name: String = "投资", base: InvestCurrency = InvestCurrency.CNY): Long {
        val id = runBlocking {
            (h.hub.create(LedgerType.INVESTMENT, name, baseCurrency = base.code) as LedgerCreateResult.Created).id
        }
        h.switchTo(id)
        return id
    }

    private fun openSettings() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("设置", bottomTab("设置"))
        h.see("设置页", settings)
    }

    private fun dump(id: Long): List<String> = h.on(id) { l -> investDump(l.db) }

    private fun rows(id: Long, sql: String): List<String> = h.on(id) { l -> l.db.rawRows(sql) }

    /** 输入框（按标签找）。 */
    private fun field(label: String): SemanticsMatcher = hasSetTextAction() and hasText(label, substring = true)

    private fun type(label: String, text: String) {
        h.see("输入框 $label", field(label))
        rule.onNode(field(label)).performTextClearance()
        rule.onNode(field(label)).performTextInput(text)
        rule.waitForIdle()
    }

    /** 设置页里的一个组合行。 */
    private fun portfolioRow(name: String): SemanticsMatcher = hasText(name) and hasClickAction() and hasAnyAncestor(settings)

    /** 参考汇率的一行，“1 [code] =”。 */
    private fun rateRow(code: String): SemanticsMatcher = hasText("1 $code =") and hasClickAction()

    private val newPortfolio = tappable("＋ 新建组合")
    private val save = tappable("保存")

    private fun assertNoClick(what: String, text: String) {
        h.see(what, hasText(text))
        assertEquals("$what 不该能点", 0, h.count(hasText(text) and hasClickAction()))
    }

    /** 对节点做无障碍的自定义操作（“上移”“下移”，拖动之外的另一种调顺序方式）。 */
    private fun customAction(m: SemanticsMatcher, label: String) {
        h.see("要调顺序的行", m)
        val actions = rule.onNode(m).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
        val action = actions?.firstOrNull { it.label == label }
        assertNotNull("这一行没有“$label”操作", action)
        rule.runOnIdle { action!!.action() }
        rule.waitForIdle()
    }

    @Test
    fun `M7-13_01 adding portfolio 组合A CNY target 35 is saved and listed`() {
        val id = invest()
        openSettings()
        h.tap("新建组合", newPortfolio)
        h.see("新建组合页", hasText("新建组合"))
        type("名字", "组合A")
        h.tap("币种 人民币", tappable("人民币 CNY"))
        type("目标占比", "35")
        h.tap("保存", save)

        h.until("库里有新组合") { h.files.count("ledger_$id.db", "invest_portfolio") == 1 }
        assertEquals(listOf("组合A|CNY|3500|0"), rows(id, "SELECT name, currency, targetBp, sortOrder FROM invest_portfolio"))
        h.see("列表里的新组合", portfolioRow("组合A") and hasText("CNY") and hasText("目标 35% · 0 个标的"))
        assertEquals("编辑页已关", 0, h.count(hasText("新建组合")))
    }

    @Test
    fun `M7-13_02 refusals show the message, save nothing, and the save button works again`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", InvestCurrency.CNY, 35))
            val s = okId(l.invest.createSecurity(p, "沪深300ETF"))
            savedId(l.invest.saveTrade(TradeDraft(TradeType.BUY, s, "100", "4", "0", UiFixture.at(2026, 12, 1, 10, 0))))
        }
        openSettings()
        val before = dump(id)

        // (b) 组合里还有标的，不能删
        h.tap("打开组合", portfolioRow("组合A"))
        h.see("修改组合页", hasText("修改组合"))
        h.tap("删除这个组合", tappable("删除这个组合"))
        h.see("不能删的原因", hasText("组合里还有 1 个标的，先把标的删掉或移到别的组合，才能删组合。"))
        assertEquals("删组合被拒绝后库没变", before, dump(id))

        // (c) 有交易，不能改币种
        h.tap("币种 美元", tappable("美元 USD"))
        h.tap("保存", save)
        h.see("不能改币种的原因", hasText("这个组合里已经有交易，不能改币种。"))
        assertEquals("改币种被拒绝后库没变", before, dump(id))

        // (d) 目标占比超出 0–100
        h.tap("币种改回人民币", tappable("人民币 CNY"))
        type("目标占比", "101")
        h.tap("保存", save)
        h.see("目标占比超范围的原因", hasText("目标占比 0–100"))
        assertEquals("目标占比被拒绝后库没变", before, dump(id))
        h.tap("返回", hasContentDescription("返回") and hasClickAction())
        h.see("回到设置页", newPortfolio)

        // (a) 同名（不分大小写）
        h.tap("新建组合", newPortfolio)
        type("名字", "组合a")
        h.tap("保存", save)
        h.see("同名的原因", hasText("已有同名组合"))
        assertEquals("同名被拒绝后库没变", before, dump(id))

        // L12：被拒绝后改一下还能再存
        rule.onNode(save).assertIsEnabled()
        type("名字", "组合A2")
        h.tap("再存一次", save)
        h.until("改名后存上了") { rows(id, "SELECT name FROM invest_portfolio WHERE name = '组合A2'").size == 1 }
        assertEquals(2, h.files.count("ledger_$id.db", "invest_portfolio"))
    }

    @Test
    fun `M7-13_03 setting the USD rate to 7_20 stores 7200000 and updates the overview total`() {
        val id = invest()
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("美股", InvestCurrency.USD))
            val s = okId(l.invest.createSecurity(p, "标普500"))
            savedId(l.invest.saveTrade(TradeDraft(TradeType.BUY, s, "10", "10", "0", UiFixture.at(2026, 12, 1, 10, 0))))
        }
        h.launch()
        h.see("没填汇率时总资产是 0", hasText("¥0.00") and hasAnyAncestor(INVEST_OVERVIEW))

        h.tap("设置", bottomTab("设置"))
        h.see("美元汇率还没填", rateRow("USD") and hasText("未填"))
        h.tap("美元汇率", rateRow("USD"))
        type("1 USD = ? CNY", "7.20")
        h.tap("保存", save)

        h.see("汇率行显示 7.20 CNY", rateRow("USD") and hasText("7.20 CNY"))
        assertEquals(listOf("7200000"), rows(id, "SELECT value FROM setting WHERE `key` = 'invest.rate.USD'"))

        h.tap("总览", bottomTab("总览"))
        h.see("总览按 7.2 折合", hasText("¥720.00") and hasAnyAncestor(INVEST_OVERVIEW))
        assertEquals("旧的总资产不在了", 0, h.count(hasText("¥0.00") and hasAnyAncestor(INVEST_OVERVIEW)))
    }

    @Test
    fun `M7-13_04 backup, export and wipe entries and the base currency is read-only`() {
        invest()
        openSettings()
        h.see("组合区", hasText("组合（拖动调顺序）"))
        h.see("市场区", hasText("市场（给标的分类用，可不填）"))
        h.see("汇率区", hasText("参考汇率（只用来折合总资产，不改任何已记的金额）"))
        // F14-1 需求变了（原来“建账本时定，不能改”、断言不能点）：本位币现在能点，进切换（细节见 InvestBaseSwitchUiTest）
        h.see("记账本位币能点", tappable("记账本位币"))
        h.see("本位币的值", hasText("人民币 CNY"))

        h.see("备份与恢复入口", tappable("备份与恢复"))
        // M8 需求变了（原来“导出、清空下一版做”，断言页脚一处、没有这两项）：现在有导出和清空（F13-4、F13-11），页脚删掉
        assertEquals("过时的页脚不在了", 0, h.count(hasText("下一版做", substring = true)))
        h.see("导出入口", tappable("导出 CSV"))
        h.see("清空入口", tappable("清空全部记录"))
    }

    @Test
    fun `M7-13_05a a CNY ledger has one rate row per non-base currency`() {
        invest()
        openSettings()
        for (code in listOf("USD", "USDT", "USDC", "HKD")) {
            h.see("$code 的汇率行，未填", rateRow(code) and hasText("未填"))
        }
        assertEquals("本位币没有汇率行", 0, h.count(hasText("1 CNY =")))
        val tops = listOf("USD", "USDT", "USDC", "HKD").map { rule.onNode(rateRow(it)).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("按 USD、USDT、USDC、HKD 排", tops.sorted(), tops)
    }

    @Test
    fun `M7-13_05b a USDT ledger lists CNY USD USDC HKD and shows a set rate in USDT`() {
        val id = invest("币圈", InvestCurrency.USDT)
        openSettings()
        for (code in listOf("CNY", "USD", "USDC", "HKD")) {
            h.see("$code 的汇率行，未填", rateRow(code) and hasText("未填"))
        }
        assertEquals("本位币没有汇率行", 0, h.count(hasText("1 USDT =")))
        // F14-1 需求变了：“建账本时定，不能改”的说明没有了，值照常显示
        h.see("本位币是 USDT", hasText("USDT"))

        h.tap("人民币汇率", rateRow("CNY"))
        type("1 CNY = ? USDT", "0.140845")
        h.tap("保存", save)
        h.see("人民币行显示 0.140845 USDT", rateRow("CNY") and hasText("0.140845 USDT"))
        assertEquals(listOf("140845"), rows(id, "SELECT value FROM setting WHERE `key` = 'invest.rate.CNY'"))
    }

    @Test
    fun `M7-13_06 invalid rates show the cashbook messages and write nothing`() {
        val id = invest()
        openSettings()
        h.tap("美元汇率", rateRow("USD"))
        for ((input, message) in listOf("0" to "汇率要大于 0", "1001" to "汇率太大了", "7.1234567" to "最多 6 位小数")) {
            type("1 USD = ? CNY", input)
            h.tap("保存 $input", save)
            h.see("“$input”的提示", hasText(message))
            assertEquals("“$input”没写设置", emptyList<String>(), rows(id, "SELECT value FROM setting WHERE `key` = 'invest.rate.USD'"))
        }
    }

    @Test
    fun `M7-13_07 moving a portfolio to the top reorders the DB and the overview, and deleting a market clears it from securities`() {
        val id = invest()
        val security = h.on(id) { l ->
            okId(l.invest.createPortfolio("甲组合", InvestCurrency.CNY))
            okId(l.invest.createPortfolio("乙组合", InvestCurrency.CNY))
            val c = okId(l.invest.createPortfolio("丙组合", InvestCurrency.CNY))
            val market = okId(l.invest.createMarket("A股"))
            okId(l.invest.createSecurity(c, "沪深300ETF", "510300", market))
        }
        openSettings()

        customAction(portfolioRow("丙组合"), "上移")
        customAction(portfolioRow("丙组合"), "上移")
        h.until("丙排到最前") {
            rows(id, "SELECT name, sortOrder FROM invest_portfolio ORDER BY sortOrder") == listOf("丙组合|0", "甲组合|1", "乙组合|2")
        }

        h.tap("总览", bottomTab("总览"))
        val names = listOf("丙组合", "甲组合", "乙组合")
        names.forEach { h.see("总览上的 $it", hasText(it) and hasAnyAncestor(INVEST_OVERVIEW)) }
        // 备份提醒（F21-7）在读到上次备份时间后才插进来，会把组合行往下推；等它出现再量位置
        h.see("备份提醒", hasText("还没备份过"))
        // WI-15 起圆环图例里也写组合名；顺序看“我的组合”里可点的那一行
        // （排在屏幕外的行 boundsInRoot 会被裁成 0，用不裁剪的 positionInRoot）
        val tops = names.map { rule.onNode(hasText(it) and hasClickAction() and hasAnyAncestor(INVEST_OVERVIEW)).fetchSemanticsNode().positionInRoot.y }
        assertEquals("总览按新顺序排", tops.sorted(), tops)

        h.tap("设置", bottomTab("设置"))
        h.tap("市场管理", hasText("A股", substring = true) and hasClickAction())
        h.tap("删除 A股", hasContentDescription("删除 A股") and hasClickAction())
        h.tap("确认删除", tappable("删除"))
        h.until("市场删掉了") { h.files.count("ledger_$id.db", "invest_market") == 0 }
        assertEquals(listOf("null"), rows(id, "SELECT marketId FROM invest_security WHERE id = $security"))
        h.until("市场行不见了") { h.count(hasText("A股")) == 0 }
    }

    @Test
    fun `M7-13_08 targets over 100 percent show a hint but still save`() {
        val id = invest()
        h.on(id) { l ->
            okId(l.invest.createPortfolio("甲组合", InvestCurrency.CNY, 35))
            okId(l.invest.createPortfolio("乙组合", InvestCurrency.CNY, 40))
            okId(l.invest.createPortfolio("丙组合", InvestCurrency.CNY, 20))
        }
        openSettings()
        h.tap("新建组合", newPortfolio)
        type("名字", "丁组合")
        type("目标占比", "6")
        h.see("超过 100% 的提醒", hasText("所有组合的目标加起来是 101%，超过 100% 了。可以照样保存，只是提醒。"))
        h.tap("保存", save)
        h.until("照样存上了") { rows(id, "SELECT targetBp FROM invest_portfolio WHERE name = '丁组合'") == listOf("600") }
    }

    @Test
    fun `M7-13_09 a double tap on save creates exactly one portfolio`() {
        val id = invest()
        openSettings()
        h.tap("新建组合", newPortfolio)
        type("名字", "组合A")
        h.tap("币种 人民币", tappable("人民币 CNY"))

        rule.mainClock.autoAdvance = false
        rule.onNode(save).performClick()
        rule.onNode(save).performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        h.until("编辑页关了") { h.count(hasText("新建组合")) == 0 }
        assertEquals(listOf("组合A|0"), rows(id, "SELECT name, sortOrder FROM invest_portfolio"))
        assertEquals("第二下是忽略，不是被拒绝", 0, h.count(hasText("已有同名组合")))
        assertEquals("列表里正好一个", 1, h.count(portfolioRow("组合A")))
    }

    // ---------- 删组合 ----------

    @Test
    fun `deleting an empty portfolio asks first, cancel keeps it and confirm removes it`() {
        val id = invest()
        h.on(id) { l ->
            okId(l.invest.createPortfolio("留下的", InvestCurrency.CNY))
            okId(l.invest.createPortfolio("空组合", InvestCurrency.CNY))
        }
        openSettings()
        val before = dump(id)

        h.tap("打开组合", portfolioRow("空组合"))
        h.tap("删除这个组合", tappable("删除这个组合"))
        h.see("确认框", hasText("删除组合「空组合」？"))
        h.tap("取消", tappable("取消") and hasAnyAncestor(isDialog()))
        assertEquals("确认框关了", 0, h.count(isDialog()))
        assertEquals("取消后库没变", before, dump(id))

        h.tap("删除这个组合", tappable("删除这个组合"))
        h.tap("删除", tappable("删除") and hasAnyAncestor(isDialog()))
        h.until("组合删掉了") { h.files.count("ledger_$id.db", "invest_portfolio") == 1 }
        assertEquals(listOf("留下的|0"), rows(id, "SELECT name, sortOrder FROM invest_portfolio"))
        h.see("回到设置页", newPortfolio)
        assertEquals("列表里没有空组合", 0, h.count(portfolioRow("空组合")))
    }

    // ---------- 写库出错和过期的卡片 ----------

    private fun openMarkets() {
        h.tap("市场管理", hasText("管理 ›") and hasClickAction())
        h.see("市场页", hasText("＋ 新建市场"))
    }

    /** 让账本 [id] 里对 [table] 的 [op]（INSERT / UPDATE / DELETE）一律失败。 */
    private fun breakWrites(id: Long, table: String, op: String) = h.on(id) { l ->
        l.db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER break_${table}_$op BEFORE $op ON $table BEGIN SELECT RAISE(ABORT, 'boom'); END",
        )
    }

    private fun repairWrites(id: Long, table: String, op: String) = h.on(id) { l ->
        l.db.openHelper.writableDatabase.execSQL("DROP TRIGGER break_${table}_$op")
    }

    private fun failed(text: String): SemanticsMatcher = hasText(text, substring = true)

    @Test
    fun `deleting the market whose rename card is open closes the card`() {
        val id = invest()
        h.on(id) { l ->
            okId(l.invest.createMarket("A股"))
            okId(l.invest.createMarket("港股"))
        }
        openSettings()
        openMarkets()
        h.tap("改名 A股", hasContentDescription("改名 A股"))
        h.see("改名卡片", hasText("改市场名"))

        // 删别的市场：卡片还在
        h.tap("删除 港股", hasContentDescription("删除 港股"))
        h.tap("删除", tappable("删除") and hasAnyAncestor(isDialog()))
        h.until("港股删掉了") { rows(id, "SELECT name FROM invest_market") == listOf("A股") }
        h.see("删的是别的市场，卡片还在", hasText("改市场名"))

        h.tap("删除 A股", hasContentDescription("删除 A股"))
        h.tap("删除", tappable("删除") and hasAnyAncestor(isDialog()))
        h.until("A股删掉了") { rows(id, "SELECT name FROM invest_market").isEmpty() }
        h.until("改名卡片关了") { h.count(hasText("改市场名")) == 0 }
    }

    @Test
    fun `a failing portfolio save shows a message, keeps the page and can be retried`() {
        val id = invest()
        openSettings()
        h.tap("新建组合", newPortfolio)
        type("名字", "组合A")
        breakWrites(id, "invest_portfolio", "INSERT")
        h.tap("保存", save)
        h.see("没存上的提示", failed("没有保存"))
        rule.onNode(save).assertIsEnabled()

        repairWrites(id, "invest_portfolio", "INSERT")
        h.tap("再存一次", save)
        h.until("存上了") { h.files.count("ledger_$id.db", "invest_portfolio") == 1 }
    }

    @Test
    fun `a failing portfolio delete shows a message and keeps the portfolio`() {
        val id = invest()
        h.on(id) { l -> okId(l.invest.createPortfolio("空组合", InvestCurrency.CNY)) }
        openSettings()
        h.tap("打开组合", portfolioRow("空组合"))
        breakWrites(id, "invest_portfolio", "DELETE")
        h.tap("删除这个组合", tappable("删除这个组合"))
        h.tap("删除", tappable("删除") and hasAnyAncestor(isDialog()))
        h.see("没删成的提示", failed("没有删除"))
        assertEquals("确认框关了", 0, h.count(isDialog()))
        assertEquals(1, h.files.count("ledger_$id.db", "invest_portfolio"))
    }

    @Test
    fun `a failing reorder shows a message and keeps the order`() {
        val id = invest()
        h.on(id) { l ->
            okId(l.invest.createPortfolio("甲", InvestCurrency.CNY))
            okId(l.invest.createPortfolio("乙", InvestCurrency.CNY))
        }
        openSettings()
        breakWrites(id, "invest_portfolio", "UPDATE")
        customAction(portfolioRow("乙"), "上移")
        h.see("没改成的提示", failed("顺序没改成"))
        assertEquals(listOf("甲|0", "乙|1"), rows(id, "SELECT name, sortOrder FROM invest_portfolio ORDER BY sortOrder"))
    }

    @Test
    fun `a failing rate save or clear shows a message under the rate`() {
        val id = invest()
        openSettings()
        h.tap("美元汇率", rateRow("USD"))
        type("1 USD = ? CNY", "7.20")
        breakWrites(id, "setting", "INSERT")
        h.tap("保存", save)
        h.see("没存上的提示", failed("没有保存"))
        rule.onNode(save).assertIsEnabled()

        repairWrites(id, "setting", "INSERT")
        h.tap("再存一次", save)
        h.see("存上了", rateRow("USD") and hasText("7.20 CNY"))

        breakWrites(id, "setting", "DELETE")
        h.tap("美元汇率", rateRow("USD"))
        h.tap("清除", tappable("清除"))
        h.see("没清掉的提示", failed("没有清除"))
        assertEquals(listOf("7200000"), rows(id, "SELECT value FROM setting WHERE `key` = 'invest.rate.USD'"))
    }

    @Test
    fun `failing market writes show a message and change nothing`() {
        val id = invest()
        h.on(id) { l -> okId(l.invest.createMarket("A股")) }
        openSettings()
        openMarkets()
        val before = dump(id)

        breakWrites(id, "invest_market", "INSERT")
        h.tap("新建市场", tappable("＋ 新建市场"))
        type("名称", "港股")
        h.tap("确定", tappable("确定"))
        h.see("没建成的提示", failed("没有保存"))
        h.tap("取消", tappable("取消"))

        breakWrites(id, "invest_market", "UPDATE")
        h.tap("改名 A股", hasContentDescription("改名 A股"))
        type("名称", "沪市")
        h.tap("确定", tappable("确定"))
        h.see("没改成的提示", failed("没有保存"))
        h.tap("取消", tappable("取消"))

        breakWrites(id, "invest_market", "DELETE")
        h.tap("删除 A股", hasContentDescription("删除 A股"))
        h.tap("删除", tappable("删除") and hasAnyAncestor(isDialog()))
        h.see("没删成的提示", failed("没有删除"))
        assertEquals(before, dump(id))
    }
}
