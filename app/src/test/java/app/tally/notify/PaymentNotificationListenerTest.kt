package app.tally.notify

import android.app.Notification
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.text.SpannableString
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.data.IncomingNotification
import app.tally.data.NotificationRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.data.noonOf
import app.tally.security.LockGate
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog

/** 通知监听服务：系统的通知对象进来，查数据库看结果。系统投递是假的，其余都是真的。全部假数据。 */
@RunWith(AndroidJUnit4::class)
class PaymentNotificationListenerTest {
    private val t = noonOf("2026-12-08")
    private val db = inMemoryDb()
    private val container = AppContainer(db, clock = { t + 60_000 }, zone = UiFixture.zone)
    private lateinit var service: PaymentNotificationListener

    @Before
    fun start() = runBlocking {
        AppContainer.install(container)
        // 开关在这些假通知之前就开着（重新连接时只补记开启之后的）
        NotificationRepository(db) { t - 60_000 }.setEnabled(true)
        service = Robolectric.buildService(PaymentNotificationListener::class.java).create().get()
    }

    @After
    fun close() {
        runBlocking { container.notificationIntake.awaitIdle() }
        AppContainer.install(null)
        db.close()
    }

    private fun idle() = runBlocking { container.notificationIntake.awaitIdle() }

    private fun post(sbn: StatusBarNotification) {
        service.onNotificationPosted(sbn)
        idle()
    }

    private fun pending() = runBlocking { db.notificationDao().pending() }
    private fun unrecognized() = runBlocking { db.notificationDao().unrecognized() }
    private fun seen() = runBlocking { db.notificationDao().seenAll() }
    private fun rowCount() = pending().size + unrecognized().size + seen().size + runBlocking { db.entryDao().count() }
    private fun sql(statement: String) = db.openHelper.writableDatabase.execSQL(statement)
    private val changes get() = container.notificationIntake.changes.value

    private val paid = notification("微信支付", "已支付¥12.50", t)

    // M36-01
    @Test
    fun `a real payment notification becomes one pending item dated at its own time`() {
        post(posted(WECHAT, paid, postTime = t + 5000))
        val row = pending().single()
        assertEquals(listOf<Any>(1250L, "", t, EntryType.EXPENSE), listOf<Any>(row.cents, row.merchant, row.occurredAt, row.type))

        post(posted(ALIPAY, notification("支付宝", "你向虚构超市付款45.60元", t + 1)))
        assertEquals(listOf(4560L, 1250L), pending().map { it.cents })
    }

    // M36-01
    @Test
    fun `styled text is read, and surrounding blanks and newlines are trimmed`() {
        post(posted(WECHAT, notification(SpannableString("微信支付"), SpannableString("已支付¥1.00"), t)))
        post(posted(WECHAT, notification(" 微信支付\n", "\n 向星星便利店付款¥8.00 \r\n", t + 1)))
        post(posted(WECHAT, notification("微信支付", "已支付", t + 2, bigText = "\n已支付¥3.00\n")))
        assertEquals(listOf(300L to "", 800L to "星星便利店", 100L to ""), pending().map { it.cents to it.merchant })
        assertEquals(0, unrecognized().size)
    }

    // M36-02
    @Test
    fun `big text wins when present and blank big text falls back to the text`() {
        post(posted(WECHAT, notification("微信支付", "已支付", t, bigText = "已支付¥12.50")))
        post(posted(WECHAT, notification("微信支付", "已支付¥7.00", t + 1, bigText = "  ")))
        assertEquals(listOf(700L, 1250L), pending().map { it.cents })
    }

    // M36-02
    @Test
    fun `another app's notification is dropped without being opened`() {
        var opened = 0
        val n = notification("微信支付", "已支付¥12.50", t)
        assertNull(NotificationReader.read("com.example.chat", t) { opened++; n })
        assertEquals(0, opened)
        assertEquals(IncomingNotification(WECHAT, "微信支付", "已支付¥12.50", t, t + 9), NotificationReader.read(WECHAT, t + 9) { opened++; n })
        assertTrue(opened > 0)

        post(posted("com.example.chat", n))
        assertEquals(0, rowCount())
        assertEquals(0, changes)
    }

    // M36-02
    @Test
    fun `a group summary is skipped and its child is processed`() {
        post(posted(WECHAT, notification("微信支付", "已支付¥12.50", t, flags = Notification.FLAG_GROUP_SUMMARY), id = 1))
        assertEquals(0, rowCount())
        post(posted(WECHAT, paid, id = 2))
        assertEquals(1, pending().size)
    }

