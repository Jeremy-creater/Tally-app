package app.tally.ui

import android.content.ComponentName
import android.provider.Settings
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.notify.PaymentNotificationListener
import app.tally.notify.WECHAT
import app.tally.notify.notification
import app.tally.notify.posted
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * “自动记账”页改的是“自动记账和小部件记到”那本的开关（M6-10.23，决策 12）：当前是旅行、目标是生活账本时，
 * 页面写着“记到：生活账本”，打开开关后付款通知记进生活账本，旅行一行不多。真文件、真 MainActivity、
 * 真监听服务（系统投递和通知使用权是假的），全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class AutoRecordTargetUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() {
        h.container?.let { c -> runBlocking { c.notificationIntake.awaitIdle() } }
        h.tearDown()
    }

    private val b = "ledger_2.db"
    private val switch = tappable("开启自动记账")

    private fun grantAccess() {
        val component = ComponentName(h.app, PaymentNotificationListener::class.java).flattenToString()
        Settings.Secure.putString(h.app.contentResolver, "enabled_notification_listeners", component)
    }

    private fun count(file: String, table: String) = h.files.count(file, table)

    @Test
    fun `M6-10_23 with B current and A the target, turning 自动记账 on records into A`() {
        val travel = h.create("旅行")
        assertEquals(2L, travel)
        h.switchTo(travel)
        runBlocking { checkNotNull(h.hub.registry).setTarget(1) }
        grantAccess()

        h.launch()
        h.see("旅行是当前账本", ledgerButton("旅行"))
        rule.openFromSettings("自动记账")
        h.see("开关", switch)
        h.see("记到哪本", hasText("记到：生活账本"))

        rule.onNode(switch).performScrollTo().performClick()
        h.until("生活账本的开关打开") { h.files.setting(TALLY, "auto.enabled") == "true" }
        assertNotEquals("旅行的开关不该被打开", "true", h.files.setting(b, "auto.enabled"))

        val service = Robolectric.buildService(PaymentNotificationListener::class.java).create().get()
        service.onNotificationPosted(posted(WECHAT, notification("微信支付", "已支付¥12.00", h.files.now)))
        runBlocking { checkNotNull(h.container).notificationIntake.awaitIdle() }

        val pending = h.files.raw(TALLY) { db ->
            db.rawQuery("SELECT cents FROM pending_payment", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getLong(0)) }
            }
        }
        assertEquals(listOf(1200L), pending)
        assertEquals(0, count(TALLY, "entry"))
        assertEquals(0, count(b, "pending_payment"))
        assertEquals(0, count(b, "entry"))
    }
}
