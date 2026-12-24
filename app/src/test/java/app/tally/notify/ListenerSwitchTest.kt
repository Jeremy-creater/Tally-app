package app.tally.notify

import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.NotificationRepository
import app.tally.data.inMemoryDb
import app.tally.data.noonOf
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** F10-14：关着时不读内容；开启之前就停在通知栏里的，重新连接时不补记。全部假数据。 */
@RunWith(AndroidJUnit4::class)
class ListenerSwitchTest {
    private val t = noonOf("2026-12-08")
    private var now = t
    private val db = inMemoryDb()
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone)
    private lateinit var service: PaymentNotificationListener

    @Before
    fun start() {
        AppContainer.install(container)
        service = Robolectric.buildService(PaymentNotificationListener::class.java).create().get()
    }

    @After
    fun close() {
        idle()
        AppContainer.install(null)
        db.close()
    }

    /** 记下有没有人读过这段文字。 */
    private class Watched(private val value: String) : CharSequence {
        var reads = 0
        override val length: Int get() = value.length.also { reads++ }
        override fun get(index: Int): Char = value[index].also { reads++ }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = value.subSequence(startIndex, endIndex).also { reads++ }
        override fun toString(): String = value.also { reads++ }
    }

    /** 一读就出错的文字。 */
    private object Broken : CharSequence {
        override val length: Int get() = error("broken")
        override fun get(index: Int): Char = error("broken")
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = error("broken")
        override fun toString(): String = error("broken")
    }

    private fun idle() = runBlocking { container.notificationIntake.awaitIdle() }
    private fun switch(on: Boolean, at: Long) {
        now = at
        runBlocking { container.notifications.setEnabled(on) }
    }

    private fun paid(yuan: Int, at: Long, postTime: Long = at, id: Int = yuan): StatusBarNotification =
        posted(WECHAT, notification("微信支付", "已支付¥$yuan.00", at), id = id, postTime = postTime)

    private fun reconnect(vararg active: StatusBarNotification) {
        for (sbn in active) shadowOf(service).addActiveNotification(sbn)
        service.onListenerConnected()
        idle()
    }

    private fun live(sbn: StatusBarNotification) {
        service.onNotificationPosted(sbn)
        idle()
    }

    private fun recorded() = runBlocking { db.notificationDao().pending() }.map { it.cents / 100 }.sorted()

    @Test
    fun `with the switch off neither title nor text is read`() {
        val title = Watched("微信支付")
        val text = Watched("已支付¥12.00")
        val sbn = posted(WECHAT, notification(title, text, t))

        live(sbn)
        reconnect(sbn)
        assertEquals(0 to 0, title.reads to text.reads)
        assertEquals(emptyList<Long>(), recorded())

        switch(true, at = t - 1)
        live(sbn)
        assertTrue(title.reads > 0 && text.reads > 0)
        assertEquals(listOf(12L), recorded())
    }

    @Test
    fun `reconnecting skips what was shown before the switch was turned on`() {
        switch(true, at = t)
        reconnect(
            paid(1, at = t - 1),
            paid(2, at = t),
            paid(3, at = t + 1),
            paid(4, at = 0, postTime = t - 1),
            paid(5, at = 0, postTime = t + 2),
        )
        assertEquals(listOf(2L, 3L, 5L), recorded())
    }

    @Test
    fun `a live post is recorded even when its time is before the switch was turned on`() {
        switch(true, at = t)
        live(paid(1, at = t - 60_000))
        assertEquals(listOf(1L), recorded())
    }

    @Test
    fun `turning the switch on again moves the line, saving it while already on does not`() {
        switch(true, at = t)
        switch(true, at = t + 100)
        reconnect(paid(1, at = t + 50))
        assertEquals(listOf(1L), recorded())

        switch(false, at = t + 200)
        switch(true, at = t + 300)
        reconnect(paid(2, at = t + 250), paid(3, at = t + 350))
        assertEquals(listOf(1L, 3L), recorded())
        assertEquals("${t + 300}", runBlocking { db.settingDao().get("auto.enabledAt") })
    }

    @Test
    fun `a switch saved without a time filters nothing`() {
        runBlocking { db.settingDao().put(NotificationRepository.ENABLED_KEY, "true") }
        reconnect(paid(1, at = t - 86_400_000))
        assertEquals(listOf(1L), recorded())
    }

    @Test
    fun `one notification that cannot be read does not stop the rest of the batch`() {
        switch(true, at = t - 1)
        reconnect(posted(WECHAT, notification("微信支付", Broken, t), id = 1), paid(2, at = t, id = 2))
        assertEquals(listOf(2L), recorded())
    }
}
