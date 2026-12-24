package app.tally.notify

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.inMemoryDb
import app.tally.data.noonOf
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationListenerService

/** 刚连上时系统给不出通知栏内容（抛异常或给空）：不能崩，之后照常收。 */
@RunWith(AndroidJUnit4::class)
@Config(shadows = [ListenerActiveFailureTest.NoActive::class])
class ListenerActiveFailureTest {
    @Implements(NotificationListenerService::class)
    class NoActive : ShadowNotificationListenerService() {
        @Implementation
        override fun getActiveNotifications(keys: Array<String>?, trim: Int): Array<StatusBarNotification>? {
            calls++
            failure?.let { throw it }
            return null
        }

        companion object {
            var calls = 0
            var failure: RuntimeException? = null
        }
    }

    private val t = noonOf("2026-12-08")
    private val db = inMemoryDb()
    private val container = AppContainer(db, clock = { t }, zone = UiFixture.zone)

    @Before
    fun start() {
        NoActive.calls = 0
        NoActive.failure = null
        AppContainer.install(container)
        runBlocking { container.notifications.setEnabled(true) }
    }

    @After
    fun close() {
        runBlocking { container.notificationIntake.awaitIdle() }
        AppContainer.install(null)
        db.close()
    }

    private fun connectThenPost() {
        val service = Robolectric.buildService(PaymentNotificationListener::class.java).create().get()
        service.onListenerConnected()
        assertEquals(1, NoActive.calls)
        service.onNotificationPosted(posted(WECHAT, notification("微信支付", "已支付¥1.00", t)))
        runBlocking { container.notificationIntake.awaitIdle() }
        assertEquals(1, runBlocking { db.notificationDao().pendingCount() })
    }

    @Test
    fun `a throwing activeNotifications does not crash`() {
        NoActive.failure = SecurityException("disconnected")
        connectThenPost()
    }

    @Test
    fun `a null activeNotifications does not crash`() = connectThenPost()
}
