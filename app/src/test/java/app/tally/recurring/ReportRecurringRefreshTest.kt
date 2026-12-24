package app.tally.recurring

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.data.insertRule
import app.tally.ui.openTab
import app.tally.ui.shows
import app.tally.ui.texts
import app.tally.ui.total
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** R6-13：报表开着时，后台补记的周期账马上算进去。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class ReportRecurringRefreshTest : RecurringAutomationTestBase() {
    @get:Rule
    val rule = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @After
    fun closeScreen() {
        scenario?.close()
        settle()
    }

    @Test
    fun `the report already on screen counts what was just recorded`() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.openTab("报表")
        rule.shows(total("0.00"))
        settle()
        runBlocking { db.insertRule("2026-12-08") }
        broadcast(RecurringReceiver.ACTION_ALARM)
        rule.shows(total("3,000.00"))
        rule.shows(texts("餐饮", "1笔 · 100%", "3,000.00"))
    }
}
