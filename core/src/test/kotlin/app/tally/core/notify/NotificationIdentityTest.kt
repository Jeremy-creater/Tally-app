package app.tally.core.notify

import app.tally.core.notify.NotifySamples.A
import app.tally.core.notify.NotifySamples.W
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NotificationIdentityTest {

    /** 2026-12-08 12:00 Asia/Shanghai */
    private val t = 1_796_702_400_000L

    private data class Note(val pkg: String, val title: String, val amount: String, val text: String, val at: Long)

    private val notes = arbitrary {
        val pkg = Arb.element(W, A).bind()
        val title = Arb.element("微信支付", "支付宝", "交易提醒").bind()
        val cents = Arb.long(1L..1_000_000_000L).bind()
        val amount = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"
        val merchant = Arb.element("虚构超市", "测试面馆", "星星便利店").bind()
        Note(pkg, title, amount, "向${merchant}付款¥$amount", Arb.long(1L..4_000_000_000_000L).bind())
    }

    private fun key(n: Note, postTime: Long = n.at) = NotificationIdentity.key(n.pkg, n.title, n.text, n.at, postTime)

    // M32-01
    @Test
    fun `redelivery with other post time or prefixes gives the same key, and the key hides the content`() = runBlocking<Unit> {
        checkAll(1000, notes, Arb.long(0L..4_000_000_000_000L), Arb.int(1..999), Arb.element("", ": ", "：")) { n, post, count, sep ->
            val sender = if (sep.isEmpty()) "" else n.title + sep
            val expected = key(n)
            assertEquals(expected, key(n, post))
            assertEquals(expected, key(n.copy(text = "[${count}条]$sender${n.text}"), post))
            assertEquals(expected, key(n.copy(text = sender + n.text), post))
            assertFalse(expected.isEmpty())
            assertFalse(n.text in expected)
            assertFalse(n.title in expected)
            assertFalse(n.amount in expected)
        }
    }

    // M32-02
    @Test
    fun `changing any one field changes the key`() = runBlocking<Unit> {
        checkAll(1000, notes) { n ->
            val base = key(n)
            assertNotEquals(base, key(n.copy(pkg = n.pkg + "x")))
            assertNotEquals(base, key(n.copy(title = n.title + "x")))
            assertNotEquals(base, key(n.copy(text = n.text + "x")))
            assertNotEquals(base, NotificationIdentity.key(n.pkg, n.title, n.text, n.at + 1, n.at))
            assertNotEquals(base, NotificationIdentity.key(n.pkg, n.title, n.text, n.at - 1 + 2 * (if (n.at == 1L) 1 else 0), n.at))
        }
    }

    // M32-02
    @Test
    fun `fields do not run into each other`() {
        assertNotEquals(
            NotificationIdentity.key(W, "ab", "c", t, t),
            NotificationIdentity.key(W, "a", "bc", t, t),
        )
    }

    // M32-03：固定输入的固定摘要，算法变了旧记录就对不上，永远不改这个值
    @Test
    fun `a fixed input keeps its fixed digest`() {
        assertEquals(
            "858f83554429f115c695e3152a42660135a117bfa9abe3cd1354416c14b08a61",
            NotificationIdentity.key(W, "微信支付", "向星星便利店付款¥8.00", t, t + 5000),
        )
    }

    // M32-04
    @Test
    fun `without a usable when the post time identifies the notification`() {
        fun k(at: Long, post: Long) = NotificationIdentity.key(W, "微信支付", "已支付¥12.50", at, post)
        for (missing in listOf(0L, -1L)) {
            assertEquals(k(t, t + 9), k(missing, t))
            assertNotEquals(k(missing, t), k(missing, t + 1))
        }
        assertEquals(k(t, t), k(t, t + 1))
        assertNotEquals(k(1, t), k(0, t))
    }
}
