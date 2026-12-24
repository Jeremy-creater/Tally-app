package app.tally.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.ledger.LedgerFiles
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 投资账本设置页的“账本密码”一项（F22-1、F22-5、F22-7，效果图 ①②③）：开、改、关都在这里，改和关要先输现在的密码；
 * 应用锁没开时开关点不了；收支账本的设置页没有这一项。真的 MainActivity 和多账本库，全部假数据（见 [LedgerPinUi]）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerPinSettingsUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val u = LedgerPinUi(rule)
    private val h get() = u.h

    private val pinSwitch: SemanticsMatcher = hasText("账本密码") and isToggleable()
    private val settingsPage: SemanticsMatcher = hasTestTag(INVEST_SETTINGS_TAG)
    private val note = hasText("只是一道门，不加密：备份、自动备份和导出的表格里照样有这本的账目。")
    private val needAppLock = hasText("要先开应用锁才能开账本密码。")
    private val setupTitle = hasText("设置“我的投资”的密码")
    private val confirmTitle = hasText("再输一次确认")
    private val onSubtitle = hasText("已开启 · 每次进入都要输")
    private val changeRow = tappable("改账本密码")
    private val currentPinPage = hasText("先输入这本账本现在的密码")

    @After
    fun tearDown() = u.tearDown()

    private fun ledgerLockRows(): List<Pair<String, String>> =
        h.files.settings(LedgerFiles.META).filter { it.first.startsWith("ledgerLock.") }

    private fun openSettings() {
        h.tap("设置", bottomTab("设置"))
        h.see("投资设置页", settingsPage)
        h.see("账本密码开关", pinSwitch)
        rule.onNode(pinSwitch).performScrollTo()
        rule.waitForIdle()
    }

    /** 设置页的内容是陆续读出来的，按坐标点可能落空，所以直接触发点击动作（开关可用时）。 */
    private fun toggle() {
        rule.onNode(pinSwitch).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    private fun back() {
        u.scenario().onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    // ---------- U-01 ----------

    @Test
    fun `U-01 with the app lock off the switch is disabled and both notes show`() {
        u.setUpWithoutPin(appLock = false)
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        openSettings()

        rule.onNode(pinSwitch).assertIsOff().assertIsNotEnabled()
        rule.onNode(needAppLock).performScrollTo().assertExists()
        rule.onNode(note).performScrollTo().assertExists()

        rule.onNode(pinSwitch).performScrollTo()
        rule.waitForIdle()
        rule.onNode(pinSwitch).performClick()
        rule.waitForIdle()
        assertEquals("应用锁没开时不该进设密码页", 0, h.count(setupTitle))
        rule.onNode(pinSwitch).assertIsOff()
        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows())
    }

    // ---------- U-02 ----------

    @Test
    fun `U-02 setting the PIN up turns the switch on and the next entry asks for it`() {
        u.setUpWithoutPin(appLock = true)
        u.launchPastAppLock()
        h.see("总览", INVEST_OVERVIEW)
        openSettings()
        rule.onNode(pinSwitch).assertIsOff()
        rule.onNode(note).performScrollTo().assertExists()
        assertEquals("应用锁开着时不该提示先开应用锁", 0, h.count(needAppLock))

        toggle()
        h.see("设密码页", setupTitle)
        h.see("设密码页的说明", hasText("6 位数字，不能和应用锁密码一样"))
        h.enterPin("246810")
        h.see("再输一次", confirmTitle)
        h.enterPin("246810")

        h.see("回到投资设置页", settingsPage)
        h.see("开着的副标题", onSubtitle)
        rule.onNode(pinSwitch).performScrollTo().assertIsOn()
        rule.onNode(changeRow).performScrollTo().assertExists()
        h.until("账本密码存进登记库") { u.ledgerLockRow(u.a, "pinHash") != null }
        assertEquals("true", u.ledgerLockRow(u.a, "enabled"))

        // 设置页上没有账本名按钮：先回总览
        h.tap("总览", bottomTab("总览"))
        h.switchLedgerTo("我的投资", "生活账本")
        h.see("生活账本首页", ledgerButton("生活账本"))
        h.switchLedgerTo("生活账本", "我的投资")
        h.see("进来要输账本密码", u.lockPage)
        assertEquals(0, h.count(INVEST_OVERVIEW))
        h.enterPin("246810")
        h.see("输对后看到总览", INVEST_OVERVIEW)
    }

    // ---------- U-03 ----------

    @Test
    fun `U-03 a mismatch or the app PIN keeps the switch off and stores nothing`() {
        u.setUpWithoutPin(appLock = true)
        u.launchPastAppLock()
        h.see("总览", INVEST_OVERVIEW)
        openSettings()

        // (a) 两次不一样
        toggle()
        h.see("设密码页", setupTitle)
        h.enterPin("246810")
        h.see("再输一次", confirmTitle)
        h.enterPin("246811")
        h.see("两次不一样的提示", hasText("两次输的不一样，请重新设置"))
        h.see("回到第一遍", setupTitle)
        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows())

        // (b) 和应用锁密码一样
        h.enterPin("123456")
        h.see("再输一次", confirmTitle)
        h.enterPin("123456")
        h.see("和应用锁一样的提示", hasText("不能和应用锁密码相同"))
        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows())

        h.tap("取消", tappable("取消"))
        h.see("回到投资设置页", settingsPage)
        rule.onNode(pinSwitch).performScrollTo().assertIsOff()
        assertEquals(0, h.count(onSubtitle))
        assertEquals(0, h.count(changeRow))
        assertEquals(emptyList<Pair<String, String>>(), ledgerLockRows())
        assertTrue("应用锁没被碰", h.files.lockRows(LedgerFiles.META).isNotEmpty())
    }

    // ---------- U-04 ----------

    @Test
    fun `U-04 changing the PIN needs the current one, then only the new one opens the ledger`() {
        u.setUp()
        u.launchPastAppLock()
        u.unlockA()
        openSettings()
        rule.onNode(pinSwitch).assertIsOn()
        h.see("开着的副标题", onSubtitle)
        val oldHash = u.ledgerLockRow(u.a, "pinHash")
        assertNotNull(oldHash)

        rule.onNode(changeRow).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        h.see("先输现在的密码", currentPinPage)
        h.enterPin("000000")
        h.see("输错的提示", hasText("密码不对，还能再试 4 次就要等待"))
        assertEquals("输错时还停在输现在密码这一步", 0, h.count(setupTitle))
        assertEquals("输错不改密码", oldHash, u.ledgerLockRow(u.a, "pinHash"))

        h.enterPin("246810")
        h.see("设新密码页", setupTitle)
        h.enterPin("135790")
        h.see("再输一次", confirmTitle)
        h.enterPin("135790")
        h.see("回到投资设置页", settingsPage)
        h.until("密码换掉了") { u.ledgerLockRow(u.a, "pinHash").let { it != null && it != oldHash } }
        rule.onNode(pinSwitch).performScrollTo().assertIsOn()

        // 设置页上没有账本名按钮：先回总览
        h.tap("总览", bottomTab("总览"))
        h.switchLedgerTo("我的投资", "生活账本")
        h.see("生活账本首页", ledgerButton("生活账本"))
        h.switchLedgerTo("生活账本", "我的投资")
        h.see("锁页", u.lockPage)
        h.enterPin("246810")
        h.see("旧密码不认", hasText("密码不对，还能再试 4 次就要等待"))
        assertEquals(0, h.count(INVEST_OVERVIEW))
        h.enterPin("135790")
        u.seeOverviewWithData()
    }

    // ---------- U-05 ----------

    @Test
    fun `U-05 turning the PIN off needs the current one, then entering asks nothing`() {
        u.setUp()
        u.launchPastAppLock()
        u.unlockA()
        openSettings()
        rule.onNode(pinSwitch).assertIsOn()
        val hashBefore = u.ledgerLockRow(u.a, "pinHash")
        assertNotNull(hashBefore)

        toggle()
        h.see("先输现在的密码", currentPinPage)
        h.enterPin("000000")
        h.see("输错的提示", hasText("密码不对，还能再试 4 次就要等待"))
        back()
        h.see("回到投资设置页", settingsPage)
        rule.onNode(pinSwitch).performScrollTo().assertIsOn()
        assertEquals("输错不关密码", "true", u.ledgerLockRow(u.a, "enabled"))
        assertEquals("输错不改密码", hashBefore, u.ledgerLockRow(u.a, "pinHash"))

        toggle()
        h.see("先输现在的密码", currentPinPage)
        h.enterPin("246810")
        h.see("回到投资设置页", settingsPage)
        rule.onNode(pinSwitch).performScrollTo().assertIsOff()
        h.until("账本密码的行删掉了") { ledgerLockRows().none { it.first.startsWith("ledgerLock.${u.a}.") } }
        assertEquals(0, h.count(onSubtitle))

        // 设置页上没有账本名按钮：先回总览
        h.tap("总览", bottomTab("总览"))
        h.switchLedgerTo("我的投资", "生活账本")
        h.see("生活账本首页", ledgerButton("生活账本"))
        h.switchLedgerTo("生活账本", "我的投资")
        u.seeOverviewWithData()
        assertEquals(0, h.count(u.lockPage))
    }

    // ---------- U-06 ----------

    @Test
    fun `U-06 cashbook settings have no ledger PIN item`() {
        u.setUp(startOnA = false)
        u.launchPastAppLock()
        h.see("生活账本首页", homeTab)
        rule.openTab("设置")
        h.see("收支设置页", hasText("启用应用锁") and isToggleable())
        rule.onNode(hasText("启用应用锁") and isToggleable()).performScrollTo()
        rule.waitForIdle()
        assertEquals(0, h.count(pinSwitch))
        assertEquals(0, h.count(changeRow))
    }
}
