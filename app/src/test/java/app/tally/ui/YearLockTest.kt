package app.tally.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.lock.PinHasher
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

/** 锁住时报表“年”这一档一个字都看不到；解锁后回到原来的页面和年份。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class YearLockTest {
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
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private val lockTitle = hasText("输入密码")
    private val chart = hasTestTag("trend-bar")
    private val total = total("7.77")

    private fun waitFor(matcher: SemanticsMatcher) =
        rule.waitUntil(5_000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun enterPin() {
        for (ch in "123456") rule.onNode(tappable(ch.toString())).performClick()
    }

    @Test
    fun `the year report is hidden while locked and comes back after unlocking`() {
        runBlocking {
            LockSettingsRepository(db, hasher).setPin("123456")
            UiFixture.seedFDec(db)
        }
        AppContainer.install(container)
        val s = ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
        waitFor(lockTitle)
        rule.onAllNodes(chart).assertCountEquals(0)
        enterPin()
        waitFor(homeTab)
        rule.openTab("报表")
        rule.press(tier("年"))
        waitFor(chart)
        rule.press(nextPeriod)
        waitFor(total)

        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        now += 61_000
        s.moveToState(Lifecycle.State.RESUMED)
        waitFor(lockTitle)
        rule.onAllNodes(chart).assertCountEquals(0)
        rule.onNode(total).assertDoesNotExist()
        rule.onNode(hasText("2027年")).assertDoesNotExist()
        enterPin()
        waitFor(total)
        rule.onNode(hasText("2027年")).assertExists()
    }
}
