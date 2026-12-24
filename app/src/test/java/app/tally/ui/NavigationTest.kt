package app.tally.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.lock.PinHasher
import app.tally.core.money.Currency
import app.tally.data.BudgetRepository
import app.tally.data.EntryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.security.LockSettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration

private fun ComposeTestRule.count(m: SemanticsMatcher) = onAllNodes(m).fetchSemanticsNodes().size

private fun ComposeTestRule.appears(what: String, m: SemanticsMatcher) {
    val found = try {
        waitUntil(5_000) { count(m) > 0 }
        true
    } catch (e: ComposeTimeoutException) {
        false
    }
    assertTrue("没有出现：$what", found)
}

/** 底部导航里的任何一项（含中间的“记一笔”）。 */
private val anyNavigation: List<SemanticsMatcher> =
    listOf(bottomTab("记账"), bottomTab("报表"), bottomTab("预算"), bottomTab("设置"), plusButton)

/**
 * F3-6：底部导航 记账 / 报表 / 记一笔（大加号）/ 预算 / 设置。规律：原来菜单里的每个地方都还进得去；
 * 返回先回到进来的页签，再回记账页。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class NavigationTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun add(cat: String, cents: Long, at: Long) = runBlocking {
        EntryRepository(db, clock = { now }).add(
            ValidEntry(EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, db.category(cat).id, at, "", emptySet()),
        )
    }

    private fun start() {
        rule.setContent { TallyApp(container) }
        rule.appears("记账页签", homeTab)
    }

    private fun systemBack() {
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun tab(name: String) {
        rule.appears("页签 $name", bottomTab(name))
        rule.onNode(bottomTab(name)).performClick()
        rule.appears("停在 $name", selectedTab(name))
    }

    private data class Destination(val tab: String, val entry: String, val content: SemanticsMatcher)

    private val search = hasContentDescription("搜索") and hasClickAction()

    private val destinations = listOf(
        Destination("记账", "搜索", hasText("输入备注里的关键字")),
        Destination("报表", "按标签", hasText("还没有标签。记账时可以现场新建。")),
        Destination("设置", "周期账", tappable("新增周期账")),
        Destination("设置", "自动记账", tappable("开启自动记账")),
        Destination("设置", "分类管理", tappable("添加一级分类")),
        Destination("设置", "标签管理", tappable("添加标签")),
        Destination("设置", "记账说明", hasText("房贷、车贷每月还款")),
        Destination("设置", "导出 CSV", tappable("选择保存位置并导出")),
        Destination("设置", "备份与恢复", tappable("备份到文件")),
        Destination("设置", "汇率", hasSetTextAction() and hasText("1 美元 = ? 元")),
    )

    private fun open(d: Destination) {
        tab(d.tab)
        if (d.entry == "搜索") {
            rule.appears("搜索按钮", search)
            rule.onNode(search).performClick()
        } else {
            rule.appears("入口 ${d.entry}", tappable(d.entry))
            val node = rule.onNode(tappable(d.entry))
            if (d.tab == "设置") node.performScrollTo()
            node.performClick()
        }
        rule.appears("${d.entry} 页", d.content)
        for (m in anyNavigation) assertEquals("${d.entry} 页不画底部导航", 0, rule.count(m))
    }

    private fun assertBackEndsAtHome(d: Destination, leave: () -> Unit) {
        open(d)
        leave()
        rule.appears("从 ${d.entry} 返回到 ${d.tab}", selectedTab(d.tab))
        assertEquals(0, rule.count(d.content))
        if (d.tab != "记账") {
            systemBack()
            rule.appears("从 ${d.tab} 返回到记账", homeTab)
        }
    }

    @Test
    fun `every destination opens from its new place and system back returns to that tab then 记账`() {
        start()
        for (d in destinations) assertBackEndsAtHome(d) { systemBack() }
    }

    @Test
    fun `the back arrow of every sub page returns to the tab it came from`() {
        start()
        for (d in destinations) {
            assertBackEndsAtHome(d) {
                rule.onNodeWithContentDescription("返回").performClick()
                rule.waitForIdle()
            }
        }
    }

    @Test
    fun `设置 also holds 应用锁 and 清空, and the overflow menu is gone`() {
        start()
        assertEquals(0, rule.count(hasContentDescription("更多")))
        tab("设置")
        rule.appears("应用锁", hasText("启用应用锁"))
        rule.appears("清空", tappable("清空全部记录"))
        assertEquals("汇率不再直接铺在设置页", 0, rule.count(hasSetTextAction()))
        tab("报表")
        assertEquals(0, rule.count(hasContentDescription("更多")))
    }

    @Test
    fun `the breakdown lives on 报表 and the daily entries on 记账`() {
        add("三餐", 3000, UiFixture.at(2026, 12, 3, 12, 0))
        start()
        val share = hasText("餐饮") and hasText("1笔 · 100%")
        val entry = hasText("餐饮·三餐")
        rule.appears("记账页的明细", entry)
        assertEquals("记账页不再有占比", 0, rule.count(hasText("100%", substring = true)))
        assertEquals(0, rule.count(hasContentDescription("搜索") and isSelectable()))
        assertEquals(1, rule.count(search))

        tab("报表")
        rule.appears("占比行", share)
        assertEquals("报表页没有明细", 0, rule.count(entry))
        assertEquals("报表页没有搜索", 0, rule.count(search))
        assertEquals("没有单独的年度页入口", 0, rule.count(tappable("年度")))
        assertEquals(1, rule.count(tier("年")))
        assertEquals(1, rule.count(tappable("按标签")))
    }

    private fun seedThreeMonths() {
        add("三餐", 100, UiFixture.at(2026, 11, 15, 12, 0))
        add("三餐", 200, UiFixture.at(2026, 12, 5, 12, 0))
        add("三餐", 300, UiFixture.at(2027, 1, 1, 0, 0))
    }

    private fun reportShows(month: String, amount: String) {
        rule.appears(month, hasText(month))
        rule.appears("$month 报表 $amount", hasText("餐饮") and hasText(amount) and hasText("1笔 · 100%"))
    }

    private fun homeShows(month: String, amount: String) {
        rule.appears(month, hasText(month))
        rule.appears("$month 支出 $amount", summaryCell("支出", amount))
    }

    private fun month(button: String) {
        rule.onNodeWithContentDescription(button).performClick()
        rule.waitForIdle()
    }

    @Test
    fun `the month chosen on either tab is the month shown on the other`() {
        seedThreeMonths()
        start()
        homeShows("2026年12月", "2.00")
        month("上一月")
        homeShows("2026年11月", "1.00")
        tab("报表")
        reportShows("2026年11月", "1.00")
        month("下一期")
        reportShows("2026年12月", "2.00")
        month("下一期")
        reportShows("2027年1月", "3.00")
        tab("记账")
        homeShows("2027年1月", "3.00")
    }

    private fun leaveAndReturn(at: Long) {
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        now = at
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    @Test
    fun `报表 follows the calendar over new year unless a month was picked`() {
        seedThreeMonths()
        now = UiFixture.at(2026, 12, 31, 23, 59)
        start()
        tab("报表")
        reportShows("2026年12月", "2.00")
        leaveAndReturn(UiFixture.at(2027, 1, 1, 0, 1))
        reportShows("2027年1月", "3.00")

        month("上一期")
        month("上一期")
        reportShows("2026年11月", "1.00")
        leaveAndReturn(UiFixture.at(2027, 2, 1, 0, 1))
        reportShows("2026年11月", "1.00")
    }

    @Test
    fun `报表 says so when the month has no expense`() {
        start()
        tab("报表")
        rule.appears("空提示", hasText("这个月还没有支出"))
    }

    private fun record() {
        rule.appears("记一笔按钮", plusButton)
        rule.onNode(plusButton).performClick()
        rule.appears("记账页", tappable("保存"))
        for (m in anyNavigation) assertEquals("记一笔页不画底部导航", 0, rule.count(m))
    }

    @Test
    fun `记一笔 from each tab returns to that tab whether saved or abandoned`() {
        start()
        var saved = 0
        for (name in listOf("记账", "报表", "预算", "设置")) {
            tab(name)
            record()
            systemBack()
            rule.appears("系统返回回到 $name", selectedTab(name))

            record()
            rule.onNodeWithContentDescription("返回").performClick()
            rule.appears("返回键回到 $name", selectedTab(name))

            record()
            rule.onNode(tappable("5")).performClick()
            rule.appears("分类", tappable("餐饮"))
            rule.onNode(tappable("餐饮")).performClick()
            rule.onNode(tappable("保存")).performClick()
            saved++
            rule.appears("保存后回到 $name", selectedTab(name))
            assertEquals(saved, runBlocking { db.entryDao().count() })
        }
    }

    @Test
    fun `saving 预算 stays on its tab and saving 汇率 returns to 设置`() {
        start()
        tab("预算")
        rule.appears("预算输入框", hasSetTextAction() and hasText("每月总预算"))
        rule.onNode(hasSetTextAction() and hasText("每月总预算")).performTextInput("100")
        rule.onNode(tappable("保存")).performScrollTo().performClick()
        rule.appears("已保存", hasText("已保存"))
        assertEquals(1, rule.count(selectedTab("预算")))
        assertEquals(10_000L, runBlocking { BudgetRepository(db).get().total })

        open(destinations.single { it.entry == "汇率" })
        rule.onNode(hasSetTextAction() and hasText("1 美元 = ? 元")).performTextInput("7")
        rule.onNode(tappable("保存")).performScrollTo().performClick()
        rule.appears("汇率保存后回到设置", selectedTab("设置"))
        assertEquals(0, rule.count(hasSetTextAction()))
    }

    @Test
    fun `system back on 记账 leaves the app, on the other tabs it goes to 记账 first`() {
        start()
        tab("设置")
        systemBack()
        rule.appears("回到记账", homeTab)
        rule.runOnUiThread { assertFalse(rule.activity.isFinishing) }
        tab("报表")
        systemBack()
        rule.appears("回到记账", homeTab)
        rule.runOnUiThread { assertFalse(rule.activity.isFinishing) }
        tab("预算")
        systemBack()
        rule.appears("回到记账", homeTab)
        rule.runOnUiThread { assertFalse(rule.activity.isFinishing) }
        systemBack()
        rule.waitUntil(5_000) { rule.activity.isFinishing }
    }
}

/** 真实的 MainActivity：应用锁盖住导航、解锁后回到原页；开着时点小部件进记账页，返回到记账页签。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class NavigationLockAndWidgetTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone, pinHasher = hasher)
    private var scenario: ActivityScenario<MainActivity>? = null
    private var controller: ActivityController<MainActivity>? = null

    @Before
    fun forwardActivityLifecycleToProcess() {
        val registry = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            override fun onActivityResumed(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            override fun onActivityPaused(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            override fun onActivityStopped(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    @After
    fun close() {
        scenario?.close()
        controller?.pause()?.stop()?.destroy()
        AppContainer.install(null)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private val lockTitle = hasText("输入密码")
    private val rates = hasSetTextAction() and hasText("1 美元 = ? 元")

    private fun enterPin() {
        for (ch in "123456") rule.onNode(tappable(ch.toString())).performClick()
    }

    private fun tab(name: String) {
        rule.appears("页签 $name", bottomTab(name))
        rule.onNode(bottomTab(name)).performClick()
        rule.appears("停在 $name", selectedTab(name))
    }

    private fun lockAndUnlock(s: ActivityScenario<MainActivity>, page: SemanticsMatcher) {
        rule.appears("原页", page)
        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        now += 61_000
        s.moveToState(Lifecycle.State.RESUMED)
        rule.appears("锁屏", lockTitle)
        assertEquals("锁着时看不到原页", 0, rule.count(page))
        for (m in anyNavigation) assertEquals("锁着时不画导航", 0, rule.count(m))
        enterPin()
        rule.appears("解锁后回到原页", page)
    }

    @Test
    fun `locking on 报表, 设置 and 汇率 hides navigation and unlocking restores the page`() {
        runBlocking { LockSettingsRepository(db, hasher).setPin("123456") }
        AppContainer.install(container)
        val s = ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
        rule.appears("锁屏", lockTitle)
        for (m in anyNavigation) assertEquals(0, rule.count(m))
        enterPin()

        tab("报表")
        lockAndUnlock(s, selectedTab("报表"))
        tab("预算")
        lockAndUnlock(s, selectedTab("预算"))
        tab("设置")
        lockAndUnlock(s, selectedTab("设置"))
        rule.onNode(tappable("汇率")).performScrollTo().performClick()
        lockAndUnlock(s, rates)
    }

    @Test
    fun `the widget while on 设置 opens 记一笔 and back goes to 记账`() {
        AppContainer.install(container)
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        controller = c
        tab("设置")

        c.newIntent(Intent("app.tally.action.RECORD"))
        rule.appears("记账页", tappable("保存"))
        c.get().runOnUiThread { c.get().onBackPressedDispatcher.onBackPressed() }
        rule.appears("返回到记账", homeTab)
    }
}
