package app.tally.ui

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.money.Currency
import app.tally.data.SettingsRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 周期账分“即将记账 / 已暂停”、点一条出菜单（F8-7）；自动记账页的手机设置指引默认收起。假时钟 2026-12-08。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class RecordAutomationRedesignTest {
    @get:Rule
    val rule = createComposeRule()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    private fun open(page: String) {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openFromSettings(page)
    }

    private fun addRule(
        category: String,
        start: LocalDate,
        paused: Boolean,
        cents: Long = 100,
        currency: String = "CNY",
        type: String = "EXPENSE",
    ) {
        val id = runBlocking { db.category(category).id }
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO recurring_rule (type, categoryId, currency, originalCents, note, frequency, startDay, paused, createdAt) " +
                "VALUES ('$type', $id, '$currency', $cents, '', 'MONTHLY', ${start.toEpochDay()}, ${if (paused) 1 else 0}, 1)",
        )
    }

    private fun top(text: String) = rule.onNode(hasText(text, substring = true)).fetchSemanticsNode().boundsInRoot.top

    private fun count(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    @Test
    fun `rules due sooner come first and paused ones sit in their own section`() {
        addRule("话费", LocalDate.of(2027, 1, 3), paused = false)
        addRule("打车", LocalDate.of(2026, 12, 12), paused = true)
        addRule("房贷", LocalDate.of(2026, 12, 20), paused = false)
        open("周期账")
        rule.waitForNode(hasText("即将记账"))
        val order = listOf(top("即将记账"), top("房贷"), top("话费"), top("打车"))
        assertEquals(order.sorted(), order)
        assertTrue(top("话费") < rule.onNode(hasText("已暂停")).fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun `a rule shows its actions only after it is tapped`() {
        addRule("房贷", LocalDate.of(2026, 12, 20), paused = false)
        open("周期账")
        rule.waitForNode(hasText("房贷", substring = true))
        for (action in listOf("修改", "暂停", "删除")) assertEquals(action, 0, count(action))
        rule.onNode(hasText("房贷", substring = true)).performClick()
        for (action in listOf("修改", "暂停", "删除")) rule.waitForNode(tappable(action))
    }

    @Test
    fun `the monthly fixed expense sits on top with how many rules count`() {
        addRule("房贷", LocalDate.of(2026, 12, 20), paused = false, cents = 320_000)
        addRule("话费", LocalDate.of(2027, 1, 3), paused = false, cents = 6_800)
        addRule("打车", LocalDate.of(2026, 12, 12), paused = true, cents = 19_900)
        addRule("工资", LocalDate.of(2026, 12, 15), paused = false, cents = 900_000, type = "INCOME")
        open("周期账")
        rule.waitForNode(hasText("每月固定支出"))
        rule.waitForNode(hasText("3,268.00"))
        rule.waitForNode(hasText("2 条在记 · 1 条已暂停"))
        assertTrue(top("每月固定支出") < top("即将记账"))
        assertEquals(0, rule.onAllNodes(hasText("没算进来", substring = true)).fetchSemanticsNodes().size)
    }

    @Test
    fun `a rule without a rate is left out of the total and said so`() {
        addRule("房贷", LocalDate.of(2026, 12, 20), paused = false, cents = 320_000)
        addRule("话费", LocalDate.of(2027, 1, 3), paused = false, cents = 999, currency = "USD")
        open("周期账")
        rule.waitForNode(hasText("3,200.00"))
        rule.waitForNode(hasText("2 条在记"))
        rule.waitForNode(hasText("其中 1 条缺汇率或折合不到 0.01 元，没算进来"))
    }

    @Test
    fun `a foreign rule is added at the saved rate`() {
        runBlocking { SettingsRepository(db).setRate(Currency.USD, 7_123_400) }
        addRule("房贷", LocalDate.of(2026, 12, 20), paused = false, cents = 320_000)
        addRule("话费", LocalDate.of(2027, 1, 3), paused = false, cents = 1_000, currency = "USD")
        open("周期账")
        rule.waitForNode(hasText("3,271.23"))
        assertEquals(0, rule.onAllNodes(hasText("没算进来", substring = true)).fetchSemanticsNodes().size)
    }

    @Test
    fun `with every expense rule paused the card shows zero`() {
        addRule("打车", LocalDate.of(2026, 12, 12), paused = true, cents = 19_900)
        open("周期账")
        rule.waitForNode(hasText("0.00"))
        rule.waitForNode(hasText("0 条在记 · 1 条已暂停"))
    }

    @Test
    fun `income rules alone show no fixed expense card`() {
        addRule("工资", LocalDate.of(2026, 12, 15), paused = false, type = "INCOME")
        open("周期账")
        rule.waitForNode(hasText("即将记账"))
        assertEquals(0, count("每月固定支出"))
    }

    @Test
    fun `the phone guide opens only when asked`() {
        open("自动记账")
        rule.waitForNode(tappable("手机设置指引"))
        assertEquals(0, rule.onAllNodes(hasText("自启动", substring = true)).fetchSemanticsNodes().size)
        rule.onNode(tappable("手机设置指引")).performScrollTo().performClick()
        rule.waitForNode(hasText("2. 允许自启动"))
    }
}
