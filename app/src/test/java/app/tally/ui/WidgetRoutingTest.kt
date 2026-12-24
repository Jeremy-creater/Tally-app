package app.tally.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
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
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * 小部件点进来（带 app.tally.action.RECORD）：直接到记账页；开着应用锁时先锁屏，解锁后仍是记账页。
 * App 已经开着时再点小部件，也要切到记账页。用真实的 MainActivity（注入内存数据库和假时钟）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class WidgetRoutingTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone, pinHasher = hasher)
    private var scenario: ActivityScenario<MainActivity>? = null
    private var controller: ActivityController<MainActivity>? = null

    /** 同 AppLockTest：Robolectric 不跑 androidx.startup，替它把界面的开始/停止转发给 ProcessLifecycleOwner。 */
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
        db.close()
    }

    private val record = tappable("保存")
    private val home = homeTab
    private val lockTitle = hasText("输入密码")

    private fun recordIntent() = Intent(app, MainActivity::class.java).setAction(RECORD_ACTION)

    private fun prepare(withPin: String?) {
        if (withPin != null) runBlocking { LockSettingsRepository(db, hasher).setPin(withPin) }
        AppContainer.install(container)
    }

    private fun launch(intent: Intent, withPin: String? = null): ActivityScenario<MainActivity> {
        prepare(withPin)
        return ActivityScenario.launch<MainActivity>(intent).also { scenario = it }
    }

    private fun ComposeTestRule.waitFor(matcher: SemanticsMatcher) =
        waitUntil(5_000) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeTestRule.enterPin(pin: String) {
        for (ch in pin) onNode(tappable(ch.toString())).performClick()
    }

    @Test
    fun `W12-03 launching with RECORD and no lock opens the record screen`() {
        launch(recordIntent())
        rule.waitFor(record)
        rule.onNode(home).assertDoesNotExist()
    }

    @Test
    fun `W12-03 launching without the action opens home`() {
        launch(Intent(app, MainActivity::class.java))
        rule.waitFor(home)
        rule.onNode(record).assertDoesNotExist()
    }

    @Test
    fun `W12-04 with the lock on, RECORD shows the lock first and the record screen after the PIN`() {
        launch(recordIntent(), withPin = "123456")
        rule.waitFor(lockTitle)
        rule.onNode(record).assertDoesNotExist()
        rule.onNode(home).assertDoesNotExist()

        rule.enterPin("123456")
        rule.waitFor(record)
        rule.onNode(lockTitle).assertDoesNotExist()
        rule.onNode(home).assertDoesNotExist()
    }

    @Test
    fun `W12-03b app already open on home, a new RECORD intent switches to the record screen`() {
        prepare(withPin = null)
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        controller = c
        rule.waitFor(home)
        rule.onNode(record).assertDoesNotExist()

        c.newIntent(Intent(RECORD_ACTION))
        rule.waitFor(record)
        rule.onNode(home).assertDoesNotExist()
    }

    @Test
    fun `W12-03b with the lock on, away 61 s then a RECORD intent shows the lock first and record after the PIN`() {
        prepare(withPin = "123456")
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        controller = c
        rule.waitFor(lockTitle)
        rule.enterPin("123456")
        rule.waitFor(home)

        c.pause().stop()
        // ProcessLifecycleOwner 在最后一个界面停下约 700 毫秒后才发 ON_STOP
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        now += 61_000
        c.restart()
        c.newIntent(Intent(RECORD_ACTION))
        c.resume()
        rule.waitForIdle()

        rule.waitFor(lockTitle)
        rule.onNode(record).assertDoesNotExist()
        rule.onNode(home).assertDoesNotExist()

        rule.enterPin("123456")
        rule.waitFor(record)
        rule.onNode(lockTitle).assertDoesNotExist()
        rule.onNode(home).assertDoesNotExist()
    }

    private companion object {
        const val RECORD_ACTION = "app.tally.action.RECORD"
    }
}
