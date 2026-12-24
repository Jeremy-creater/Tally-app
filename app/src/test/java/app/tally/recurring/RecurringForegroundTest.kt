package app.tally.recurring

import app.tally.ui.homeTab
import android.app.Activity
import android.app.NotificationManager
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.money.Currency
import app.tally.data.entryDays
import app.tally.data.insertRule
import app.tally.ui.summaryCell
import app.tally.ui.tappable
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** M28-05、M28-07：每次回到前台补记（锁着也做），首页跟着更新；点通知进来先过锁。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class RecurringForegroundTest : RecurringAutomationTestBase() {
    @get:Rule
    val rule = createEmptyComposeRule()

    private var scenario: ActivityScenario<out Activity>? = null

    private val lockTitle = hasText("输入密码")
    private val home = homeTab
    private val total = summaryCell("支出", "3,000.00")

    /** 在关库（父类的 @After）之前关掉界面。 */
    @After
    fun closeScreen() {
        scenario?.close()
        settle()
    }

    private fun ComposeTestRule.waitFor(matcher: SemanticsMatcher) =
        waitUntil(5_000) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun launch() = ActivityScenario.launch(MainActivity::class.java).also { scenario = it }

    private fun days() = runBlocking { db.entryDays() }

    private fun lockWithPin() = runBlocking { container.lockSettings.setPin("123456") }

    private fun enterPin() {
        for (ch in "123456") rule.onNode(tappable(ch.toString())).performClick()
    }

    @Test
    fun `opening a locked app records what is due before unlocking`() {
        lockWithPin()
        runBlocking { db.insertRule("2026-12-08") }
        launch()
        rule.waitFor(lockTitle)
        settle()

        assertEquals(listOf("2026-12-08"), days())
        assertEquals(listOf(nineOn("2027-01-08")), alarms())
        rule.onNode(home).assertDoesNotExist()

        enterPin()
        rule.waitFor(total)
    }

    @Test
    fun `every return to the foreground catches up, once per period`() {
        val s = launch()
        rule.waitFor(home)
        settle()
        assertEquals(emptyList<String>(), days())

        runBlocking { db.insertRule("2026-12-08") }
        repeat(3) {
            s.moveToState(Lifecycle.State.CREATED)
            s.moveToState(Lifecycle.State.RESUMED)
            settle()
        }
        assertEquals(listOf("2026-12-08"), days())
        rule.waitFor(total)
    }

    @Test
    fun `the home page already on screen shows what was just recorded`() {
        launch()
        rule.waitFor(summaryCell("支出", "0.00"))
        settle()
        runBlocking { db.insertRule("2026-12-08") }
        broadcast(RecurringReceiver.ACTION_ALARM)
        rule.waitFor(total)
    }

    @Test
    fun `opening the app does not ask for permission or announce a missing rate`() {
        shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        runBlocking { db.insertRule("2026-12-08", currency = Currency.USD) }
        val s = launch()
        rule.waitFor(home)
        settle()
        s.onActivity { assertNull(shadowOf(it as Activity).lastRequestedPermission) }
        assertEquals(listOf(nineOn("2026-12-09")), alarms())

        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        s.moveToState(Lifecycle.State.CREATED)
        s.moveToState(Lifecycle.State.RESUMED)
        settle()
        assertEquals(0, notifications().size)
    }

    @Test
    fun `tapping the notification with the lock on shows the lock first`() {
        lockWithPin()
        runBlocking { db.insertRule("2026-12-08") }
        broadcast(RecurringReceiver.ACTION_ALARM)
        val manager = app.getSystemService(NotificationManager::class.java)
        val tap = shadowOf(shadowOf(manager).allNotifications.single().contentIntent).savedIntent

        scenario = ActivityScenario.launch<MainActivity>(tap)
        rule.waitFor(lockTitle)
        rule.onNode(home).assertDoesNotExist()
    }
}
