package app.tally.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.lock.PinHasher
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.security.LockSettingsRepository
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** FX-4：锁住时搜索页、按标签页上的账一条都看不到；解锁后回到原来的页面。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class SearchAndTagLockTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone, pinHasher = hasher)
    private var scenario: ActivityScenario<MainActivity>? = null

    /**
     * 手机上 ProcessLifecycleOwner 由 androidx.startup 在进程启动时接到各个界面的生命周期上；
     * Robolectric 不跑这个启动步骤，它就一直停在 INITIALIZED。这里替它把界面的开始/停止转发给真正的
     * ProcessLifecycleOwner（只有一个界面，所以不需要它的 700 毫秒合并），App 注册在上面的观察者照常收到事件。
     */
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
        db.close()
    }

    private val lockTitle = hasText("输入密码")
    private val row = hasText("交通·打车") and hasText("-25.50")

    private fun waitFor(matcher: SemanticsMatcher) =
        rule.waitUntil(5_000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun enterPin() {
        for (ch in "123456") rule.onNode(tappable(ch.toString())).performClick()
    }

    private fun launchOn(item: String): ActivityScenario<MainActivity> {
        runBlocking {
            LockSettingsRepository(db, hasher).setPin("123456")
            EntryRepository(db, clock = { now }).add(
                ValidEntry(EntryType.EXPENSE, 2550, Currency.CNY, 2550, 1_000_000, db.category("打车").id, UiFixture.now, "机场打车", setOf("旅行")),
            )
        }
        AppContainer.install(container)
        val s = ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
        waitFor(lockTitle)
        enterPin()
        waitFor(homeTab)
        if (item == "搜索") rule.openSearch() else rule.openFromReport(item)
        return s
    }

    private fun assertLockHidesThenRestores(s: ActivityScenario<MainActivity>) {
        waitFor(row)
        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        now += 61_000
        s.moveToState(Lifecycle.State.RESUMED)
        waitFor(lockTitle)
        rule.onNode(row).assertDoesNotExist()
        enterPin()
        waitFor(row)
    }

    @Test
    fun `search results are hidden while locked and come back after unlocking`() {
        val s = launchOn("搜索")
        waitFor(hasSetTextAction())
        rule.onNode(hasSetTextAction()).performTextReplacement("打车")
        assertLockHidesThenRestores(s)
    }

    @Test
    fun `tag view is hidden while locked and comes back after unlocking`() {
        val s = launchOn("按标签")
        waitFor(tappable("旅行"))
        rule.onNode(tappable("旅行")).performClick()
        assertLockHidesThenRestores(s)
    }
}
