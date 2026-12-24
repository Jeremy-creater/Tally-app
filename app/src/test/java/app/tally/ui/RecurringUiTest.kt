package app.tally.ui

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.data.SettingsRepository
import app.tally.data.category
import app.tally.data.entryDays
import app.tally.data.epochDay
import app.tally.data.inMemoryDb
import app.tally.data.insertRule
import app.tally.data.rule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 周期账界面（假数据）。假时钟 2026-12-08（周二）10:00，上海时间。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class RecurringUiTest {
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

    private fun rules() = runBlocking { db.recurringDao().getAll() }
    private fun entries() = runBlocking { db.entryDao().getAll() }
    private fun days() = runBlocking { db.entryDays() }
    private fun id(name: String) = runBlocking { db.category(name).id }
    private fun count(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().size

    private fun start() {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
    }

    private fun menu(item: String) = rule.openFromSettings(item)

    private fun openList() {
        start()
        menu("周期账")
        rule.waitForNode(tappable("新增周期账"))
    }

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

    /** 编辑页是可滚动的，先滚到再点。 */
    private fun tap(text: String) {
        rule.waitForNode(tappable(text))
        rule.onNode(tappable(text)).performScrollTo().performClick()
    }

    private fun inDialog(text: String) = tappable(text) and hasAnyAncestor(isDialog())

    private fun pressInDialog(text: String) {
        rule.waitForNode(inDialog(text))
        rule.onNode(inDialog(text)).performClick()
    }

    private val amountField = hasSetTextAction() and hasText("金额", substring = true)

    private fun amount(text: String) {
        rule.waitForNode(amountField)
        rule.onNode(amountField).performScrollTo().performTextReplacement(text)
    }

    private fun openEditor() {
        press("新增周期账")
        rule.waitForNode(amountField)
    }

    private fun pickDecember(day: Int) {
        tap("首次日期 2026年12月8日")
        val cell = hasText("December $day, 2026", substring = true)
        rule.waitForNode(cell)
        rule.onNode(cell).performClick()
        pressInDialog("确定")
    }

    private fun waitForList() = rule.waitForNode(tappable("新增周期账"))

    private fun card(vararg texts: String): SemanticsMatcher = texts.map { hasText(it) }.reduce { a, b -> a and b }

    // M29-01
    @Test
    fun `a new monthly rule is stored and listed with its next date`() {
        openList()
        openEditor()
        amount("3000")
        tap("交通")
        tap("车贷")
        pickDecember(15)
        tap("保存")
        waitForList()

        val saved = rules().single()
        assertEquals(EntryType.EXPENSE, saved.type)
        assertEquals(id("车贷"), saved.categoryId)
        assertEquals(Currency.CNY, saved.currency)
        assertEquals(300_000L, saved.originalCents)
        assertEquals(Frequency.MONTHLY, saved.frequency)
        assertEquals(epochDay("2026-12-15"), saved.startDay)
        assertEquals(emptyList<String>(), days())
        rule.waitForNode(card("交通·车贷", "-3,000.00", "每月 · 下次 2026年12月15日 周二"))
    }

    @Test
    fun `a rule starting today records at once and home shows it`() {
        openList()
        openEditor()
        amount("12.5")
        tap("餐饮")
        tap("每周")
        rule.onNode(hasSetTextAction() and hasText("备注（可不填）")).performScrollTo().performTextReplacement("假备注")
        tap("保存")
        waitForList()

        assertEquals(Frequency.WEEKLY, rules().single().frequency)
        assertEquals("假备注", rules().single().note)
        assertEquals(listOf("2026-12-08"), days())
        rule.waitForNode(card("餐饮", "-12.50", "每周 · 下次 2026年12月15日 周二", "假备注"))
        rule.onNodeWithContentDescription("返回").performClick()
        rule.waitForNode(selectedTab("设置"))
        rule.openTab("记账")
        rule.waitForNode(summaryCell("支出", "12.50"))
    }

    // M29-01
    @Test
    fun `a rule can be edited, paused and resumed`() {
        val ruleId = runBlocking { db.insertRule(start = "2026-12-15", category = "车贷") }
        openList()
        act("修改")
        rule.waitForNode(amountField and hasText("3000.00"))
        amount("3200")
        tap("保存")
        waitForList()
        rule.waitForNode(card("交通·车贷", "-3,200.00", "每月 · 下次 2026年12月15日 周二"))
        assertEquals(320_000L, rules().single().originalCents)

        act("暂停")
        rule.waitForNode(card("交通·车贷", "每月 · 已暂停"))
        assertEquals(true, runBlocking { db.rule(ruleId) }.paused)

        act("恢复")
        rule.waitForNode(card("交通·车贷", "每月 · 下次 2026年12月15日 周二"))
        assertEquals(false, runBlocking { db.rule(ruleId) }.paused)
    }

    private val noticeOff = hasText("通知没开", substring = true)

    // M29-01
    @Test
    fun `with notifications switched off the list says so`() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        runBlocking { db.insertRule(start = "2026-12-15") }
        openList()
        rule.waitForNode(noticeOff)
    }

    @Test
    fun `with notifications on there is no such hint`() {
        runBlocking { db.insertRule(start = "2026-12-15") }
        openList()
        rule.waitForNode(hasTestTag("rule-row"))
        assertEquals(0, count(noticeOff))
        assertEquals(0, count(hasText("缺汇率", substring = true)))
    }

    // M29-01
    @Test
    fun `foreign rules without a rate say so and count the periods waiting`() {
        runBlocking {
            db.insertRule(start = "2026-10-15", currency = Currency.USD, cents = 1050)
            db.insertRule(start = "2026-12-20", currency = Currency.USDT, cents = 200, category = "打车")
        }
        openList()
        rule.waitForNode(card("餐饮·三餐", "-美元 10.50", "缺汇率：有 2 期等着记，到“设置”里填了汇率就补上"))
        rule.waitForNode(card("交通·打车", "-USDT 2.00", "缺汇率：到“设置”里填汇率，否则到日子记不了"))
    }

    private fun refused(message: String) {
        tap("保存")
        rule.waitForNode(hasText(message))
        assertEquals(emptyList<Any>(), rules())
        assertEquals(emptyList<Any>(), entries())
    }

    // M29-02
    @Test
    fun `bad input is refused with the reason and nothing is saved`() {
        openList()
        openEditor()
        tap("餐饮")
        refused("请填写金额")
        amount("0")
        refused("金额要大于 0")
        amount("1.234")
        refused("最多 2 位小数")
        amount("10000000.01")
        refused("金额太大了")
        amount("30")
        pickDecember(1)
        refused("首次日期要选今天或以后")
    }

    // M29-02
    @Test
    fun `a category must be chosen and only the chosen type is offered`() {
        openList()
        openEditor()
        amount("30")
        refused("请选择分类")
        assertEquals(0, count(tappable("工资")))
        tap("餐饮")
        tap("收入")
        rule.waitForNode(tappable("工资"))
        assertEquals(0, count(tappable("餐饮")))
        refused("请选择分类")
        tap("工资")
        tap("保存")
        waitForList()
        assertEquals(EntryType.INCOME, rules().single().type)
        assertEquals("工资", runBlocking { db.categoryDao().getAll() }.single { it.id == rules().single().categoryId }.name)
    }

    private fun hide(name: String) = runBlocking { db.categoryDao().update(db.category(name).copy(hidden = true)) }

    @Test
    fun `hidden categories are not offered for a new rule`() {
        hide("娱乐")
        hide("车贷")
        openList()
        openEditor()
        rule.waitForNode(tappable("交通"))
        assertEquals(0, count(tappable("娱乐")))
        tap("交通")
        rule.waitForNode(tappable("打车"))
        assertEquals(0, count(tappable("车贷")))
    }

    @Test
    fun `an edited rule keeps its now hidden category`() {
        runBlocking { db.insertRule(start = "2026-12-15", category = "游戏") }
        hide("娱乐")
        openList()
        act("修改")
        rule.waitForNode(tappable("游戏"))
        assertEquals(0, count(tappable("电影演出")))
        // 点隐藏的一级分类不会改用它
        tap("娱乐")
        amount("45")
        tap("保存")
        waitForList()
        assertEquals(id("游戏"), rules().single().categoryId)
        assertEquals(4500L, rules().single().originalCents)
    }

    // M29-03
    @Test
    fun `deleting asks first and keeps the entries already recorded`() {
        runBlocking { db.insertRule(start = "2026-12-08") }
        runBlocking { UiFixture.container(db).recurring.runCatchUp() }
        val before = entries()
        assertEquals(1, before.size)
        openList()
        act("删除")
        rule.waitForNode(hasText("已经记下的账保留", substring = true) and hasAnyAncestor(isDialog()))
        pressInDialog("取消")
        rule.waitForIdle()
        assertEquals(1, rules().size)

        act("删除")
        pressInDialog("删除")
        rule.waitForNode(hasText("还没有周期账", substring = true))
        assertEquals(emptyList<Any>(), rules())
        assertEquals(before, entries())
    }

    private val dropWarning = hasText("这 2 期会丢掉", substring = true) and hasAnyAncestor(isDialog())

    private fun insertWaiting() = runBlocking { db.insertRule(start = "2026-10-15", currency = Currency.USD, cents = 1050) }

    @Test
    fun `pausing a rule with periods waiting for a rate warns and needs confirming`() {
        val ruleId = insertWaiting()
        openList()
        act("暂停")
        rule.waitForNode(dropWarning)
        pressInDialog("取消")
        rule.waitForIdle()
        assertEquals(false, runBlocking { db.rule(ruleId) }.paused)

        act("暂停")
        pressInDialog("仍然暂停")
        rule.waitForNode(hasText("每月 · 已暂停"))
        assertEquals(true, runBlocking { db.rule(ruleId) }.paused)
    }

    @Test
    fun `rescheduling a rule with periods waiting warns and needs confirming`() {
        val ruleId = insertWaiting()
        val before = runBlocking { db.rule(ruleId) }
        openList()
        act("修改")
        tap("每周")
        tap("保存")
        rule.waitForNode(dropWarning)
        pressInDialog("取消")
        rule.waitForIdle()
        assertEquals(before, runBlocking { db.rule(ruleId) })

        tap("保存")
        pressInDialog("仍然保存")
        waitForList()
        assertEquals(Frequency.WEEKLY, runBlocking { db.rule(ruleId) }.frequency)
    }

    @Test
    fun `changing the amount of a waiting rule warns and keeps the periods waiting`() {
        insertWaiting()
        openList()
        act("修改")
        amount("11")
        tap("保存")
        rule.waitForNode(hasText("这 2 期会按新内容补记", substring = true) and hasAnyAncestor(isDialog()))
        pressInDialog("仍然保存")
        waitForList()
        assertEquals(1100L, rules().single().originalCents)
        assertEquals(null, rules().single().handledThroughDay)
    }

    private fun addRuleFromList(cents: String) {
        openEditor()
        amount(cents)
        tap("餐饮")
        tap("保存")
        waitForList()
    }

    @Test
    fun `saving the first rule asks for the notification permission`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        openList()
        assertNull(shadowOf(rule.activity).lastRequestedPermission)
        addRuleFromList("30")
        rule.waitUntil(5_000) { shadowOf(rule.activity).lastRequestedPermission != null }
        assertEquals(
            listOf(Manifest.permission.POST_NOTIFICATIONS),
            shadowOf(rule.activity).lastRequestedPermission.requestedPermissions.toList(),
        )
    }

    @Test
    fun `saving a later rule does not ask`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        runBlocking { db.insertRule(start = "2026-12-15") }
        openList()
        addRuleFromList("30")
        rule.waitForIdle()
        assertEquals(2, rules().size)
        assertNull(shadowOf(rule.activity).lastRequestedPermission)
    }

    private fun systemBack() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun `system back goes from the editor to the list and then home`() {
        openList()
        openEditor()
        systemBack()
        waitForList()
        assertEquals(0, count(amountField))
        systemBack()
        rule.waitForNode(selectedTab("设置"))
        systemBack()
        rule.waitForNode(homeTab)
        assertEquals(emptyList<Any>(), rules())
    }

    @Test
    fun `saving a rate in settings records the waiting periods at once`() {
        runBlocking { db.insertRule(start = "2026-12-01", currency = Currency.USD, cents = 1050) }
        start()
        menu("汇率")
        val usd = hasSetTextAction() and hasText("1 美元 = ? 元")
        rule.waitForNode(usd)
        rule.onNode(usd).performTextReplacement("7.1234")
        tap("保存")
        rule.waitForNode(selectedTab("设置"))
        rule.openTab("记账")
        rule.waitForNode(summaryCell("支出", "74.80"))
        assertEquals(listOf("2026-12-01"), days())
        assertEquals(7_123_400L, runBlocking { SettingsRepository(db).rateTable() }.usd)
    }
}
