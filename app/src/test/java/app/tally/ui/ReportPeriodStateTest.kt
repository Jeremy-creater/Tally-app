package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.stats.Period
import app.tally.data.inMemoryDb
import app.tally.ui.home.HomeViewModel
import app.tally.ui.report.ReportTier
import app.tally.ui.report.ReportViewModel
import java.time.LocalDate
import java.time.YearMonth
import kotlin.random.Random
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 报表看哪一段时间：没选过就跟着今天走；“月”和记账页是同一个月。假时钟、假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class ReportPeriodStateTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun launch() {
        rule.setContent { TallyApp(container) }
        rule.shows(homeTab)
    }

    private fun leaveAndReturn(at: Long) {
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        now = at
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    private fun home(month: String, expense: String) {
        rule.openTab("记账")
        rule.shows(hasText(month))
        rule.shows(summaryCell("支出", expense))
    }

    // R6-04
    @Test
    fun `the month stepped on either page is the month on the other`() {
        runBlocking { UiFixture.seedFDec(db) }
        launch()
        rule.press(hasContentDescription("上一月"))
        rule.openTab("报表")
        rule.shows(hasText("2026年11月"))
        rule.shows(total("1.00"))
        rule.press(previousPeriod)
        rule.shows(hasText("2026年10月"))
        rule.shows(total("0.00"))
        home("2026年10月", "0.00")
        rule.openTab("报表")
        rule.press(nextPeriod)
        rule.press(nextPeriod)
        home("2026年12月", "5,140.49")
    }

    // R6-05
    @Test
    fun `stepping weeks and years or switching type leaves the home month alone`() {
        runBlocking { UiFixture.seedFDec(db) }
        launch()
        rule.openTab("报表")
        rule.press(tier("周"))
        repeat(6) { rule.press(previousPeriod) }
        rule.press(tier("年"))
        rule.press(previousPeriod)
        rule.press(tier("收入"))
        home("2026年12月", "5,140.49")
    }

    @Test
    fun `returning to the app after midnight moves an unpicked week on screen`() {
        now = UiFixture.at(2027, 1, 3, 23, 59)
        launch()
        rule.openTab("报表")
        rule.press(tier("周"))
        rule.shows(hasText("2026/12/28 — 2027/1/3 本周"))
        leaveAndReturn(UiFixture.at(2027, 1, 4, 0, 1))
        rule.shows(hasText("1/4 — 1/10 本周"))
    }

    private fun report() = ReportViewModel(container.stats, db, container.clock, container.zone, MonthSelection(container.clock, container.zone))

    private fun custom(start: String, end: String) = Period.Custom(LocalDate.parse(start), LocalDate.parse(end))

    // R6-06
    @Test
    fun `unpicked periods follow today across New Year and picked ones stay`() {
        now = UiFixture.at(2026, 12, 31, 23, 59)
        val vm = report()
        fun at(tier: ReportTier): Period {
            vm.setTier(tier)
            vm.refresh()
            return vm.state.value.period
        }
        assertEquals(Period.Month(YearMonth.of(2026, 12)), at(ReportTier.MONTH))
        assertEquals(Period.Year(2026), at(ReportTier.YEAR))
        assertEquals(Period.Week(LocalDate.parse("2026-12-28")), at(ReportTier.WEEK))
        assertEquals(custom("2026-12-02", "2026-12-31"), at(ReportTier.CUSTOM))

        now = UiFixture.at(2027, 1, 1, 0, 1)
        assertEquals(Period.Month(YearMonth.of(2027, 1)), at(ReportTier.MONTH))
        assertEquals(Period.Year(2027), at(ReportTier.YEAR))
        assertEquals(Period.Week(LocalDate.parse("2026-12-28")), at(ReportTier.WEEK))
        assertEquals(custom("2026-12-03", "2027-01-01"), at(ReportTier.CUSTOM))
        now = UiFixture.at(2027, 1, 4, 0, 1)
        assertEquals(Period.Week(LocalDate.parse("2027-01-04")), at(ReportTier.WEEK))

        at(ReportTier.WEEK)
        vm.previous()
        at(ReportTier.YEAR)
        vm.previous()
        at(ReportTier.CUSTOM)
        vm.setCustom(LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-03"))
        now = UiFixture.at(2028, 3, 1, 12, 0)
        assertEquals(Period.Week(LocalDate.parse("2026-12-28")), at(ReportTier.WEEK))
        assertEquals(Period.Year(2026), at(ReportTier.YEAR))
        assertEquals(custom("2026-12-01", "2026-12-03"), at(ReportTier.CUSTOM))
        vm.viewModelScope.cancel()
    }

    @Test
    fun `an invalid custom range is ignored`() {
        val vm = report()
        vm.setTier(ReportTier.CUSTOM)
        vm.setCustom(LocalDate.parse("2026-12-08"), LocalDate.parse("2026-12-01"))
        assertEquals(custom("2026-11-09", "2026-12-08"), vm.state.value.period)
        vm.setCustom(LocalDate.parse("2017-01-01"), LocalDate.parse("2027-01-01"))
        assertEquals(custom("2026-11-09", "2026-12-08"), vm.state.value.period)
        vm.viewModelScope.cancel()
    }

    /**
     * R6-07 规律：任意次换档、前后翻、换类型、换页、时间流逝的组合下，看到的时间段和模型一致；
     * 报表的月和记账页的月总是同一个。换页就是那一页重新读一次。
     */
    @Test
    fun `any sequence of taps and time passing keeps the follow or stay rule on both pages`() {
        repeat(200) { seed ->
            val random = Random(seed)
            var today = LocalDate.parse("2026-12-08")
            fun setClock() {
                now = today.atTime(10, 0).atZone(UiFixture.zone).toInstant().toEpochMilli()
            }
            setClock()
            val months = MonthSelection(container.clock, container.zone)
            val homeVm = HomeViewModel(container.stats, container.entries, db, container.clock, container.zone, months = months)
            val vm = ReportViewModel(container.stats, db, container.clock, container.zone, months)

            var pickedMonth: YearMonth? = null
            var pickedWeek: Period.Week? = null
            var pickedYear: Int? = null
            var tier = ReportTier.MONTH
            var type = EntryType.EXPENSE
            var onHome = false
            // 屏幕上显示的（上次读的时候定下的）
            var shownMonth = YearMonth.from(today)
            var shownWeek = Period.Week.of(today)
            var shownYear = today.year
            fun reread() {
                shownMonth = pickedMonth ?: YearMonth.from(today)
                shownWeek = pickedWeek ?: Period.Week.of(today)
                shownYear = pickedYear ?: today.year
            }
            fun step(delta: Long) {
                when {
                    onHome || tier == ReportTier.MONTH -> {
                        shownMonth = shownMonth.plusMonths(delta)
                        pickedMonth = shownMonth.takeIf { it != YearMonth.from(today) }
                    }
                    tier == ReportTier.WEEK -> {
                        shownWeek = Period.Week(shownWeek.start.plusWeeks(delta))
                        pickedWeek = shownWeek.takeIf { it != Period.Week.of(today) }
                    }
                    else -> {
                        shownYear += delta.toInt()
                        pickedYear = shownYear.takeIf { it != today.year }
                    }
                }
            }
            vm.refresh()
            val trace = StringBuilder()
            repeat(16) {
                when (val op = random.nextInt(7)) {
                    0 -> {
                        if (onHome) homeVm.previousMonth() else vm.previous()
                        step(-1)
                        trace.append(" prev")
                    }
                    1 -> {
                        if (onHome) homeVm.nextMonth() else vm.next()
                        step(1)
                        trace.append(" next")
                    }
                    2 -> {
                        today = today.plusDays(random.nextLong(1, 45))
                        setClock()
                        trace.append(" clock=$today")
                    }
                    3 -> {
                        if (onHome) homeVm.refresh() else vm.refresh()
                        reread()
                        trace.append(" refresh")
                    }
                    4 -> {
                        onHome = !onHome
                        if (onHome) homeVm.refresh() else vm.refresh()
                        reread()
                        trace.append(if (onHome) " home" else " report")
                    }
                    5 -> if (!onHome) {
                        tier = listOf(ReportTier.WEEK, ReportTier.MONTH, ReportTier.YEAR)[random.nextInt(3)]
                        vm.setTier(tier)
                        reread()
                        trace.append(" $tier")
                    }
                    else -> if (!onHome) {
                        type = if (type == EntryType.EXPENSE) EntryType.INCOME else EntryType.EXPENSE
                        vm.setType(type)
                        reread()
                        trace.append(" $type($op)")
                    }
                }
                val message = "seed=$seed:$trace"
                if (onHome) {
                    assertEquals(message, shownMonth, homeVm.state.value.month)
                } else {
                    val expected: Period = when (tier) {
                        ReportTier.WEEK -> shownWeek
                        ReportTier.YEAR -> Period.Year(shownYear)
                        else -> Period.Month(shownMonth)
                    }
                    assertEquals(message, expected, vm.state.value.period)
                    assertEquals(message, type, vm.state.value.type)
                    assertEquals(message, tier, vm.state.value.tier)
                }
            }
            homeVm.viewModelScope.cancel()
            vm.viewModelScope.cancel()
        }
    }
}
