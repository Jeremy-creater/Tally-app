package app.tally.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.WindowManager
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.lock.PinHasher
import app.tally.data.inMemoryDb
import app.tally.security.LockSettingsRepository
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 真实的 MainActivity（注入内存数据库和假时钟）：防截屏、启动先锁、离开超过 60 秒回来要重新输密码、输错不放行。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class AppLockTest {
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
    private val home = homeTab

    private fun launch(withPin: String?): ActivityScenario<MainActivity> {
        if (withPin != null) runBlocking { LockSettingsRepository(db, hasher).setPin(withPin) }
        AppContainer.install(container)
        return ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
    }

    private fun ComposeTestRule.waitFor(matcher: SemanticsMatcher) =
        waitUntil(5_000) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeTestRule.enterPin(pin: String) {
        for (ch in pin) onNode(tappable(ch.toString())).performClick()
    }

    @Test
    fun `W11-18 MainActivity window is FLAG_SECURE`() {
        launch(withPin = null).onActivity { a ->
            assertNotEquals(0, a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    @Test
    fun `W11-20 wrong PIN shows 密码错误 and stays locked, right PIN opens home`() {
        launch(withPin = "123456")
        rule.waitFor(lockTitle)
        rule.onNode(home).assertDoesNotExist()

        rule.enterPin("000000")
        rule.waitFor(hasText("密码错误"))
        rule.onNode(lockTitle).assertExists()
        rule.onNode(home).assertDoesNotExist()

        rule.enterPin("123456")
        rule.waitFor(home)
        rule.onNode(lockTitle).assertDoesNotExist()
    }

    /** 解锁后切到后台（整个进程 ON_STOP），假时钟往前拨 [awayMs]，再回到前台。 */
    private fun leaveAndReturn(s: ActivityScenario<MainActivity>, awayMs: Long) {
        rule.waitFor(lockTitle)
        rule.enterPin("123456")
        rule.waitFor(home)
        s.moveToState(Lifecycle.State.CREATED)
        // ProcessLifecycleOwner 在最后一个界面停下约 700 毫秒后才发 ON_STOP
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        now += awayMs
        s.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    @Test
    fun `W11-19 away 61 s relocks`() {
        val s = launch(withPin = "123456")
        leaveAndReturn(s, 61_000)
        rule.waitFor(lockTitle)
        rule.onNode(home).assertDoesNotExist()
    }

    @Test
    fun `W11-19 away 59 s stays on home`() {
        val s = launch(withPin = "123456")
        leaveAndReturn(s, 59_000)
        rule.waitFor(home)
        rule.onNode(lockTitle).assertDoesNotExist()
    }
}

/** 设置里的“应用锁”开关：打开要设 6 位密码（输两次），关掉直接关；有忘记密码的提醒。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LockSetupFlowTest {
    @get:Rule
    val rule = createComposeRule()

    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)
    private val repo = LockSettingsRepository(db, hasher)

    @After
    fun close() = db.close()

    private val lockSwitch = hasText("启用应用锁") and isToggleable()

    private fun enterPin(pin: String) {
        for (ch in pin) rule.onNode(tappable(ch.toString())).performClick()
    }

    private fun openSettings() {
        rule.setContent { TallyApp(AppContainer(db, clock = { UiFixture.now }, zone = UiFixture.zone, pinHasher = hasher)) }
        rule.waitForNode(homeTab)
        rule.openTab("设置")
        rule.waitForNode(lockSwitch)
        rule.onNode(lockSwitch).performScrollTo()
    }

    @Test
    fun `turning the lock on asks for the PIN twice, mismatch is refused, match enables it`() {
        openSettings()
        rule.onNode(hasText("忘记密码只能清除应用数据，记录会丢失；请记好密码并定期备份。")).performScrollTo().assertExists()
        rule.onNode(lockSwitch).performScrollTo().assertIsOff().performClick()

        rule.waitForNode(hasText("设置 6 位密码"))
        enterPin("111111")
        rule.waitForNode(hasText("再输入一次"))
        enterPin("222222")
        rule.waitForNode(hasText("两次输入不一致"))
        assertFalse(runBlocking { repo.isEnabled() })

        enterPin("135790")
        rule.waitForNode(hasText("再输入一次"))
        enterPin("135790")
        rule.waitForNode(lockSwitch)
        rule.waitUntil(5_000) { runBlocking { repo.isEnabled() } }
        rule.onNode(lockSwitch).performScrollTo().assertIsOn()
        assertTrue(runBlocking { repo.verifyPin("135790") })
        // 刚设好密码时 App 仍是解锁的
        rule.onNode(hasText("输入密码")).assertDoesNotExist()

        rule.onNode(lockSwitch).performClick()
        rule.waitUntil(5_000) { !runBlocking { repo.isEnabled() } }
        rule.onNode(lockSwitch).assertIsOff()
    }

    @Test
    fun `cancelling PIN setup leaves the lock off`() {
        openSettings()
        rule.onNode(lockSwitch).performClick()
        rule.waitForNode(hasText("设置 6 位密码"))
        enterPin("12")
        rule.onNode(tappable("取消")).performClick()
        rule.waitForNode(lockSwitch)
        rule.onNode(lockSwitch).performScrollTo().assertIsOff()
        assertFalse(runBlocking { repo.isEnabled() })
    }
}
