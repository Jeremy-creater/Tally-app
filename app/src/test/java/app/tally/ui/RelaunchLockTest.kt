package app.tally.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * FX-6：主界面关掉（finish）后重新打开，进程和容器还是同一个，也要重新解锁（从桌面小部件进来也一样）；
 * 转屏等重建不算重新打开，不上锁，但锁着的重建后仍然锁着。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class RelaunchLockTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone, pinHasher = hasher)
    private val scenarios = mutableListOf<ActivityScenario<MainActivity>>()
    private val controllers = mutableListOf<ActivityController<MainActivity>>()

    /** 同 AppLockTest：Robolectric 里由测试把界面的开始/停止转给 ProcessLifecycleOwner。 */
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

    /** 先关界面，再等数据库空下来，最后关库。 */
    @After
    fun close() {
        scenarios.forEach { it.close() }
        controllers.forEach { if (!it.get().isDestroyed) it.pause().stop().destroy() }
        runBlocking { db.withTransaction { } }
        AppContainer.install(null)
        db.close()
    }

    private val lockTitle = hasText("输入密码")
    private val home = homeTab
    private val record = tappable("保存")

    private fun count(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().size

    private fun assertAppears(what: String, matcher: SemanticsMatcher) {
        val found = try {
            rule.waitUntil(5_000) { count(matcher) > 0 }
            true
        } catch (e: ComposeTimeoutException) {
            false
        }
        assertTrue("没有出现：$what", found)
    }

    private fun enterPin() {
        for (ch in "123456") rule.onNode(tappable(ch.toString())).performClick()
    }

    private fun prepare(withLock: Boolean) {
        if (withLock) runBlocking { LockSettingsRepository(db, hasher).setPin("123456") }
        AppContainer.install(container)
    }

    private fun launch(intent: Intent = Intent(app, MainActivity::class.java)) =
        ActivityScenario.launch<MainActivity>(intent).also { scenarios += it }

    private fun launchAndUnlock(): ActivityScenario<MainActivity> {
        prepare(withLock = true)
        val s = launch()
        assertAppears("锁屏", lockTitle)
        enterPin()
        assertAppears("首页", home)
        return s
    }

    /** 用户把主界面关掉；进程（和 [container]）还在，过了几秒（远不到 60 秒）。 */
    private fun finishActivity(s: ActivityScenario<MainActivity>) {
        s.onActivity { it.finish() }
        s.moveToState(Lifecycle.State.DESTROYED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(Lifecycle.State.DESTROYED, s.state)
        // 开着的 ActivityScenario 会把后面新开的界面也当成自己的，这里先关掉
        s.close()
        scenarios -= s
        now += 5_000
    }

    @Test
    fun `reopening after the activity was finished asks for the PIN again`() {
        finishActivity(launchAndUnlock())

        launch()
        assertAppears("锁屏", lockTitle)
        assertEquals(0, count(home))

        enterPin()
        assertAppears("首页", home)
    }

    @Test
    fun `widget entry after the activity was finished locks first, then opens the record screen`() {
        finishActivity(launchAndUnlock())

        launch(Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_RECORD))
        assertAppears("锁屏", lockTitle)
        assertEquals(0, count(record))
        assertEquals(0, count(home))

        enterPin()
        assertAppears("记账页", record)
    }

    @Test
    fun `a new instance created before the finished one is destroyed is locked too`() {
        prepare(withLock = true)
        val first = Robolectric.buildActivity(MainActivity::class.java).setup().also { controllers += it }
        assertAppears("锁屏", lockTitle)
        enterPin()
        assertAppears("首页", home)
        first.get().finish()
        first.pause()

        Robolectric.buildActivity(MainActivity::class.java).setup().also { controllers += it }
        assertAppears("锁屏", lockTitle)
        assertEquals(0, count(home))
    }

    @Test
    fun `recreate (rotation and the like) does not lock`() {
        val s = launchAndUnlock()
        s.recreate()
        assertAppears("首页", home)
        assertEquals(0, count(lockTitle))
    }

    @Test
    fun `a locked app stays locked across recreate`() {
        prepare(withLock = true)
        val s = launch()
        assertAppears("锁屏", lockTitle)
        s.recreate()
        assertAppears("锁屏", lockTitle)
        assertEquals(0, count(home))
    }

    @Test
    fun `with the lock off, reopening goes straight to home`() {
        prepare(withLock = false)
        val s = launch()
        assertAppears("首页", home)
        finishActivity(s)

        launch()
        assertAppears("首页", home)
        assertEquals(0, count(lockTitle))
    }
}
