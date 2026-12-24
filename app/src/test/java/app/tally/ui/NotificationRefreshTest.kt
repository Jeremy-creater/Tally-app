package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.notify.ALIPAY
import app.tally.notify.notification
import app.tally.notify.posted
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** M36-05：首页开着时，通知直接记上的账马上出现，不用重开。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class NotificationRefreshTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private val container = UiFixture.container(db)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    @Test
    fun `an open home screen shows an automatically recorded payment`() {
        runBlocking {
            container.notifications.setEnabled(true)
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', ${db.category("购物").id}, 1)",
            )
        }
        rule.setContent { TallyApp(container) }
        rule.waitForNode(homeTab)
        rule.waitForNode(summaryCell("支出", "0.00"))

        container.notificationIntake.receive(
            listOf(posted(ALIPAY, notification("支付宝", "你向虚构超市付款45.60元", UiFixture.now - 60_000))),
        )

        rule.waitForNode(summaryCell("支出", "45.60"))
        rule.waitForNode(hasText("虚构超市", substring = true))
    }
}
