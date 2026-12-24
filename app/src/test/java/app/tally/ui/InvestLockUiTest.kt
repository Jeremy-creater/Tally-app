package app.tally.ui

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerType
import app.tally.data.meta.LedgerCreateResult
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 投资账本设置页的应用锁开关：和收支账本是同一把锁；从设密码页出来回到投资设置页。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class InvestLockUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    private val lockSwitch = hasText("启用应用锁") and isToggleable()
    private val setupTitle = hasText("设置 6 位密码")

    @Before
    fun setUp() {
        h.setUp()
        val id = runBlocking {
            (h.hub.create(LedgerType.INVESTMENT, "投资", baseCurrency = "CNY") as LedgerCreateResult.Created).id
        }
        h.switchTo(id)
    }

    @After
    fun tearDown() = h.tearDown()

    private fun lockRows() = h.files.lockRows("meta.db").map { it.first }

    private fun openSettings() {
        h.tap("设置", bottomTab("设置"))
        h.see("应用锁开关", lockSwitch)
        rule.onNode(lockSwitch).performScrollTo()
    }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** 在总览，而且 App 自己不再拦返回键（按一下就退出）。 */
    private fun assertCleanOverview() {
        h.see("总览", INVEST_OVERVIEW)
        var intercepts = true
        checkNotNull(h.scenario).onActivity { intercepts = it.onBackPressedDispatcher.hasEnabledCallbacks() }
        assertEquals("返回键不该还被拦着", false, intercepts)
    }

    @Test
    fun `turning the lock on stores it and returns to the settings tab`() {
        h.launch()
        assertCleanOverview()
        openSettings()
        rule.onNode(lockSwitch).assertIsOff().performClick()
        h.see("设密码", setupTitle)
        h.enterPin("135790")
        h.see("再输一次", hasText("再输入一次"))
        h.enterPin("135790")

        h.see("回到投资设置页", selectedTab("设置"))
        h.see("设置页", hasTestTag(INVEST_SETTINGS_TAG))
        h.until("锁写进 meta.db") { lockRows().containsAll(listOf("lock.enabled", "lock.pinHash")) }
        h.see("开关", lockSwitch)
        rule.onNode(lockSwitch).assertIsOn()
        back()
        assertCleanOverview()
    }

    @Test
    fun `cancel and system back leave the lock off and return to the settings tab`() {
        h.launch()
        openSettings()
        rule.onNode(lockSwitch).performClick()
        h.see("设密码", setupTitle)
        h.enterPin("12")
        h.tap("取消", tappable("取消"))
        h.see("回到投资设置页", selectedTab("设置"))
        h.see("开关", lockSwitch)
        rule.onNode(lockSwitch).assertIsOff()
        back()
        assertCleanOverview()

        openSettings()
        rule.onNode(lockSwitch).performClick()
        h.see("设密码", setupTitle)
        h.enterPin("135790")
        back()
        h.see("回到投资设置页", selectedTab("设置"))
        h.see("开关", lockSwitch)
        rule.onNode(lockSwitch).assertIsOff()
        back()
        assertCleanOverview()
        assertEquals(emptyList<String>(), lockRows())
    }

    @Test
    fun `turning it off in the investment ledger removes the one app lock`() {
        runBlocking { h.hub.lockSettings.setPin("123456") }
        h.launch()
        h.see("锁屏", hasText("输入密码"))
        h.enterPin("123456")
        openSettings()
        rule.onNode(lockSwitch).assertIsOn().performClick()
        h.until("meta.db 里没有锁了") { lockRows().isEmpty() }
        rule.waitForIdle()
        rule.onNode(lockSwitch).assertIsOff()
        h.restart()
        h.see("直接到总览", INVEST_OVERVIEW)
        assertEquals(0, h.count(hasText("输入密码")))
    }
}
