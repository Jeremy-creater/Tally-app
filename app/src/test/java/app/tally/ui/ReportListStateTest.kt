package app.tally.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollToNode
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
import app.tally.data.EntryRepository
import app.tally.data.TallyDatabase
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.security.LockSettingsRepository
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 30 笔支出（假数据）：1.00 到 30.00，列表一屏放不下。 */
private fun seedThirty(db: TallyDatabase) = runBlocking {
    val repo = EntryRepository(db, clock = { UiFixture.now })
    val category = db.category("三餐").id
    for (i in 1..30) {
        val cents = i * 100L
        repo.add(ValidEntry(EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, category, UiFixture.at(2026, 12, 2, 8, i), "", emptySet()))
    }
}

private fun listRow(amount: String): SemanticsMatcher = hasTestTag("list-row") and hasText(amount)

private fun ComposeTestRule.scrollTo(m: SemanticsMatcher) {
    shows(hasScrollAction())
    onNode(hasScrollAction()).performScrollToNode(m)
    waitForIdle()
}

private fun ComposeTestRule.openAllAndScrollDown() {
    shows(total("465.00"))
    scrollTo(tappable("查看全部"))
    press(tappable("查看全部"))
    shows(listRow("-30.00"))
    scrollTo(listRow("-1.00"))
    assertEquals(0, matches(listRow("-30.00")))
}

/** 停在列表底部：最后一笔看得见，第一笔不在屏幕上。 */
private fun ComposeTestRule.stillAtBottom() {
    shows(hasText("全部支出"))
    shows(hasTestTag("list-row"))
    waitForIdle()
    assertEquals("最后一笔还在屏幕上", 1, matches(listRow("-1.00")))
    assertEquals("没有跳回顶部", 0, matches(listRow("-30.00")))
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class ReportListScrollTest {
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

    private fun open() {
        seedThirty(db)
        rule.setContent { TallyApp(container) }
        rule.openTab("报表")
        rule.openAllAndScrollDown()
    }

    @Test
    fun `editing a record returns to the same place in the list`() {
        open()
        rule.press(listRow("-1.00"))
        rule.press(tappable("保存"))
        rule.stillAtBottom()
    }

    @Test
    fun `opening a list again starts at the top`() {
        open()
        rule.press(hasContentDescription("返回"))
        rule.scrollTo(tappable("查看全部"))
        rule.press(tappable("查看全部"))
        rule.shows(listRow("-30.00"))
        assertEquals(0, rule.matches(listRow("-1.00")))
    }
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class ReportListScrollLockTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone, pinHasher = hasher)
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun forwardActivityLifecycleToProcess() {
        val registry = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry
        val app = ApplicationProvider.getApplicationContext<Application>()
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

    private fun enterPin() {
        for (ch in "123456") rule.press(tappable(ch.toString()))
    }

    @Test
    fun `locking and unlocking keeps the place in the list`() {
        runBlocking { LockSettingsRepository(db, hasher).setPin("123456") }
        seedThirty(db)
        AppContainer.install(container)
        val s = ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
        rule.shows(hasText("输入密码"))
        enterPin()
        rule.openTab("报表")
        rule.openAllAndScrollDown()

        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        now += 61_000
        s.moveToState(Lifecycle.State.RESUMED)
        rule.shows(hasText("输入密码"))
        enterPin()
        rule.stillAtBottom()
    }
}