    // M36-03
    @Test
    fun `connecting processes what is already shown, once, however often it is delivered`() {
        val active = listOf(
            posted(WECHAT, paid, id = 1),
            posted(WECHAT, notification("张三", "我已支付¥20.00", t), id = 2),
            posted(WECHAT, notification("微信支付", "零钱余额¥356.20", t), id = 3),
        )
        for (sbn in active) shadowOf(service).addActiveNotification(sbn)

        service.onListenerConnected()
        idle()
        service.onListenerConnected()
        idle()
        assertEquals(1, pending().size)
        assertEquals(1, unrecognized().size)
        assertEquals(2, seen().size)
        val after = changes

        post(posted(WECHAT, paid, id = 41, postTime = t + 9000))
        post(posted(WECHAT, notification("微信支付", "零钱余额¥356.20", t), id = 43))
        assertEquals(1, pending().size)
        assertEquals(1, unrecognized().size)
        assertEquals("nothing new, no refresh", after, changes)
    }

    // M36-03
    @Test
    fun `with the switch off connecting and posting write nothing`() {
        runBlocking { container.notifications.setEnabled(false) }
        shadowOf(service).addActiveNotification(posted(WECHAT, paid))
        service.onListenerConnected()
        idle()
        post(posted(WECHAT, paid))
        assertEquals(0, rowCount())
        assertEquals(0, changes)
    }

    // 开着的页面靠这个信号刷新
    @Test
    fun `the change signal moves for pending, unrecognized and auto entry only`(): Unit = runBlocking {
        sql("INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', ${db.category("购物").id}, 1)")
        assertEquals(0, changes)
        post(posted(WECHAT, paid))
        assertEquals(1, changes)
        post(posted(WECHAT, notification("微信支付", "零钱余额¥356.20", t)))
        assertEquals(2, changes)
        post(posted(ALIPAY, notification("支付宝", "你向虚构超市付款45.60元", t)))
        assertEquals(1, db.entryDao().count())
        assertEquals(3, changes)
        post(posted(WECHAT, notification("张三", "晚上吃什么", t)))
        post(posted(WECHAT, paid))
        assertEquals(3, changes)
    }

    // M36-04
    @Test
    fun `malformed notifications are ignored and the next good one is processed`() {
        val noExtras = notification("微信支付", "已支付¥1.00", t).also { it.extras = null }
        val numbers = Notification().apply {
            extras.putInt(Notification.EXTRA_TITLE, 5)
            extras.putBundle(Notification.EXTRA_TEXT, Bundle())
        }
        val numberText = notification("微信支付", null, t).also { it.extras.putInt(Notification.EXTRA_TEXT, 7) }
        val bad = listOf(noExtras, notification(null, "已支付¥1.00", t), notification("微信支付", null, t), numbers, numberText)
        for (n in bad) post(posted(WECHAT, n))
        service.onNotificationPosted(null)
        idle()
        assertEquals(0, rowCount())

        post(posted(WECHAT, paid))
        assertEquals(1, pending().size)
    }

    // M36-04
    @Test
    fun `a database failure does not escape the service and a redelivery succeeds later`() {
        sql("CREATE TRIGGER boom BEFORE INSERT ON pending_payment BEGIN SELECT RAISE(ABORT, 'boom'); END")
        post(posted(WECHAT, paid))
        assertEquals(0, rowCount())
        assertEquals(0, changes)
        sql("DROP TRIGGER boom")
        post(posted(WECHAT, paid))
        assertEquals(1, pending().size)
    }

    // M36-05
    @Test
    fun `it works while the app is locked and logs nothing from the notifications`() {
        runBlocking {
            container.appLock.load()
            assertTrue(container.appLock.enable("123456"))
            container.appLock.onFreshLaunch()
        }
        assertEquals(LockGate.Locked, container.appLock.gate.value)
        ShadowLog.clear()
        post(posted(WECHAT, notification("微信支付", "向星星便利店付款¥98.76", t)))
        post(posted(WECHAT, notification("张三私聊", "还我 ¥54.32 机密内容", t)))
        sql("CREATE TRIGGER boom BEFORE INSERT ON pending_payment BEGIN SELECT RAISE(ABORT, 'boom'); END")
        post(posted(WECHAT, notification("微信支付", "向虚构面馆付款¥11.11", t + 1)))

        assertEquals(1, pending().size)
        val logged = ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg} ${it.throwable?.message}" }
        for (secret in listOf("星星便利店", "虚构面馆", "张三", "机密", "98.76", "54.32", "11.11", "9876", "付款")) {
            assertFalse(secret, logged.contains(secret))
        }
    }
}
