package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerType
import app.tally.ledger.LedgerFiles.Companion.META
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 设置页的“自动记账和小部件记到”（M6-10.13、10.14）：有两本以上收支账本才出现，显示现在记到哪本；
 * 只能选收支账本，选了存进 meta.db 的 target.ledgerId，重开 App 还在。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class TargetLedgerSettingTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val label = "自动记账和小部件记到"

    /** 设置页里的那一行，写着现在记到的账本 [name]。 */
    private fun targetRow(name: String): SemanticsMatcher = hasText(label) and hasText(name) and hasClickAction()

    /** 选择框里的一项。 */
    private fun choice(name: String): SemanticsMatcher = hasText(name) and isSelectable() and !hasText(label)

    private fun openSettings() {
        h.launch()
        h.see("首页", homeTab)
        rule.openTab("设置")
        h.see("设置页的自动记账", tappable("自动记账"))
    }

    @Test
    fun `M6-10_13 one cashbook - the row is absent`() {
        openSettings()
        assertEquals(0, h.count(hasText(label, substring = true)))
    }

    @Test
    fun `M6-10_13 one cashbook and two investment ledgers - the row is absent`() {
        h.create("股票", LedgerType.INVESTMENT)
        h.create("基金", LedgerType.INVESTMENT)
        openSettings()
        assertEquals(0, h.count(hasText(label, substring = true)))
    }

    @Test
    fun `M6-10_13 two cashbooks - the row shows the current target, 生活账本 by default`() {
        h.create("旅行")
        openSettings()
        h.see("记到生活账本的那一行", targetRow("生活账本"))
    }

    @Test
    fun `M6-10_14 choosing a cashbook persists target ledgerId and survives restart`() {
        h.create("股票", LedgerType.INVESTMENT)
        val travel = h.create("旅行")
        assertEquals(3L, travel)
        openSettings()
        h.see("那一行", targetRow("生活账本"))
        rule.onNode(targetRow("生活账本")).performScrollTo().performClick()
        rule.waitForIdle()

        h.see("选项 生活账本", choice("生活账本"))
        h.see("选项 旅行", choice("旅行"))
        assertEquals("投资账本不能选", 0, h.count(hasText("股票", substring = true)))
        h.tap("选旅行", choice("旅行"))

        h.until("meta 里存下旅行") { h.files.setting(META, "target.ledgerId") == "3" }
        h.see("那一行写着旅行", targetRow("旅行"))

        h.restart()
        h.see("首页", homeTab)
        rule.openTab("设置")
        h.see("重开后还是旅行", targetRow("旅行"))
        assertEquals("3", h.files.setting(META, "target.ledgerId"))
    }
}
