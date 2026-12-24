package app.tally.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.budget.BudgetInput
import app.tally.core.lock.PinHasher
import app.tally.core.money.AmountFormatter
import app.tally.data.BudgetRepository
import app.tally.data.Budgets
import app.tally.data.CategoryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.security.LockSettingsRepository
import app.tally.ui.budget.BudgetViewModel
import java.time.Duration
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private fun budgetField(label: String) = hasSetTextAction() and hasText(label)

/** F3-6：底栏中间凸出的大加号和“预算”页签。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class BudgetTabTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private val budgets = BudgetRepository(db)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun id(name: String) = runBlocking { db.category(name).id }
    private fun stored() = runBlocking { budgets.get() }
    private fun count(m: SemanticsMatcher) = rule.onAllNodes(m).fetchSemanticsNodes().size
    private fun bounds(m: SemanticsMatcher) = rule.onNode(m).fetchSemanticsNode().boundsInRoot
    private fun dp(value: Float) = value * rule.activity.resources.displayMetrics.density

    private fun start(total: Long? = null, categories: Map<String, Long> = emptyMap()) {
        runBlocking { budgets.save(total, categories.mapKeys { db.category(it.key).id }) }
        rule.setContent { TallyApp(AppContainer(db, clock = { UiFixture.now }, zone = UiFixture.zone)) }
        rule.waitForNode(homeTab)
    }

    private fun openBudget() {
        rule.openTab("预算")
        rule.waitForNode(budgetField("每月总预算"))
    }

    private fun type(label: String, text: String) {
        rule.onNode(budgetField(label)).performScrollTo()
        rule.onNode(budgetField(label)).performTextClearance()
        if (text.isNotEmpty()) rule.onNode(budgetField(label)).performTextInput(text)
    }

    private fun save() {
        rule.onNode(tappable("保存")).performScrollTo()
        rule.onNode(tappable("保存")).performClick()
        rule.waitForIdle()
    }

    private fun text(label: String): String =
        rule.onNode(budgetField(label)).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)!!.text

    private val saved = hasText("已保存")

    private fun systemBack() {
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    // --- 底栏 ---

    @Test
    fun `the plus is a large circle with no text that sticks out above the bar`() {
        start()
        val plus = bounds(plusButton)
        val node = rule.onNode(plusButton).fetchSemanticsNode()
        assertTrue("加号不带文字", node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
        assertEquals("底栏上没有“记一笔”三个字", 0, count(hasText("记一笔")))
        assertTrue("宽 68 到 70dp：${plus.width}", plus.width >= dp(68f) - 1 && plus.width <= dp(70f) + 1)
        assertEquals("是圆的", plus.width, plus.height, 1f)
        assertEquals("没有被裁掉（宽）", node.size.width.toFloat(), plus.width, 1f)
        assertEquals("没有被裁掉（高）", node.size.height.toFloat(), plus.height, 1f)
        val tab = bounds(bottomTab("记账"))
        assertTrue("加号顶部(${plus.top})要高出页签(${tab.top})至少 16dp", plus.top <= tab.top - dp(16f))
        assertTrue("加号底部在屏幕里", plus.bottom <= bounds(isRoot()).bottom)
    }

    private fun tapRoot(at: Offset) = rule.onNode(isRoot()).performTouchInput { click(at) }

    @Test
    fun `the part of the plus above the bar opens 记一笔 too`() {
        start()
        val plus = bounds(plusButton)
        for (at in listOf(Offset(plus.center.x, plus.top + 3), Offset(plus.center.x, plus.bottom - 3))) {
            tapRoot(at)
            rule.waitForNode(tappable("保存"))
            systemBack()
            rule.waitForNode(homeTab)
        }
    }

    @Test
    fun `设置 no longer has a 预算 row and the budget tab has no back arrow`() {
        start()
        rule.openTab("设置")
        rule.waitForNode(tappable("周期账"))
        assertEquals(0, count(tappable("预算") and !isSelectable()))
        openBudget()
        assertEquals(0, count(hasContentDescription("返回")))
        assertEquals(1, count(selectedTab("预算")))
        assertEquals(1, count(plusButton))
    }

    @Test
    fun `save stays reachable when the keyboard is up`() {
        start()
        openBudget()
        val keyboard = dp(320f).toInt()
        rule.runOnUiThread {
            val content = rule.activity.findViewById<ViewGroup>(android.R.id.content)
            val composeView = (content.getChildAt(0) as ViewGroup).getChildAt(0)
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
                .build()
            ViewCompat.dispatchApplyWindowInsets(composeView, insets)
        }
        rule.waitForIdle()
        rule.onNode(tappable("保存")).performScrollTo().assertIsDisplayed()
        val keyboardTop = bounds(isRoot()).bottom - keyboard
        val button = bounds(tappable("保存"))
        assertTrue("保存按钮(${button.bottom})要在键盘($keyboardTop)上面", button.bottom <= keyboardTop + 1)
        // 键盘上面不再多留一条底栏那么高的空白
        assertTrue("保存按钮(${button.bottom})应贴近键盘($keyboardTop)", button.bottom >= keyboardTop - dp(48f))
    }

    // --- 保存 ---

    // B4-01
    @Test
    fun `a valid save stays on the tab, says 已保存 and tidies the text`() {
        start()
        openBudget()
        type("每月总预算", "6000.00")
        type("餐饮", "200.5")
        save()
        rule.waitForNode(saved)
        assertEquals(1, count(selectedTab("预算")))
        assertEquals("6000", text("每月总预算"))
        assertEquals("200.50", text("餐饮"))
        assertEquals(Budgets(600_000, mapOf(id("餐饮") to 20_050L)), stored())
    }

    // B4-02
    @Test
    fun `blank, full width, largest and smallest amounts are stored and written back plainly`() {
        start(total = 100, categories = mapOf("餐饮" to 100L))
        openBudget()
        type("每月总预算", "   ")
        type("餐饮", "６０００")
        type("居住", "10000000")
        type("交通", "0.01")
        save()
        rule.waitForNode(saved)
        assertEquals("", text("每月总预算"))
        assertEquals("6000", text("餐饮"))
        assertEquals("10000000", text("居住"))
        assertEquals("0.01", text("交通"))
        assertEquals(
            Budgets(null, mapOf(id("餐饮") to 600_000L, id("居住") to 1_000_000_000L, id("交通") to 1L)),
            stored(),
        )
    }

    // B4-03
    @Test
    fun `any bad field shows why, stores nothing and does not say 已保存`() {
        start(total = 600_000)
        openBudget()
        type("每月总预算", "7000")
        for ((bad, message) in listOf(
            "1.234" to "最多 2 位小数", "0" to "金额要大于 0", "1,000" to "请输入数字", "10000000.01" to "金额太大了",
        )) {
            type("餐饮", bad)
            save()
            rule.waitForNode(hasText(message))
            runBlocking { db.withTransaction { } }
            rule.waitForIdle()
            assertEquals(bad, 0, count(saved))
            assertEquals(bad, Budgets(600_000), stored())
            assertEquals("不改写没存的内容", "7000", text("每月总预算"))
        }
    }

    // B4-04
    @Test
    fun `已保存 goes away on the next edit and on a failed save`() {
        start()
        openBudget()
        type("每月总预算", "100")
        save()
        rule.waitForNode(saved)
        type("餐饮", "5")
        rule.waitForIdle()
        assertEquals(0, count(saved))
        save()
        rule.waitForNode(saved)
        type("餐饮", "x")
        save()
        rule.waitForNode(hasText("请输入数字"))
        assertEquals(0, count(saved))
    }

    // B4-05
    @Test
    fun `saving again works and repeating a save changes nothing`() {
        start()
        openBudget()
        type("每月总预算", "6000")
        save()
        rule.waitForNode(saved)
        type("每月总预算", "7000")
        save()
        rule.waitForNode(saved)
        assertEquals(Budgets(700_000), stored())
        save()
        rule.waitForNode(saved)
        assertEquals(Budgets(700_000), stored())
        assertEquals("7000", text("每月总预算"))
    }

    // B4-06
    @Test
    fun `unsaved input is dropped after switching tabs or going back`() {
        start(total = 600_000)
        openBudget()
        type("每月总预算", "7000")
        rule.openTab("记账")
        openBudget()
        rule.waitForNode(budgetField("每月总预算") and hasText("6000"))
        assertEquals(Budgets(600_000), stored())

        type("每月总预算", "8000")
        systemBack()
        rule.waitForNode(homeTab)
        openBudget()
        rule.waitForNode(budgetField("每月总预算") and hasText("6000"))
        assertEquals(Budgets(600_000), stored())
    }

    // B4-07（加号）
    @Test
    fun `the plus comes back to the budget tab and drops unsaved input`() {
        start(total = 600_000)
        openBudget()
        type("每月总预算", "7000")
        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("保存"))
        rule.onNode(tappable("5")).performClick()
        rule.waitForNode(tappable("餐饮"))
        rule.onNode(tappable("餐饮")).performClick()
        rule.onNode(tappable("保存")).performClick()
        rule.waitForNode(selectedTab("预算"))
        rule.waitForNode(budgetField("每月总预算") and hasText("6000"))
        assertEquals(1, runBlocking { db.entryDao().count() })
        assertEquals(Budgets(600_000), stored())
    }

    // B4-08
    @Test
    fun `entering the tab again shows the current categories and budgets`() {
        start(total = 600_000)
        openBudget()
        rule.waitForNode(budgetField("交通"))
        rule.openTab("设置")
        runBlocking {
            CategoryRepository(db).setHidden(db.category("交通").id, true)
            budgets.save(900_000, mapOf(db.category("餐饮").id to 100L))
        }
        openBudget()
        rule.waitForNode(budgetField("每月总预算") and hasText("9000"))
        rule.waitForNode(budgetField("餐饮") and hasText("1"))
        assertEquals(0, count(budgetField("交通")))
    }

    // B4-09
    @Test
    fun `random inputs are saved all or nothing and saving twice is the same as once`() {
        val vm = BudgetViewModel(budgets, CategoryRepository(db))
        val pool = listOf("", "   ", "6000", "200.5", "0.01", "10000000", "６０００", "1.234", "0", "-1", "1,000", "abc", "10000000.01")
        val validOnly = pool.take(7)
        fun settle() = repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking { db.withTransaction { } }
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun waitLoaded(session: Int) {
            vm.open(session)
            val deadline = System.currentTimeMillis() + 5_000
            while (!(vm.state.value.session == session && vm.state.value.loaded)) {
                assertTrue("预算没读出来", System.currentTimeMillis() < deadline)
                settle()
            }
        }
        var accepted = 0
        var rejected = 0
        for (seed in 0 until 80) {
            val random = Random(seed)
            waitLoaded(seed)
            val before = stored()
            val choices = if (seed % 2 == 0) validOnly else pool
            val typed = vm.state.value.fields.associate { it.categoryId to if (random.nextInt(3) == 0) choices.random(random) else it.text }
            typed.forEach { (id, value) -> vm.edit(id, value) }
            vm.save()
            settle()
            val parsed = typed.mapValues { BudgetInput.parse(it.value) }
            if (parsed.values.any { it is BudgetInput.Invalid }) {
                rejected++
                assertEquals("seed $seed", before, stored())
            } else {
                accepted++
                val cents = parsed.mapValues { (it.value as? BudgetInput.Amount)?.cents }
                val expected = Budgets(cents[null], cents.entries.mapNotNull { (k, v) -> if (k != null && v != null) k to v else null }.toMap())
                assertEquals("seed $seed", expected, stored())
                val tidy = cents.mapValues { (_, v) -> v?.let { AmountFormatter.formatCents(it).removeSuffix(".00") }.orEmpty() }
                assertEquals("seed $seed 保存后的文字", tidy, vm.state.value.fields.associate { it.categoryId to it.text })
                vm.save()
                settle()
                assertEquals("seed $seed 再存一次", expected, stored())
            }
        }
        assertTrue("两种情况都要覆盖到：$accepted / $rejected", accepted > 10 && rejected > 10)
    }
}

/** B4-07（锁屏）：锁住再解锁回到预算页签，没保存的内容还在，但没有存进去。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class BudgetTabLockTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone, pinHasher = hasher)
    private var scenario: ActivityScenario<MainActivity>? = null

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
        AppContainer.install(null)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    @Test
    fun `locking keeps the typed budget and stores nothing`() {
        runBlocking {
            BudgetRepository(db).save(600_000, emptyMap())
            LockSettingsRepository(db, hasher).setPin("123456")
        }
        AppContainer.install(container)
        val s = ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
        fun enterPin() {
            rule.waitForNode(hasText("输入密码"))
            for (ch in "123456") rule.onNode(tappable(ch.toString())).performClick()
        }
        enterPin()
        rule.openTab("预算")
        rule.waitForNode(budgetField("每月总预算") and hasText("6000"))
        rule.onNode(budgetField("每月总预算")).performTextClearance()
        rule.onNode(budgetField("每月总预算")).performTextInput("7000")

        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        now += 61_000
        s.moveToState(Lifecycle.State.RESUMED)
        rule.waitForNode(hasText("输入密码"))
        assertEquals(0, rule.onAllNodes(budgetField("每月总预算")).fetchSemanticsNodes().size)
        enterPin()
        rule.waitForNode(selectedTab("预算"))
        rule.waitForNode(budgetField("每月总预算") and hasText("7000"))
        assertEquals(Budgets(600_000), runBlocking { BudgetRepository(db).get() })
    }
}
