package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 报表和记录列表上的几处细节。假时钟、假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class ReportDetailTest {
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

    private fun add(cents: Long, at: Long, currency: Currency = Currency.CNY, original: Long = cents, rate: Long = 1_000_000) = runBlocking {
        EntryRepository(db, clock = { now }).add(
            ValidEntry(EntryType.EXPENSE, cents, currency, original, rate, db.category("三餐").id, at, "", emptySet()),
        )
    }

    private fun openReport() {
        rule.setContent { TallyApp(container) }
        rule.openTab("报表")
    }

    private fun leaveAndReturn(at: Long) {
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        now = at
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    @Test
    fun `an open record list keeps its period over midnight and the report moves on after going back`() {
        now = UiFixture.at(2027, 1, 3, 23, 59)
        add(1000, UiFixture.at(2026, 12, 30, 12, 0))
        openReport()
        rule.press(tier("周"))
        rule.press(tappable("查看全部"))
        rule.shows(hasText("2026/12/28 — 2027/1/3 本周 · 1笔 · 合计 10.00"))

        leaveAndReturn(UiFixture.at(2027, 1, 4, 0, 1))
        // 还是原来那一周，只是不再叫“本周”
        rule.shows(hasText("2026/12/28 — 2027/1/3 · 1笔 · 合计 10.00"))
        rule.rowsAre("list-row", "-10.00")

        rule.press(hasContentDescription("返回"))
        rule.shows(hasText("1/4 — 1/10 本周"))
        rule.shows(total("0.00"))
    }

    @Test
    fun `a foreign record shows the converted and the original amount`() {
        add(142_468, UiFixture.at(2026, 12, 5, 12, 0), Currency.USD, 20_000, 7_123_400)
        openReport()
        rule.shows(hasTestTag("top-row") and hasText("-1,424.68") and hasText("美元 200.00"))
        rule.press(tappable("查看全部"))
        rule.shows(hasTestTag("list-row") and hasText("-1,424.68") and hasText("美元 200.00"))
    }

    @Test
    fun `the list header counts and sums exactly and follows a deletion`() {
        runBlocking { UiFixture.seedFDec(db) }
        openReport()
        rule.press(parentRow("餐饮"))
        rule.press(hasText("全部明细"))
        rule.shows(hasText("2026年12月 · 3笔 · 合计 74.99"))

        rule.press(hasTestTag("list-row") and hasText("-25.00"))
        rule.press(tappable("删除"))
        rule.shows(hasText("确定删除这笔记录？"))
        rule.onAllNodesWithText("删除").filterToOne(hasAnyAncestor(isDialog())).performClick()
        rule.shows(hasText("2026年12月 · 2笔 · 合计 49.99"))
    }

    @Test
    fun `a tapped bar is forgotten when the period or the type changes`() {
        runBlocking { UiFixture.seedFDec(db) }
        openReport()
        rule.press(trendBar("12月1日 55.00"))
        rule.shows(trendLabel("1日 55.00"))
        rule.press(previousPeriod)
        rule.shows(total("1.00"))
        rule.press(nextPeriod)
        rule.shows(trendLabel("15日 5,000.00"))
        assertEquals(0, rule.matches(trendLabel("1日 55.00")))

        rule.press(trendBar("12月1日 55.00"))
        rule.shows(trendLabel("1日 55.00"))
        rule.press(tier("收入"))
        rule.shows(total("12,300.01"))
        rule.press(tier("支出"))
        rule.shows(trendLabel("15日 5,000.00"))
        assertEquals(0, rule.matches(trendLabel("1日 55.00")))
    }

    @Test
    fun `the same spending as last month says 持平`() {
        add(1000, UiFixture.at(2026, 11, 1, 12, 0))
        add(1000, UiFixture.at(2026, 12, 1, 12, 0))
        openReport()
        rule.shows(total("10.00"))
        rule.shows(texts("比上月同期", "持平"))
    }
}
