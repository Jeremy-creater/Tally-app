package app.tally.notify

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.data.inMemoryDb
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowNotificationListenerService

/** M36-06、M36-08：清单里声明的监听服务和权限；回到前台时给过使用权才请系统重新连接。 */
@RunWith(AndroidJUnit4::class)
class ListenerRebindTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = inMemoryDb()
    private val own = ComponentName(app.packageName, "app.tally.notify.PaymentNotificationListener")

    @Before
    fun reset() = ShadowNotificationListenerService.reset()

    @After
    fun close() {
        AppContainer.install(null)
        db.close()
    }

    private fun grant(value: String?) =
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", value)

    @Test
    fun `access is read from the system setting and only then is a rebind requested`() {
        for (setting in listOf(null, "", "com.example/com.example.Listener", "app.tally/app.tally.notify.PaymentNotificationListener")) {
            grant(setting)
            assertEquals("$setting", false, ListenerAccess.isGranted(app))
            assertEquals("$setting", false, ListenerAccess.rebindIfGranted(app))
        }
        assertEquals(0, ShadowNotificationListenerService.getRebindRequestCount())

        grant("com.example/com.example.Listener:${own.flattenToString()}")
        assertEquals(true, ListenerAccess.isGranted(app))
        assertEquals(true, ListenerAccess.rebindIfGranted(app))
        assertEquals(1, ShadowNotificationListenerService.getRebindRequestCount())
    }

    @Test
    fun `bringing the app to the foreground requests a rebind when access is granted`() {
        grant(own.flattenToString())
        AppContainer.install(AppContainer(db, clock = { UiFixture.now }, zone = UiFixture.zone))
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use {
            assertEquals(1, ShadowNotificationListenerService.getRebindRequestCount())
        }
    }

    @Test
    fun `a disconnected listener asks to be rebound only while access is granted`() {
        val service = Robolectric.buildService(PaymentNotificationListener::class.java).create().get()
        grant(null)
        service.onListenerDisconnected()
        assertEquals(0, ShadowNotificationListenerService.getRebindRequestCount())

        grant(own.flattenToString())
        service.onListenerDisconnected()
        assertEquals(1, ShadowNotificationListenerService.getRebindRequestCount())
    }

    @Test
    fun `the manifest declares one listener, bindable only by the system`() {
        val found = app.packageManager.queryIntentServices(
            Intent("android.service.notification.NotificationListenerService").setPackage(app.packageName),
            PackageManager.GET_META_DATA,
        )
        assertEquals(listOf(own.className), found.map { it.serviceInfo.name })
        assertEquals("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", found.single().serviceInfo.permission)
    }

    @Test
    fun `the requested permissions are exactly those of 0_2_0`() {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        assertEquals(
            setOf(
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                "android.permission.USE_BIOMETRIC",
                "android.permission.USE_FINGERPRINT",
                "app.tally.debug.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            ),
            info.requestedPermissions.orEmpty().toSet(),
        )
    }
}
