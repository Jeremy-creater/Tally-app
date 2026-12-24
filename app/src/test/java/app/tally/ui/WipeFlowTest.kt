package app.tally.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.inMemoryDb
import app.tally.ui.settings.WIPE_INPUT_TAG
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 设置里的“清空全部记录”：第一步提醒先备份（取消/继续），第二步要手动输入“清空”，确认按钮才能点。
 * 取消后再来一次，要从头输入。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class WipeFlowTest {
    @get:Rule
    val rule = createComposeRule()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    private fun count(): Int = runBlocking { db.entryDao().count() }

    private val wipeButton = tappable("清空全部记录")
    private val warning = hasText("清空后无法恢复。建议先到「备份与恢复」备份一份。")
    private val input = hasTestTag(WIPE_INPUT_TAG)
    private val confirm = tappable("清空") and !hasSetTextAction()

    private fun openSettings() {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openTab("设置")
        rule.waitForNode(wipeButton)
    }

    /** 点“清空全部记录”，看到第一步的提醒，点“继续”，到第二步。 */
    private fun passStepOne() {
        rule.onNode(wipeButton).performScrollTo().performClick()
        rule.waitForNode(warning)
        rule.onNode(tappable("继续")).performClick()
        rule.waitForNode(input)
        rule.onNode(input).performScrollTo()
    }

    @Test
    fun `W10-09 confirm stays disabled until 清空 is typed, then wipes every entry`() {
        runBlocking { UiFixture.seedFDec(db) }
        openSettings()
        passStepOne()

        rule.onNode(confirm).assertIsNotEnabled()
        rule.onNode(input).performTextInput("清")
        rule.waitForIdle()
        rule.onNode(confirm).assertIsNotEnabled()
        rule.onNode(input).performTextClearance()
        rule.onNode(input).performTextInput("清空")
        rule.waitForIdle()
        rule.onNode(confirm).assertIsEnabled()
        assertEquals(10, count())

        rule.onNode(confirm).performClick()
        rule.waitUntil(5_000) { count() == 0 }
        rule.waitForNode(hasText("已清空"))
        assertEquals(0, count())
    }

    @Test
    fun `W10-09 cancel at step 1 or step 2 keeps every entry`() {
        runBlocking { UiFixture.seedFDec(db) }
        openSettings()

        rule.onNode(wipeButton).performScrollTo().performClick()
        rule.waitForNode(warning)
        rule.onNode(tappable("取消")).performClick()
        rule.waitForIdle()
        rule.onNode(warning).assertDoesNotExist()
        rule.onNode(input).assertDoesNotExist()

        passStepOne()
        rule.onNode(input).performTextInput("清空")
        rule.onNode(tappable("取消")).performClick()
        rule.waitForIdle()
        rule.onNode(input).assertDoesNotExist()
        rule.onNodeWithText("已清空").assertDoesNotExist()
        assertEquals(10, count())
    }

    @Test
    fun `W10-09b after cancel the typed text is gone and confirm is disabled again`() {
        runBlocking { UiFixture.seedFDec(db) }
        openSettings()
        passStepOne()
        rule.onNode(input).performTextInput("清空")
        rule.waitForIdle()
        rule.onNode(confirm).assertIsEnabled()
        rule.onNode(tappable("取消")).performClick()
        rule.waitForIdle()

        passStepOne()
        rule.onNode(input).assertTextEquals("")
        rule.onNode(confirm).assertIsNotEnabled()
        assertEquals(10, count())
    }
}
