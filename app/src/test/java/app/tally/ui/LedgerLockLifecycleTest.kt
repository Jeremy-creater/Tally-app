package app.tally.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.ledger.LedgerType
import app.tally.core.lock.LedgerGate
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerHub
import app.tally.ledger.created
import app.tally.security.LedgerPinOutcome
import app.tally.security.PinAttempt
import java.time.Duration
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 投资账本密码的闸门接到真实的 MainActivity 和真实的 ProcessLifecycleOwner 上（F22，WI-12）。
 * 手机上 ProcessLifecycleOwner 由 androidx.startup 接上；Robolectric 不跑 androidx.startup，这里用它自己的初始化方法接上
 * （不是别的测试用的“转发”办法），所以它的 700 毫秒合并和 ON_START 的时机都是真的。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerLockLifecycleTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private lateinit var hub: LedgerHub
    private var a = 0L
    private var scenario: ActivityScenario<MainActivity>? = null

    /** 进程生命周期事件和选择器结果送到的先后。 */
    private val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val logger = LifecycleEventObserver { _, e ->
        if (e == Lifecycle.Event.ON_START || e == Lifecycle.Event.ON_STOP) log += "process ${e.name}"
    }

    /** 按生命周期登记的结果接收（像 registerForActivityResult）：界面没到 STARTED 时送来的结果会先存着。 */
    private var lifecycleAware: ActivityResultLauncher<Intent>? = null

    @Before
    fun setUp() {
        files.cleanUp()
        realProcessLifecycle()
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) {
                val owner = a as ComponentActivity
                lifecycleAware = owner.activityResultRegistry.register("probe-lifecycle", owner, ActivityResultContracts.StartActivityForResult()) {
                    log += "result"
                    hub.ledgerLock.ownLaunchReturned()
                }
            }
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        runBlocking {
            hub = files.start().hub
            hub.lockSettings.setPin("123456")
            hub.appLock.load()
            assertTrue(hub.appLock.unlockWithPin("123456"))
            a = created(hub.create(LedgerType.INVESTMENT, "我的投资"))
            hub.ledgerLock.load()
            assertEquals(LedgerPinOutcome.Done, hub.ledgerLock.enable(a, "246810", "246810"))
            hub.switchTo(a)
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        ProcessLifecycleOwner.get().lifecycle.removeObserver(logger)
        idle()
        files.cleanUp()
    }

    /**
     * 用 ProcessLifecycleOwner 自己的初始化（androidx.startup 在手机上调的就是它）接到这个测试的 Application 上。
     * 它是整个进程一个的对象：先把计数清回“刚启动”，免得上一个测试留下的状态让 ON_START 不发。
     */
    private fun realProcessLifecycle() {
        val plo = ProcessLifecycleOwner.get()
        fun set(name: String, value: Any) = plo.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(plo, value)
        set("startedCounter", 0); set("resumedCounter", 0); set("pauseSent", true); set("stopSent", true)
        ProcessLifecycleOwner::class.java.getMethod("init\$lifecycle_process", Context::class.java).invoke(null, app)
        plo.lifecycle.addObserver(logger)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

    private fun gate() = hub.ledgerLock.gate.value

    private fun unlock() = assertEquals(PinAttempt.Accepted, runBlocking { hub.ledgerLock.unlockWithPin("246810") })

    private fun launch(): ActivityScenario<MainActivity> =
        ActivityScenario.launch(MainActivity::class.java).also { scenario = it; idle() }

    /** 离开（最后一个界面停下，700 毫秒后进程 ON_STOP）。 */
    private fun leave(s: ActivityScenario<MainActivity>) {
        s.moveToState(Lifecycle.State.CREATED)
        idle()
    }

    private fun back(s: ActivityScenario<MainActivity>) {
        s.moveToState(Lifecycle.State.RESUMED)
        idle()
    }

    @Test
    fun `a fresh launch locks the ledger, re-creating the activity does not`() {
        unlock()
        val s = launch()
        assertEquals(LedgerGate.Locked(a), gate())
        unlock()
        s.recreate()
        idle()
        assertEquals(LedgerGate.Unlocked(a), gate())
        s.close()
        idle()
        launch()
        assertEquals(LedgerGate.Locked(a), gate())
    }

    @Test
    fun `a real process background and foreground re-locks, even with no time passing`() {
        val s = launch()
        unlock()
        log.clear()
        leave(s)
        back(s)
        assertEquals(listOf("process ON_STOP", "process ON_START"), log.toList())
        assertEquals(LedgerGate.Locked(a), gate())
    }

    private enum class Delivery { KeyedAfterReturn, KeyedWhileStopped, LifecycleAwareWhileStopped }

    /** 打标记、打开“系统选择器”、离开、带结果回来；返回事件先后。之后闸门应仍开着，下一轮普通进出照常上锁。 */
    private fun pickerReturn(delivery: Delivery): List<String> {
        val s = launch()
        unlock()
        var keyed: ActivityResultLauncher<Intent>? = null
        s.onActivity { act ->
            keyed = act.activityResultRegistry.register("probe-keyed", ActivityResultContracts.StartActivityForResult()) {
                log += "result"
                hub.ledgerLock.ownLaunchReturned()
            }
        }
        val launcher = if (delivery == Delivery.LifecycleAwareWhileStopped) checkNotNull(lifecycleAware) else checkNotNull(keyed)
        hub.ledgerLock.markOwnLaunch()
        var request: Intent? = null
        s.onActivity { act ->
            launcher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"))
            request = shadowOf(act).nextStartedActivityForResult?.intent
        }
        assertNotNull("没有打开选择器", request)
        log.clear()
        leave(s)
        val deliver = { s.onActivity { shadowOf(it).receiveResult(request, Activity.RESULT_OK, Intent()) } }
        if (delivery == Delivery.KeyedAfterReturn) {
            back(s); deliver()
        } else {
            deliver(); back(s)
        }
        idle()
        val order = log.toList()
        println("LedgerLockLifecycleTest $delivery order = $order")
        assertEquals("$delivery $order", 1, order.count { it == "result" })
        assertEquals("$delivery $order", listOf("process ON_STOP", "process ON_START"), order.filter { it != "result" })
        assertEquals("$delivery $order", LedgerGate.Unlocked(a), gate())
        log.clear()
        leave(s); back(s)
        assertEquals("$delivery: the next plain cycle", LedgerGate.Locked(a), gate())
        return order
    }

    @Test
    fun `returning from the app's own picker does not re-lock when the result comes after the foreground event`() {
        assertEquals(listOf("process ON_STOP", "process ON_START", "result"), pickerReturn(Delivery.KeyedAfterReturn))
    }

    @Test
    fun `returning from the app's own picker does not re-lock when the result comes before the foreground event`() {
        assertEquals(listOf("process ON_STOP", "result", "process ON_START"), pickerReturn(Delivery.KeyedWhileStopped))
    }

    @Test
    fun `a lifecycle-aware result held while stopped does not re-lock, whichever comes first`() {
        pickerReturn(Delivery.LifecycleAwareWhileStopped)
    }
}
