package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.ui.report.CustomRangeDialog
import app.tally.ui.settings.WIPE_INPUT_TAG
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** F3-2、F3-9～F3-13、F9-1：报表页。假时钟 2026-12-08 10:00，F-DEC 假数据。屏幕调高，整页都排出来。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class ReportUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private var now = UiFixture.now
    private var zone: ZoneId = UiFixture.zone

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun add(cat: String, cents: Long, at: Long, type: EntryType = EntryType.EXPENSE) = runBlocking {
        EntryRepository(db, clock = { now }).add(
            ValidEntry(type, cents, Currency.CNY, cents, 1_000_000, db.category(cat).id, at, "", emptySet()),
        )
    }

    private fun count(): Int = runBlocking { db.entryDao().count() }

    private fun launch() {
        rule.setContent { TallyApp(AppContainer(db, clock = { now }, zone = zone)) }
        rule.shows(homeTab)
    }

    private fun openReport(seed: Boolean = true) {
        if (seed) runBlocking { UiFixture.seedFDec(db) }
        launch()
        rule.openTab("报表")
    }

    private fun back() {
        rule.press(hasContentDescription("返回"))
    }

    private fun gone(m: SemanticsMatcher) {
        rule.waitForIdle()
        assertEquals("不该出现：${m.description}", 0, rule.matches(m))
    }

    // --- 默认和汇总卡 ---

    @Test
    fun `the report opens on 月 and 支出 with 按标签 and no separate year page`() {
        openReport()
        rule.shows(total("5,140.49"))
        rule.selected(tier("月"))
        rule.selected(tier("支出"))
        rule.shows(hasText("2026年12月"))
        rule.shows(hasText("12月支出"))
        rule.shows(tappable("按标签"))
        for (name in listOf("周", "月", "年", "自定义")) rule.shows(tier(name))
        gone(hasText("年度"))
    }

    // G1
    @Test
    fun `December seen on the 8th shows total, daily average, a dash and the balance`() {
        openReport()
        rule.shows(total("5,140.49"))
        rule.shows(texts("日均支出", "12.56"))
        rule.shows(texts("比上月同期", "—"))
        rule.shows(texts("收支结余", "+7,159.52"))
    }

    // G1
    @Test
    fun `a finished month compares whole months and says it went up`() {
        now = UiFixture.at(2027, 1, 5, 10, 0)
        openReport()
        rule.shows(hasText("2027年1月"))
        rule.press(previousPeriod)
        rule.shows(total("5,140.49"))
        rule.shows(texts("日均支出", "165.82"))
        rule.shows(texts("比上月", "↑ 5,139.49"))
        rule.shows(hasContentDescription("比上期多 5,139.49"))
    }

    // G1
    @Test
    fun `this week compares the same two days of last week and says it went down`() {
        openReport()
        rule.press(tier("周"))
        rule.shows(hasText("12/7 — 12/13 本周"))
        rule.shows(hasText("本周支出"))
        rule.shows(total("0.00"))
        rule.shows(texts("比上周同期", "↓ 56.00"))
        rule.shows(hasContentDescription("比上期少 56.00"))
        rule.shows(texts("收支结余", "+12,000.00"))
    }

    // G1
    @Test
    fun `income view keeps the balance and the year view averages by month`() {
        openReport()
        rule.press(tier("收入"))
        rule.shows(total("12,300.01"))
        rule.shows(hasText("12月收入"))
        rule.shows(texts("日均收入", "0.00"))
        rule.shows(texts("收支结余", "+7,159.52"))

        rule.press(tier("支出"))
        rule.press(tier("年"))
        rule.shows(hasText("全年支出"))
        rule.shows(texts("月均支出", "8.46"))
        rule.shows(texts("比上年同期", "—"))
    }

    @Test
    fun `the balance is negative, or zero without a sign`() {
        openReport()
        rule.press(previousPeriod)
        rule.shows(texts("收支结余", "-1.00"))
        rule.press(previousPeriod)
        rule.shows(hasText("2026年10月"))
        rule.shows(texts("收支结余", "0.00"))
    }

    // G1
    @Test
    fun `parent rows carry count, percent and amount and expand to their subcategories`() {
        openReport()
        rule.shows(texts("居住", "1笔 · 97%", "5,000.00"))
        rule.shows(texts("餐饮", "3笔 · 1%", "74.99"))
        rule.shows(hasText("支出合计"))
        gone(hasText("全部明细"))
        rule.press(parentRow("居住"))
        rule.shows(texts("房贷", "1笔 · 100%", "5,000.00"))
        rule.shows(hasText("全部明细"))
        rule.press(parentRow("居住"))
        gone(hasText("全部明细"))
    }

    // G2
    @Test
    fun `a foreign entry ranks by its converted amount`() {
        runBlocking {
            UiFixture.seedFDec(db)
            EntryRepository(db, clock = { now }).add(
                ValidEntry(
                    EntryType.EXPENSE, 142_468, Currency.USD, 20_000, 7_123_400, db.category("三餐").id,
                    UiFixture.at(2026, 12, 5, 12, 0), "", emptySet(),
                ),
            )
        }
        openReport(seed = false)
        rule.shows(total("6,565.17"))
        rule.rowsAre("top-row", "-5,000.00", "-1,424.68", "-40.00", "-30.00", "-25.50", "-25.00", "-19.99")

        rule.press(tappable("查看全部"))
        rule.rowsAre("list-row", "-5,000.00", "-1,424.68", "-40.00", "-30.00", "-25.50", "-25.00", "-19.99")
        back()
        rule.press(parentRow("餐饮"))
        rule.press(texts("三餐", "2笔 · 97%"))
        rule.rowsAre("list-row", "-1,424.68", "-30.00")
    }

    @Test
    fun `at most ten records are listed under 单笔最高`() {
        for (i in 1..12) add("三餐", i * 100L, UiFixture.at(2026, 12, 2, 8, i))
        openReport(seed = false)
        rule.shows(hasText("单笔最高"))
        rule.rowsAre(
            "top-row",
            "-12.00", "-11.00", "-10.00", "-9.00", "-8.00", "-7.00", "-6.00", "-5.00", "-4.00", "-3.00",
        )
    }

    // G3
    @Test
    fun `the highest bar is labelled and tapping another shows its date and amount`() {
        openReport()
        rule.shows(hasText("每日支出"))
        rule.shows(trendLabel("15日 5,000.00"))
        assertEquals(31, rule.matches(hasTestTag("trend-bar")))
        rule.press(trendBar("12月1日 55.00"))
        rule.shows(trendLabel("1日 55.00"))
        rule.press(trendBar("12月20日 40.00"))
        rule.shows(trendLabel("20日 40.00"))
        rule.press(trendBar("12月2日 0.00"))
        rule.shows(trendLabel("2日 0.00"))
        assertEquals(1, rule.matches(hasTestTag("trend-label")))
    }

    // G3
    @Test
    fun `the six period bars run oldest to newest with whole yuan`() {
        openReport()
        rule.shows(hasText("近 6 个月支出"))
        rule.shows(hasContentDescription("2026年12月 5,140"))
        val bars = rule.onAllNodes(hasTestTag("history-bar")).fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.left }
            .map { it.config[SemanticsProperties.ContentDescription].single() }
        assertEquals(
            listOf("2026年7月 0", "2026年8月 0", "2026年9月 0", "2026年10月 0", "2026年11月 1", "2026年12月 5,140"),
            bars,
        )
    }

    // --- 年（原年度页的内容搬到这里） ---

    @Test
    fun `the year tier shows the year's totals and monthly bars and switches years`() {
        openReport()
        rule.press(tier("年"))
        rule.shows(hasText("2026年"))
        rule.shows(total("5,141.49"))
        rule.shows(texts("收支结余", "+7,158.52"))
        rule.shows(hasText("每月支出"))
        assertEquals(12, rule.matches(hasTestTag("trend-bar")))
        for (m in 1..10) rule.shows(trendBar("${m}月 0.00"))
        rule.shows(trendBar("11月 1.00"))
        rule.shows(trendBar("12月 5,140.49"))
        rule.press(tier("收入"))
        rule.shows(total("12,300.01"))
        rule.shows(trendBar("12月 12,300.01"))
        rule.press(tier("支出"))

        rule.press(nextPeriod)
        rule.shows(hasText("2027年"))
        rule.shows(total("7.77"))
        rule.shows(texts("收支结余", "-7.77"))
        rule.shows(trendBar("1月 7.77"))
        rule.shows(trendBar("12月 0.00"))

        rule.press(previousPeriod)
        rule.press(previousPeriod)
        rule.shows(hasText("2025年"))
        rule.shows(total("0.00"))
        rule.shows(hasText("这一年还没有支出"))
    }

    // --- 空 ---

    // R6-15
    @Test
    fun `a period without records says so and draws no donut or ranking`() {
        openReport()
        rule.shows(total("5,140.49"))
        rule.press(previousPeriod)
        rule.press(previousPeriod)
        rule.shows(hasText("2026年10月"))
        rule.shows(total("0.00"))
        rule.shows(hasText("这个月还没有支出"))
        gone(hasTestTag("donut"))
        gone(hasTestTag("top-row"))
        gone(hasText("单笔最高"))
        gone(hasText("分类构成"))
        gone(hasText("居住"))
    }

    // --- 点进去看记录 ---

    // R6-08
    @Test
    fun `a subcategory, 未细分 and 全部明细 open exactly their records`() {
        openReport()
        rule.press(parentRow("餐饮"))
        rule.press(texts("三餐", "30.00"))
        rule.rowsAre("list-row", "-30.00")
        back()
        rule.press(texts("未细分", "25.00"))
        rule.rowsAre("list-row", "-25.00")
        back()
        rule.press(hasText("全部明细"))
        rule.rowsAre("list-row", "-30.00", "-25.00", "-19.99")
        back()
        rule.selected(selectedTab("报表"))
        rule.shows(hasText("全部明细"))
    }

    // R6-09
    @Test
    fun `a parent with only 未细分 opens its records, a parent with a named child expands`() {
        openReport()
        rule.press(parentRow("交通"))
        rule.shows(texts("打车", "1笔 · 100%"))
        rule.shows(hasText("全部明细"))
        gone(hasTestTag("list-row"))

        rule.press(tier("收入"))
        rule.press(parentRow("工资"))
        rule.rowsAre("list-row", "+12,000.00")
    }

    // R6-10, R6-11
    @Test
    fun `drill down follows the shown week and back keeps the page as it was`() {
        openReport()
        rule.press(tier("周"))
        rule.press(previousPeriod)
        rule.shows(hasText("11/30 — 12/6"))
        rule.press(tappable("查看全部"))
        rule.rowsAre("list-row", "-30.00", "-25.50", "-25.00", "-19.99", "-1.00")
        back()
        rule.press(parentRow("餐饮"))
        rule.press(hasText("全部明细"))
        rule.rowsAre("list-row", "-30.00", "-25.00", "-19.99")
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.shows(selectedTab("报表"))
        rule.selected(tier("周"))
        rule.selected(tier("支出"))
        rule.shows(hasText("11/30 — 12/6"))
        rule.shows(hasText("全部明细"))

        rule.press(tier("收入"))
        rule.shows(hasText("这一周还没有收入"))
        rule.press(nextPeriod)
        rule.press(tappable("查看全部"))
        rule.rowsAre("list-row", "+12,000.00")
        back()
        rule.selected(tier("收入"))
        rule.shows(hasText("12/7 — 12/13 本周"))
    }

    private fun openRow(amount: String) {
        rule.press(hasTestTag("list-row") and hasText(amount))
        rule.shows(tappable("保存"))
    }

    private fun deleteOpened() {
        rule.press(tappable("删除"))
        rule.shows(hasText("确定删除这笔记录？"))
        rule.onAllNodesWithText("删除").filterToOne(hasAnyAncestor(isDialog())).performClick()
        rule.waitForIdle()
    }

    // R6-12
    @Test
    fun `editing and deleting from a list returns to the refreshed list`() {
        openReport()
        rule.press(parentRow("餐饮"))
        rule.press(hasText("全部明细"))
        rule.rowsAre("list-row", "-30.00", "-25.00", "-19.99")

        openRow("-30.00")
        repeat(6) { rule.press(hasContentDescription("退格") and hasClickAction()) }
        rule.press(tappable("4"))
        rule.press(tappable("5"))
        rule.press(tappable("保存"))
        rule.rowsAre("list-row", "-45.00", "-25.00", "-19.99")

        openRow("-25.00")
        deleteOpened()
        rule.rowsAre("list-row", "-45.00", "-19.99")

        openRow("-19.99")
        deleteOpened()
        rule.rowsAre("list-row", "-45.00")

        openRow("-45.00")
        rule.press(tappable("交通"))
        rule.press(tappable("保存"))
        rule.shows(hasText("没有记录了"))
        gone(hasTestTag("list-row"))

        back()
        // 删掉 25.00 和 19.99，30.00 改成 45.00
        rule.shows(total("5,110.50"))
        rule.shows(texts("交通", "2笔 · 1%", "70.50"))
    }

    @Test
    fun `a record under 单笔最高 opens for editing and returns to the report`() {
        openReport()
        rule.press(hasTestTag("top-row") and hasText("-40.00"))
        rule.shows(tappable("删除"))
        deleteOpened()
        rule.shows(selectedTab("报表"))
        rule.shows(total("5,100.49"))
    }

    // G6
    @Test
    fun `records added, deleted and wiped elsewhere show up on returning`() {
        openReport()
        rule.shows(total("5,140.49"))
        rule.press(plusButton)
        rule.press(tappable("1"))
        rule.press(tappable("0"))
        rule.press(tappable("餐饮"))
        rule.press(tappable("保存"))
        rule.shows(selectedTab("报表"))
        rule.shows(total("5,150.49"))
        rule.shows(trendBar("12月8日 10.00"))
        rule.rowsAre("top-row", "-5,000.00", "-40.00", "-30.00", "-25.50", "-25.00", "-19.99", "-10.00")

        rule.openTab("记账")
        rule.press(hasText("餐饮") and hasText("-10.00") and hasClickAction())
        deleteOpened()
        rule.shows(homeTab)
        rule.openTab("报表")
        rule.shows(total("5,140.49"))
        rule.shows(trendBar("12月8日 0.00"))
        rule.rowsAre("top-row", "-5,000.00", "-40.00", "-30.00", "-25.50", "-25.00", "-19.99")

        rule.openTab("设置")
        rule.shows(tappable("清空全部记录"))
        rule.onNode(tappable("清空全部记录")).performScrollTo().performClick()
        rule.press(tappable("继续"))
        rule.shows(hasTestTag(WIPE_INPUT_TAG))
        rule.onNode(hasTestTag(WIPE_INPUT_TAG)).performTextInput("清空")
        rule.press(tappable("清空") and !hasSetTextAction())
        rule.waitUntil(5_000) { count() == 0 }
        rule.openTab("报表")
        rule.shows(hasText("这个月还没有支出"))
        rule.shows(total("0.00"))
        gone(hasTestTag("top-row"))
    }

    // --- 自定义 ---

    /** 系统日期框里的一天（电脑上的测试环境是英文的）。 */
    private fun pickerDay(text: String) =
        (hasText(text, substring = true) or hasContentDescription(text, substring = true)) and hasClickAction()

    private fun pickDecemberFirstToThird() {
        rule.press(tier("自定义"))
        rule.shows(hasText("11/9 — 12/8"))
        rule.shows(hasText("这 30 天支出"))
        rule.press(hasText("11/9 — 12/8") and hasClickAction())
        rule.press(tappable("开始 2026年11月9日"))
        rule.press(hasContentDescription("next month", substring = true) and hasClickAction())
        rule.press(pickerDay("December 1, 2026"))
        rule.press(tappable("确定"))
        rule.press(tappable("结束 2026年12月8日"))
        rule.press(pickerDay("December 3, 2026"))
        rule.press(tappable("确定"))
        rule.press(tappable("确定"))
    }

    private fun checkPickedRange() {
        fun local(d: Int, h: Int) = LocalDateTime.of(2026, 12, d, h, 0).atZone(zone).toInstant().toEpochMilli()
        now = local(8, 10)
        add("三餐", 3000, local(1, 0))
        add("餐饮", 2500, local(1, 23))
        add("打车", 2550, local(3, 0))
        add("买菜做饭", 1999, local(3, 23))
        add("日用品", 100, local(4, 0))
        add("日用品", 200, LocalDateTime.of(2026, 11, 30, 23, 0).atZone(zone).toInstant().toEpochMilli())
        openReport(seed = false)
        pickDecemberFirstToThird()
        rule.shows(hasText("12/1 — 12/3"))
        rule.shows(hasText("这 3 天支出"))
        rule.shows(total("100.49"))
        rule.shows(texts("记账笔数", "4"))
        rule.shows(texts("日均支出", "33.50"))
        gone(hasText("比上", substring = true))
        gone(hasText("近 6", substring = true))
    }

    // G4
    @Test
    fun `a range picked in the dialog covers both end days`() = checkPickedRange()

    // G4
    @Test
    fun `the picked days do not shift in a western time zone`() {
        zone = ZoneId.of("America/New_York")
        checkPickedRange()
    }

    // R6-16
    @Test
    fun `an end before the start cannot be confirmed and the period stays`() {
        openReport()
        rule.press(tier("自定义"))
        rule.press(hasText("11/9 — 12/8") and hasClickAction())
        rule.press(tappable("结束 2026年12月8日"))
        rule.press(hasContentDescription("previous month", substring = true) and hasClickAction())
        rule.press(pickerDay("November 3, 2026"))
        rule.press(tappable("确定"))
        rule.shows(hasText("开始日期不能晚于结束日期"))
        rule.onNode(tappable("确定")).assertIsNotEnabled()
        rule.press(tappable("取消"))
        rule.shows(hasText("11/9 — 12/8"))
    }
}

/** R6-16：自定义时间段最长 120 个月。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class CustomRangeDialogTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val confirmed = mutableListOf<Pair<LocalDate, LocalDate>>()

    private fun open(start: String, end: String) {
        rule.setContent {
            CustomRangeDialog(LocalDate.parse(start), LocalDate.parse(end), { a, b -> confirmed += a to b }, {})
        }
    }

    @Test
    fun `more than 120 months cannot be confirmed`() {
        open("2017-01-01", "2027-01-01")
        rule.shows(hasText("最长 120 个月"))
        rule.onNode(tappable("确定")).assertIsNotEnabled()
        assertEquals(emptyList<Pair<LocalDate, LocalDate>>(), confirmed)
    }

    @Test
    fun `exactly 120 months is accepted`() {
        open("2017-01-01", "2026-12-31")
        rule.shows(tappable("确定"))
        rule.onNode(tappable("确定")).assertIsEnabled()
        rule.press(tappable("确定"))
        assertEquals(listOf(LocalDate.parse("2017-01-01") to LocalDate.parse("2026-12-31")), confirmed)
    }
}
