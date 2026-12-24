package app.tally.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.lock.PinHasher
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.notify.ALIPAY
import app.tally.notify.notification
import app.tally.notify.posted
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

/** R6-13：报表开着时，通知直接记上的账马上算进去。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class ReportNotificationRefreshTest {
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

    @Test
    fun `an open report counts an automatically recorded payment`() {
        runBlocking {
            container.notifications.setEnabled(true)
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', ${db.category("购物").id}, 1)",
            )
        }
        rule.setContent { TallyApp(container) }
        rule.openTab("报表")
        rule.shows(total("0.00"))

        container.notificationIntake.receive(
            listOf(posted(ALIPAY, notification("支付宝", "你向虚构超市付款45.60元", UiFixture.now - 60_000))),
        )

        rule.shows(total("45.60"))
        rule.shows(texts("购物", "1笔 · 100%", "45.60"))
    }
}

/** R6-14：锁住时报表的记录列表一条都看不到；解锁后回到原来的列表。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class ReportListLockTest {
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
    fun `a locked record list shows nothing and returns after unlocking`() {
        runBlocking {
            LockSettingsRepository(db, hasher).setPin("123456")
            UiFixture.seedFDec(db)
        }
        AppContainer.install(container)
        val s = ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
        rule.shows(hasText("输入密码"))
        enterPin()
        rule.openTab("报表")
        rule.press(parentRow("餐饮"))
        rule.press(hasText("全部明细"))
        rule.rowsAre("list-row", "-30.00", "-25.00", "-19.99")

        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        now += 61_000
        s.moveToState(Lifecycle.State.RESUMED)
        rule.shows(hasText("输入密码"))
        assertEquals(0, rule.matches(hasTestTag("list-row")))
        assertEquals(0, rule.matches(hasText("-30.00")))
        enterPin()
        rule.rowsAre("list-row", "-30.00", "-25.00", "-19.99")
    }
}
