package app.tally.ui

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.inMemoryDb
import app.tally.data.insertRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 周期账页“通知没开”旁边的“开启通知”按钮（Android 15）。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class RecurringEnableNotificationsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val db = inMemoryDb()
    private val permission = Manifest.permission.POST_NOTIFICATIONS
    private val hint = hasText("通知没开", substring = true)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun press(text: String) {
        rule.waitForNode(tappable(text))
        rule.onNode(tappable(text)).performClick()
    }

    private fun openList() {
        runBlocking { db.insertRule(start = "2026-12-15") }
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openFromSettings("周期账")
        rule.waitForNode(hint)
    }

    private fun rationale(show: Boolean) = shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(permission, show)

    private fun requested() = shadowOf(rule.activity).lastRequestedPermission

    private fun pressEnable() {
        press("开启通知")
        rule.waitForIdle()
        // Robolectric 把权限申请框也记成“打开了一个页面”，先取走，后面只看系统设置有没有打开
        if (requested() != null) {
            assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(app).nextStartedActivity?.action)
        }
    }

    private fun answer(result: Int) {
        val request = requested()
        assertEquals(listOf(permission), request.requestedPermissions.toList())
        rule.runOnUiThread {
            rule.activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, intArrayOf(result))
        }
        rule.waitForIdle()
    }

    private fun startedSettings(): Intent? = shadowOf(app).nextStartedActivity

    private fun assertOpenedSettings() {
        val intent = startedSettings()
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, intent?.action)
        assertEquals(app.packageName, intent?.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun `the button asks for the permission and the hint goes once allowed`() {
        shadowOf(app).denyPermissions(permission)
        openList()
        assertNull(requested())
        pressEnable()
        shadowOf(app).grantPermissions(permission)
        answer(PackageManager.PERMISSION_GRANTED)
        rule.waitUntil(5_000) { rule.onAllNodes(hint).fetchSemanticsNodes().isEmpty() }
        assertNull(startedSettings())
    }

    @Test
    fun `a first refusal is respected`() {
        shadowOf(app).denyPermissions(permission)
        rationale(false)
        openList()
        pressEnable()
        rationale(true)
        answer(PackageManager.PERMISSION_DENIED)
        assertNull(startedSettings())
    }

    @Test
    fun `a second refusal is respected`() {
        shadowOf(app).denyPermissions(permission)
        rationale(true)
        openList()
        pressEnable()
        rationale(false)
        answer(PackageManager.PERMISSION_DENIED)
        assertNull(startedSettings())
    }

    @Test
    fun `when the system will not prompt the notification settings open`() {
        shadowOf(app).denyPermissions(permission)
        rationale(false)
        openList()
        pressEnable()
        answer(PackageManager.PERMISSION_DENIED)
        assertOpenedSettings()
    }

    @Test
    fun `with the permission held but notifications switched off the settings open directly`() {
        shadowOf(app).grantPermissions(permission)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        openList()
        pressEnable()
        assertNull(requested())
        assertOpenedSettings()
    }
}
