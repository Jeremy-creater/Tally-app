package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.money.RateTable
import app.tally.data.SettingsRepository
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 设置里填美元汇率：保存后按“乘以 1,000,000 的整数”存下，USDT/USDC 默认跟随美元。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class SettingsRatesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    @Test
    fun `entering 7 point 1234 for the dollar saves 7123400 micros`() {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openFromSettings("汇率")

        val usdField = hasSetTextAction() and hasText("1 美元 = ? 元")
        rule.waitForNode(usdField)
        rule.onNode(usdField).performTextInput("7.1234")
        rule.onNode(tappable("保存")).performClick()

        val settings = SettingsRepository(db)
        rule.waitUntil(5_000) { runBlocking { settings.rateTable() }.usd != null }
        assertEquals(RateTable(usd = 7_123_400, usdt = null, usdc = null), runBlocking { settings.rateTable() })
    }

    @Test
    fun `a malformed rate is refused with a message and nothing is saved`() {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openFromSettings("汇率")

        val usdField = hasSetTextAction() and hasText("1 美元 = ? 元")
        rule.waitForNode(usdField)
        rule.onNode(usdField).performTextInput("7.12345678")
        rule.onNode(tappable("保存")).performClick()

        rule.waitForNode(hasText("最多 6 位小数"))
        assertEquals(RateTable(usd = null), runBlocking { SettingsRepository(db).rateTable() })
    }
}
