package app.tally.recurring

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.money.Currency
import app.tally.data.entryDays
import app.tally.data.insertRule
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** M28-04..06、M28-08：各种广播触发补记和定闹钟；通知不带账目内容；没有通知权限照常记账。 */
@RunWith(AndroidJUnit4::class)
class RecurringReceiverTest : RecurringAutomationTestBase() {
    private val actions = listOf(
        "app.tally.action.RECURRING_ALARM",
        "android.intent.action.BOOT_COMPLETED",
        "android.intent.action.MY_PACKAGE_REPLACED",
        "android.intent.action.TIME_SET",
        "android.intent.action.TIMEZONE_CHANGED",
    )

    private fun dueToday() = runBlocking { db.insertRule("2026-12-08", note = "SECRET", category = "车贷") }

    private fun days() = runBlocking { db.entryDays() }

    private fun checkOneAction(action: String) {
        dueToday()
        broadcast(action)
        assertEquals(listOf("2026-12-08"), days())
        assertEquals(listOf(nineOn("2027-01-08")), alarms())
    }

    @Test
    fun `the alarm records what is due and sets the next alarm`() = checkOneAction(actions[0])

    @Test
    fun `boot records what is due and sets the next alarm`() = checkOneAction(actions[1])

    @Test
    fun `an app update records what is due and sets the next alarm`() = checkOneAction(actions[2])

    @Test
    fun `a clock change records what is due and sets the next alarm`() = checkOneAction(actions[3])

    @Test
    fun `a time zone change records what is due and sets the next alarm`() = checkOneAction(actions[4])

    @Test
    fun `all triggers one after another still give one entry, one alarm and one notification`() {
        dueToday()
        actions.forEach(::broadcast)
        assertEquals(listOf("2026-12-08"), days())
        assertEquals(listOf(nineOn("2027-01-08")), alarms())
        assertEquals(listOf("已自动记 1 笔周期账"), texts())
    }

    @Test
    fun `the alarm can ring while the phone dozes and is not an exact alarm`() {
        dueToday()
        broadcast(actions[0])
        val alarm = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single()
        assertTrue(alarm.isAllowWhileIdle)
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
    }

    @Test
    fun `after a time zone change the alarm is at nine in the new zone`() {
        runBlocking { db.insertRule("2026-12-15") }
        alarmZone = ZoneId.of("America/New_York")
        broadcast("android.intent.action.TIMEZONE_CHANGED")
        assertEquals(listOf(nineOn("2026-12-15", ZoneId.of("America/New_York"))), alarms())
    }

    @Test
    fun `an unrelated action does nothing`() {
        dueToday()
        app.sendBroadcast(Intent("app.tally.action.SOMETHING_ELSE").setClass(app, RecurringReceiver::class.java))
        settle()
        assertEquals(emptyList<String>(), days())
        assertEquals(emptyList<Long>(), alarms())
        assertEquals(0, notifications().size)
    }

    @Test
    fun `the receiver is declared for each system broadcast and is not exported`() {
        for (action in actions.drop(1)) {
            val found = app.packageManager.queryBroadcastReceivers(Intent(action).setPackage(app.packageName), 0)
            assertEquals(action, listOf(RecurringReceiver::class.java.name), found.map { it.activityInfo.name })
        }
        val info = app.packageManager.getReceiverInfo(ComponentName(app, RecurringReceiver::class.java), 0)
        assertFalse(info.exported)
    }

    @Test
    fun `the notification carries no amount, category or note`() {
        dueToday()
        broadcast(actions[0])
        val n = notifications().single()
        assertEquals("已自动记 1 笔周期账", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        @Suppress("DEPRECATION")
        val everything = n.extras.keySet().joinToString { "${n.extras.get(it)}" } + " ${n.tickerText}"
        for (secret in listOf("SECRET", "车贷", "交通", "3000", "3,000", "300000", "¥")) {
            assertFalse("$secret in $everything", everything.contains(secret))
        }
    }

    @Test
    fun `tapping the notification opens the app's main screen with an unchangeable intent`() {
        dueToday()
        broadcast(actions[0])
        val pending = shadowOf(notifications().single().contentIntent)
        assertTrue(pending.isActivityIntent)
        assertEquals(ComponentName(app, MainActivity::class.java), pending.savedIntent.component)
        assertNull(pending.savedIntent.action)
        assertNotEquals(0, pending.flags and android.app.PendingIntent.FLAG_IMMUTABLE)
    }

    @Test
    fun `nothing is announced when nothing was recorded`() {
        runBlocking { db.insertRule("2026-12-15") }
        broadcast(actions[0])
        assertEquals(listOf(nineOn("2026-12-15")), alarms())
        assertEquals(0, notifications().size)
    }

    @Test
    fun `a missing rate is announced and tried again tomorrow`() {
        runBlocking { db.insertRule("2026-12-08", currency = Currency.USD, note = "SECRET") }
        broadcast(actions[0])
        assertEquals(emptyList<String>(), days())
        assertEquals(listOf("有周期账缺汇率"), texts())
        assertEquals(listOf(nineOn("2026-12-09")), alarms())
    }

    @Test
    fun `without notification permission the entry is still recorded and the alarm set`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        dueToday()
        broadcast(actions[0])
        assertEquals(listOf("2026-12-08"), days())
        assertEquals(listOf(nineOn("2027-01-08")), alarms())
        assertEquals(0, notifications().size)
    }

    @Test
    fun `notification permission is asked for only on the first rule while not granted`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(Manifest.permission.POST_NOTIFICATIONS, NotificationPermission.toRequest(app, firstRule = true))
        assertNull(NotificationPermission.toRequest(app, firstRule = false))
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertNull(NotificationPermission.toRequest(app, firstRule = true))
    }

    @Test
    fun `the app asks for exactly the two new permissions besides the earlier ones`() {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        assertEquals(
            setOf(
                "android.permission.USE_BIOMETRIC",
                "android.permission.USE_FINGERPRINT",
                "app.tally.debug.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.RECEIVE_BOOT_COMPLETED",
            ),
            info.requestedPermissions.orEmpty().toSet(),
        )
    }
}
