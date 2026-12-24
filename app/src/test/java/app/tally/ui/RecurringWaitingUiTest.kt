package app.tally.ui

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.data.SettingsRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.data.insertRule
import app.tally.data.rule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 挂着的周期账：改内容前的确认，折合不到 0.01 元的说明（假数据，今天 2026-12-08）。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class RecurringWaitingUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val db = inMemoryDb()

    @Before
    fun allowNotifications() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun entries() = runBlocking { db.entryDao().getAll() }
    private fun stored(id: Long) = runBlocking { db.rule(id) }

    private fun openList() {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openFromSettings("周期账")
        waitForList()
    }

    private fun waitForList() = rule.waitForNode(tappable("新增周期账"))

    /** 点开列表里唯一的那条周期账，再选操作。 */
    private fun act(action: String) {
        rule.waitForNode(hasTestTag("rule-row"))
        rule.onNode(hasTestTag("rule-row")).performScrollTo().performClick()
        rule.waitForNode(tappable(action))
        rule.onNode(tappable(action)).performClick()
    }

    private fun press(text: String) {
        rule.waitForNode(tappable(text))
        rule.onNode(tappable(text)).performClick()
    }

    private fun tap(text: String) {
        rule.waitForNode(tappable(text))
        rule.onNode(tappable(text)).performScrollTo().performClick()
    }

    private fun pressInDialog(text: String) {
        val matcher = tappable(text) and hasAnyAncestor(isDialog())
        rule.waitForNode(matcher)
        rule.onNode(matcher).performClick()
    }

    private val amountField = hasSetTextAction() and hasText("金额", substring = true)

    private fun amount(text: String) {
        rule.waitForNode(amountField)
        rule.onNode(amountField).performScrollTo().performTextReplacement(text)
    }

    private fun dialogSays(text: String): SemanticsMatcher = hasText(text, substring = true) and hasAnyAncestor(isDialog())

    private fun waitingRule() = runBlocking { db.insertRule(start = "2026-10-15", currency = Currency.USD, cents = 1050) }

    /** 1 美元 = 0.001 元，0.01 美元折合不到 1 分。 */
    private fun tinyRule(start: String = "2026-10-15") = runBlocking {
        SettingsRepository(db).setRate(Currency.USD, 1_000)
        db.insertRule(start = start, currency = Currency.USD, cents = 1)
    }

    /** 保存应先弹确认；取消后什么都没变，再保存并确认。 */
    private fun cancelThenConfirm(ruleId: Long, warning: String) {
        val before = stored(ruleId)
        tap("保存")
        rule.waitForNode(dialogSays(warning))
        pressInDialog("取消")
        rule.waitForIdle()
        assertEquals(before, stored(ruleId))
        assertEquals(emptyList<Any>(), entries())

        tap("保存")
        pressInDialog("仍然保存")
        waitForList()
    }

    private val rewriteWarning = "这 2 期会按新内容补记"

    @Test
    fun `a new amount for a waiting rule needs confirming and the periods use it`() {
        val ruleId = waitingRule()
        openList()
        act("修改")
        amount("11")
        cancelThenConfirm(ruleId, rewriteWarning)
        assertEquals(1100L, stored(ruleId).originalCents)

        runBlocking {
            SettingsRepository(db).setRate(Currency.USD, 7_000_000)
            UiFixture.container(db).recurring.runCatchUp()
        }
        assertEquals(listOf(1100L, 1100L), entries().map { it.originalCents })
        assertEquals(listOf(7700L, 7700L), entries().map { it.cnyCents })
    }

    @Test
    fun `a new currency for a waiting rule needs confirming and records in it`() {
        val ruleId = waitingRule()
        openList()
        act("修改")
        tap("美元")
        press("人民币")
        cancelThenConfirm(ruleId, rewriteWarning)
        assertEquals(listOf(Currency.CNY, Currency.CNY), entries().map { it.currency })
        assertEquals(listOf(1050L, 1050L), entries().map { it.cnyCents })
    }

    @Test
    fun `a new category for a waiting rule needs confirming`() {
        val ruleId = waitingRule()
        openList()
        act("修改")
        tap("交通")
        cancelThenConfirm(ruleId, rewriteWarning)
        assertEquals(runBlocking { db.category("交通").id }, stored(ruleId).categoryId)
    }

    @Test
    fun `changing only the note of a waiting rule does not ask`() {
        val ruleId = waitingRule()
        openList()
        act("修改")
        rule.waitForNode(amountField)
        rule.onNode(hasSetTextAction() and hasText("备注（可不填）")).performScrollTo().performTextReplacement("假备注")
        tap("保存")
        waitForList()
        assertEquals("假备注", stored(ruleId).note)
    }

    @Test
    fun `one warning covers both the periods dropped and the periods rewritten`() {
        // 11-08、12-08 挂着；改成每年后只留今天这期
        val ruleId = runBlocking {
            db.insertRule(start = "2025-12-08", currency = Currency.USD, cents = 1050, handled = "2026-10-08", generated = null)
        }
        openList()
        act("修改")
        tap("每年")
        amount("11")
        tap("保存")
        rule.waitForNode(dialogSays("这 1 期会丢掉"))
        rule.waitForNode(dialogSays("另外 1 期会按新内容补记"))
        pressInDialog("仍然保存")
        waitForList()
        assertEquals(Frequency.YEARLY, stored(ruleId).frequency)
        assertEquals(1100L, stored(ruleId).originalCents)
    }

    @Test
    fun `the list says why an amount under one fen is not recorded`() {
        tinyRule()
        runBlocking { db.insertRule(start = "2026-12-20", currency = Currency.USD, cents = 2, category = "打车") }
        openList()
        rule.waitForNode(hasText("餐饮·三餐") and hasText("折合不到 0.01 元记不了：有 2 期等着记，改大金额或到“设置”里改汇率就补上"))
        rule.waitForNode(hasText("交通·打车") and hasText("折合不到 0.01 元：到日子记不了，请改大金额或到“设置”里改汇率"))
        assertEquals(emptyList<Any>(), entries())
    }

    @Test
    fun `pausing a rule with periods too small to record warns first`() {
        val ruleId = tinyRule()
        openList()
        act("暂停")
        rule.waitForNode(dialogSays("这 2 期会丢掉"))
        rule.waitForNode(dialogSays("折合不到 0.01 元"))
        pressInDialog("取消")
        rule.waitForIdle()
        assertEquals(false, stored(ruleId).paused)
    }

    @Test
    fun `rescheduling a rule with periods too small to record warns first`() {
        val ruleId = tinyRule()
        val before = stored(ruleId)
        openList()
        act("修改")
        tap("每周")
        tap("保存")
        rule.waitForNode(dialogSays("这 2 期会丢掉"))
        rule.waitForNode(dialogSays("折合不到 0.01 元"))
        pressInDialog("取消")
        rule.waitForIdle()
        assertEquals(before, stored(ruleId))
    }

    @Test
    fun `raising a too small amount asks first and then records the waiting periods`() {
        val ruleId = tinyRule()
        openList()
        act("修改")
        amount("10")
        cancelThenConfirm(ruleId, rewriteWarning)
        assertEquals(listOf(1L, 1L), entries().map { it.cnyCents })
    }
}
