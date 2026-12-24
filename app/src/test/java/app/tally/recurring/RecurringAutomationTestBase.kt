package app.tally.recurring

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import app.tally.core.lock.PinHasher
import app.tally.data.inMemoryDb
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.robolectric.Shadows.shadowOf

/** 周期账后台部分测试共用：真实数据库、固定时钟（2026-12-08 10:00 上海），闹钟和通知用 Robolectric 的影子。 */
abstract class RecurringAutomationTestBase {
    protected val app: Application = ApplicationProvider.getApplicationContext()
    protected val db = inMemoryDb()
    protected var now = UiFixture.now
    protected var alarmZone: ZoneId = UiFixture.zone
    protected val container = AppContainer(
        db,
        clock = { now },
        zone = UiFixture.zone,
        pinHasher = PinHasher(1000),
        appContext = app,
        alarmZone = { alarmZone },
    )
    protected val automation: RecurringAutomation get() = requireNotNull(container.automation)

    @Before
    fun installContainer() {
        AppContainer.install(container)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** 先等后台补记做完，再等数据库空下来，最后关库。 */
    @After
    fun closeDatabase() {
        settle()
        AppContainer.install(null)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    protected fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        runBlocking { automation.awaitIdle() }
    }

    protected fun broadcast(action: String) {
        app.sendBroadcast(Intent(action).setPackage(app.packageName))
        settle()
    }

    /** 现在定着的闹钟时间（毫秒）。 */
    protected fun alarms(): List<Long> =
        shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.map { it.triggerAtMs }

    protected fun notifications(): List<Notification> =
        shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    protected fun texts(): List<String> = notifications().map { it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() }

    protected fun nineOn(date: String, zone: ZoneId = UiFixture.zone): Long =
        LocalDateTime.parse("${date}T09:00").atZone(zone).toInstant().toEpochMilli()
}
