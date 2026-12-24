package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.ui.home.HomeViewModel
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.YearMonth
import kotlin.random.Random

/**
 * FX-3：跨月后首页。没手动换月时，回到 App 或重新进首页显示当前月；手动选的别的月份保持。
 * 假时钟：2026-12-31 23:59 → 2027-01-01 00:01（上海时间）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class HomeMonthRolloverTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private val beforeMidnight = UiFixture.at(2026, 12, 31, 23, 59)
    private val afterMidnight = UiFixture.at(2027, 1, 1, 0, 1)
    private var now = beforeMidnight
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone)

    /** 先关界面（取消还没做完的读取），再等数据库空下来，免得关库时撞上正在进行的读取。 */
    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun add(cents: Long, at: Long) = runBlocking {
        EntryRepository(db, clock = { now }).add(
            ValidEntry(EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, db.category("三餐").id, at, "", emptySet()),
        )
    }

    private fun assertAppears(what: String, matcher: SemanticsMatcher) {
        val found = try {
            rule.waitForNode(matcher)
            true
        } catch (e: ComposeTimeoutException) {
            false
        }
        assertTrue("没有出现：$what", found)
    }

    /** 十一月 1.00、十二月 2.00、一月 3.00；打开首页（现在是十二月最后一分钟）。 */
    private fun open() {
        add(100, UiFixture.at(2026, 11, 15, 12, 0))
        add(200, UiFixture.at(2026, 12, 15, 12, 0))
        add(300, UiFixture.at(2027, 1, 1, 0, 0))
        rule.setContent { TallyApp(container) }
        assertShows("2026年12月", "2.00")
    }

    private fun assertShows(month: String, expense: String) {
        assertAppears(month, hasText(month))
        assertAppears("$month 支出 $expense", summaryCell("支出", expense))
    }

    private fun leaveAndReturn(at: Long) {
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        now = at
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    private fun tapMonth(button: String) {
        rule.onNodeWithContentDescription(button).performClick()
        rule.waitForIdle()
    }

    @Test
    fun `returning to the app after midnight on new year shows January`() {
        open()
        leaveAndReturn(afterMidnight)
        assertShows("2027年1月", "3.00")
    }

    @Test
    fun `coming back to the home page from another page shows the new month`() {
        open()
        rule.openFromSettings("记账说明")
        rule.waitForIdle()
        now = afterMidnight
        // 返回两次：记账说明 → 设置 → 记账
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForNode(selectedTab("设置"))
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        assertShows("2027年1月", "3.00")
    }

    @Test
    fun `a month the user picked stays after the month changes`() {
        open()
        tapMonth("上一月")
        assertShows("2026年11月", "1.00")
        leaveAndReturn(afterMidnight)
        assertShows("2026年11月", "1.00")
    }

    @Test
    fun `going back to the current month by hand follows the calendar again`() {
        open()
        tapMonth("上一月")
        assertShows("2026年11月", "1.00")
        tapMonth("下一月")
        assertShows("2026年12月", "2.00")
        leaveAndReturn(afterMidnight)
        assertShows("2027年1月", "3.00")
    }

    /**
     * 规律：任意次换月、刷新、时间流逝的组合下，刷新后没有选定别的月份就显示当前月，否则显示选定的月份。
     * “选定”指最后一次按箭头停在了不是当时当前月的月份上。
     */
    @Test
    fun `any sequence of month taps refreshes and time passing keeps the follow or stay rule`() {
        repeat(200) { seed ->
            val random = Random(seed)
            var current = YearMonth.of(2026, 12)
            now = beforeMidnight
            val vm = HomeViewModel(container.stats, container.entries, db, container.clock, container.zone)
            var shown = current
            var picked = false
            val trace = StringBuilder()
            repeat(12) {
                when (val op = random.nextInt(4)) {
                    0, 1 -> {
                        if (op == 0) vm.previousMonth() else vm.nextMonth()
                        shown = if (op == 0) shown.minusMonths(1) else shown.plusMonths(1)
                        picked = shown != current
                        trace.append(if (op == 0) " prev" else " next")
                    }
                    2 -> {
                        current = current.plusMonths(1)
                        now = current.atDay(1).atTime(0, 1).atZone(UiFixture.zone).toInstant().toEpochMilli()
                        trace.append(" clock=$current")
                    }
                    else -> {
                        vm.refresh()
                        if (!picked) shown = current
                        trace.append(" refresh")
                    }
                }
                assertEquals("seed=$seed:$trace", shown, vm.state.value.month)
            }
            vm.viewModelScope.cancel()
        }
    }
}
