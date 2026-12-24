package app.tally.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.scan.ScanDefaults
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.data.meta.LedgerCreateResult
import app.tally.ui.invest.FakePages
import app.tally.ui.invest.FakeScan
import app.tally.ui.invest.INVEST_PORTFOLIO_DETAIL_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_EDITOR_TAG
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import app.tally.ui.invest.InvestScanViewModel
import app.tally.ui.invest.ScanPhase
import app.tally.ui.invest.awaitMain
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** F20-23：组合新建、编辑页里的“默认手续费”“默认时间”（U1～U11）。真库、真页面，全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2000dp")
class InvestPortfolioDefaultsTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)
    private var ledger = 0L

    @Before
    fun setUp() {
        h.setUp()
        ledger = runBlocking {
            (h.hub.create(LedgerType.INVESTMENT, "投资", baseCurrency = "CNY") as LedgerCreateResult.Created).id
        }
        h.switchTo(ledger)
    }

    @After
    fun tearDown() = h.tearDown()

    private val settings = hasTestTag(INVEST_SETTINGS_TAG)
    private val editor = hasTestTag(INVEST_PORTFOLIO_EDITOR_TAG)
    private val save = tappable("保存")
    private val usual = ScanDefaults(37, LocalTime.of(9, 45))

    private fun portfolio(name: String, defaults: ScanDefaults? = null): Long = h.on(ledger) { l ->
        okId(l.invest.createPortfolio(name, InvestCurrency.CNY, 30)).also { id ->
            if (defaults != null) l.invest.setScanDefaults(id, defaults)
        }
    }

    private fun sql(query: String): List<String> = h.on(ledger) { l -> l.db.rawRows(query) }
    private fun exec(statement: String) = h.on(ledger) { l -> l.db.openHelper.writableDatabase.execSQL(statement) }

    private fun keys(): List<String> = sql("SELECT `key`, value FROM setting WHERE `key` LIKE 'invest.pf%' ORDER BY `key`")
    private fun names(): List<String> = sql("SELECT name FROM invest_portfolio ORDER BY id")
    private fun stored(id: Long, fee: String, time: String) = listOf("invest.pfFee.$id|$fee", "invest.pfTime.$id|$time")

    private fun openSettings() {
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("设置", bottomTab("设置"))
        h.see("设置页", settings)
    }

    private fun row(name: String): SemanticsMatcher = hasText(name) and hasClickAction() and hasAnyAncestor(settings)

    private val feeField: SemanticsMatcher = hasSetTextAction() and hasText("默认手续费", substring = true)
    private val timeRow: SemanticsMatcher = hasText("默认时间", substring = true) and hasClickAction()

    private fun open(name: String) {
        h.tap("打开 $name", row(name))
        h.see("修改组合页", hasText("修改组合"))
    }

    private fun newForm() {
        h.tap("新建组合", tappable("＋ 新建组合"))
        h.see("新建组合页", hasText("新建组合"))
    }

    private fun scrollClick(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun type(label: String, text: String) {
        val field = hasSetTextAction() and hasText(label, substring = true)
        h.see("输入框 $label", field)
        rule.onNode(field).performScrollTo().performTextClearance()
        rule.onNode(field).performTextInput(text)
        rule.waitForIdle()
    }

    private fun feeText(): String {
        h.see("默认手续费输入框", feeField)
        return rule.onNode(feeField).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    }

    private fun seeFee(text: String) = assertEquals("默认手续费输入框里的字", text, feeText())
    private fun seeTime(text: String) = h.see("默认时间 $text", timeRow and hasText(text, substring = true))

    private fun seeUnfilled() {
        seeFee("")
        h.see("手续费未填", feeField and hasText("未填", substring = true))
        seeTime("未填")
    }

    private fun submit() {
        h.tap("保存", save)
        h.until("编辑页关掉") { h.count(editor) == 0 }
    }

    private fun backArrow() {
        h.tap("返回箭头", hasContentDescription("返回") and hasClickAction())
        h.until("编辑页关掉") { h.count(editor) == 0 }
    }

    private fun systemBack() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        h.until("编辑页关掉") { h.count(editor) == 0 }
    }

    private fun openPicker() = scrollClick("默认时间", timeRow)

    private fun dialOn(hour: Int, minute: Int) {
        h.tap("$hour 点", hasContentDescription("$hour hours") and hasClickAction())
        h.tap("切到分钟", hasContentDescription("Select minutes", substring = true))
        h.tap("$minute 分", hasContentDescription("$minute minutes") and hasClickAction())
    }

    private fun confirm() = h.tap("确定", tappable("确定"))

    @Test
    fun `U1 both forms show the two items as unfilled with the explanation`() {
        portfolio("旧组合")
        openSettings()
        newForm()
        h.see("说明", hasText("只在图上没写时用", substring = true))
        seeUnfilled()
        assertEquals("区块标题不提 ETF", 0, h.count(hasText("ETF", substring = true)))
        backArrow()

        open("旧组合")
        h.see("说明", hasText("只在图上没写时用", substring = true))
        seeUnfilled()
    }

    @Test
    fun `U2 a new portfolio keeps its defaults and zero is not unfilled`() {
        openSettings()
        newForm()
        type("名字", "个股组合")
        type("默认手续费", "0.37")
        openPicker()
        confirm()
        seeTime("12:00")
        submit()

        h.see("列表里的新组合", row("个股组合"))
        val id = sql("SELECT id FROM invest_portfolio").single().toLong()
        assertEquals(stored(id, "37", "12:00"), keys())
        open("个股组合")
        seeFee("0.37")
        seeTime("12:00")

        type("默认手续费", "0")
        submit()
        assertEquals(stored(id, "0", "12:00"), keys())
        open("个股组合")
        seeFee("0.00")
        assertEquals(0, h.count(feeField and hasText("未填", substring = true)))
    }

    @Test
    fun `U3 renaming from either entrance keeps the defaults`() {
        val id = portfolio("个股组合", usual)
        openSettings()
        open("个股组合")
        seeFee("0.37")
        seeTime("09:45")
        type("名字", "甲")
        submit()
        h.until("改名") { names() == listOf("甲") }
        assertEquals(stored(id, "37", "09:45"), keys())

        h.tap("总览", bottomTab("总览"))
        val card = hasText("甲") and hasText("目标", substring = true) and hasClickAction()
        scrollClick("总览上的组合", card)
        h.see("组合详情", hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG))
        h.tap("编辑组合", hasContentDescription("编辑组合"))
        h.see("修改组合页", hasText("修改组合"))
        seeFee("0.37")
        seeTime("09:45")
        type("名字", "乙")
        submit()
        h.until("改名") { names() == listOf("乙") }
        assertEquals(stored(id, "37", "09:45"), keys())
    }

    @Test
    fun `U4 clearing both removes them, clearing without saving does not`() {
        val id = portfolio("个股组合", usual)
        openSettings()
        open("个股组合")
        type("默认手续费", "")
        scrollClick("清除", tappable("清除"))
        seeUnfilled()
        backArrow()
        assertEquals(stored(id, "37", "09:45"), keys())

        open("个股组合")
        type("默认手续费", "")
        scrollClick("清除", tappable("清除"))
        submit()
        assertEquals(emptyList<String>(), keys())
        open("个股组合")
        seeUnfilled()
    }

    @Test
    fun `U5 a bad fee is explained and nothing is saved`() {
        val id = portfolio("个股组合", usual)
        openSettings()
        open("个股组合")
        type("名字", "新名")
        for ((text, message) in listOf(
            "-1" to "手续费不能是负数",
            "0.001" to "手续费最多 2 位小数",
            "abc" to "手续费要填数字",
            "100000000000.01" to "手续费太大",
        )) {
            type("默认手续费", text)
            h.tap("保存", save)
            h.see(message, hasText(message))
            assertEquals("表单不关", 1, h.count(editor))
            seeFee(text)
            assertEquals(listOf("个股组合"), names())
            assertEquals(stored(id, "37", "09:45"), keys())
        }
    }

    @Test
    fun `U6 leaving or cancelling writes nothing`() {
        val id = portfolio("个股组合", usual)
        openSettings()
        for (leave in listOf(::backArrow, ::systemBack)) {
            open("个股组合")
            seeFee("0.37")
            seeTime("09:45")
            type("默认手续费", "0.52")
            openPicker()
            dialOn(14, 35)
            confirm()
            seeTime("14:35")
            leave()
            assertEquals(stored(id, "37", "09:45"), keys())
        }
        open("个股组合")
        seeFee("0.37")
        openPicker()
        dialOn(14, 35)
        h.tap("取消", tappable("取消"))
        seeTime("09:45")
    }

    @Test
    fun `U7 a failed write keeps the form and can be retried`() {
        val id = portfolio("个股组合", usual)
        openSettings()
        open("个股组合")
        type("名字", "新名")
        type("默认手续费", "0.52")
        exec("CREATE TRIGGER no_ins BEFORE INSERT ON setting BEGIN SELECT RAISE(ABORT, 'no'); END")
        h.tap("保存", save)
        h.see("没存上的提示", hasText("没有保存，请返回后再试"))
        seeFee("0.52")
        assertEquals(listOf("个股组合"), names())
        assertEquals(stored(id, "37", "09:45"), keys())

        exec("DROP TRIGGER no_ins")
        submit()
        assertEquals(listOf("新名"), names())
        assertEquals(stored(id, "52", "09:45"), keys())
    }

    @Test
    fun `U8 another portfolio and a new one do not inherit the values`() {
        portfolio("甲组合", usual)
        portfolio("乙组合")
        openSettings()
        open("甲组合")
        seeFee("0.37")
        backArrow()
        open("乙组合")
        seeUnfilled()
        backArrow()
        open("甲组合")
        seeFee("0.37")
        backArrow()
        newForm()
        seeUnfilled()
    }

    @Test
    fun `U9 a fee typed in the form is used by recognition`() {
        val p = portfolio("个股组合")
        val security = h.on(ledger) { l -> okId(l.invest.createSecurity(p, "示例股票", "600001")) }
        openSettings()
        open("个股组合")
        type("默认手续费", "0.37")
        submit()

        val scan = FakeScan(FakePages.fills(FakePages.buyEtf.copy(name = "示例股票600001")))
        val zone = ZoneId.of("Asia/Shanghai")
        val vm = h.on(ledger) { l -> InvestScanViewModel(l.invest, { UiFixture.at(2026, 12, 11, 10, 0) }, zone, scan.engine) }
        vm.start(1, scan.images)
        awaitMain("recognised") { vm.state.value.phase == ScanPhase.REVIEW }
        assertEquals("0.37", vm.state.value.rows.single().result.fee)
        vm.save()
        awaitMain("saved") { vm.state.value.phase == ScanPhase.DONE }
        assertEquals(listOf("$security|37"), sql("SELECT securityId, fee FROM invest_trade"))
    }

    @Test
    fun `U10 the time picker starts from the value in the form`() {
        val id = portfolio("个股组合", ScanDefaults(null, LocalTime.of(9, 45)))
        openSettings()
        open("个股组合")
        openPicker()
        confirm()
        submit()
        assertEquals(listOf("invest.pfTime.$id|09:45"), keys())

        open("个股组合")
        openPicker()
        dialOn(14, 35)
        confirm()
        submit()
        assertEquals(listOf("invest.pfTime.$id|14:35"), keys())
        open("个股组合")
        seeTime("14:35")
    }

    @Test
    fun `U11 reopening shows what was just saved and a rename keeps it`() {
        val full = portfolio("甲组合", usual)
        val empty = portfolio("乙组合")
        openSettings()
        for ((name, id) in listOf("甲组合" to full, "乙组合" to empty)) {
            open(name)
            type("默认手续费", "0.52")
            openPicker()
            dialOn(14, 35)
            confirm()
            submit()
            assertEquals(stored(id, "52", "14:35"), keys().filter { it.substringBefore('|').endsWith(".$id") })

            open(name)
            seeFee("0.52")
            seeTime("14:35")
            type("名字", "新$name")
            submit()
            h.see("改名后的行", row("新$name"))
            assertEquals(stored(id, "52", "14:35"), keys().filter { it.substringBefore('|').endsWith(".$id") })
        }
    }

    /** 只让这两项读不出来（别的设置照常读），模拟读默认值失败。 */
    private fun breakDefaults() {
        exec("ALTER TABLE setting RENAME TO setting_away")
        exec(
            "CREATE VIEW setting AS SELECT `key`, CASE WHEN `key` LIKE 'invest.pf%' " +
                "THEN abs(-9223372036854775807 - 1) ELSE value END AS value FROM setting_away",
        )
    }

    private fun mendDefaults() {
        exec("DROP VIEW setting")
        exec("ALTER TABLE setting_away RENAME TO setting")
    }

    @Test
    fun `U12 an editor that cannot be opened says so from either entrance and the message goes away`() {
        portfolio("个股组合", usual)
        openSettings()
        val failed = hasText("没能打开这个组合", substring = true)

        breakDefaults()
        h.tap("打开", row("个股组合"))
        h.see("设置页里说明没打开", failed)
        mendDefaults()
        open("个股组合")
        backArrow()
        assertEquals("打开成功后提示要清掉", 0, h.count(failed))

        h.tap("总览", bottomTab("总览"))
        scrollClick("总览上的组合", hasText("个股组合") and hasText("目标", substring = true) and hasClickAction())
        h.see("组合详情", hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG))
        breakDefaults()
        h.tap("编辑组合", hasContentDescription("编辑组合"))
        h.see("✎ 进来也说明没打开", failed)
        mendDefaults()
        h.tap("返回箭头", hasContentDescription("返回") and hasClickAction())
        h.see("回到组合详情", hasTestTag(INVEST_PORTFOLIO_DETAIL_TAG))
    }
}
