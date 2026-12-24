package app.tally.core.notify

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** 通知使用权有没有给本 App：读系统设置里那串“包名/类名:包名/类名”。以及哪些应用的通知值得看。 */
class NotificationAccessTest {
    private val pkg = "app.tally"
    private val cls = "app.tally.notify.PaymentNotificationListener"
    private val own = "$pkg/$cls"

    private fun granted(setting: String?) = NotificationAccess.isGranted(setting, pkg, cls)

    private val others = listOf(
        "app.tally.debug/$cls",
        "app.tall/$cls",
        "com.example.app.tally/$cls",
        "app.tally/app.tally.notify.OtherListener",
        "app.tally/${cls}Extra",
        "com.example.watch/com.example.watch.Listener",
        "app.tally",
        cls,
        "",
    )

    // M36-08
    @Test
    fun `granted exactly when our own component is one of the entries`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.list(Arb.element(others), 0..5), Arb.boolean(), Arb.int(0..5)) { list, include, at ->
            val entries = list.toMutableList()
            if (include) entries.add(at.coerceAtMost(entries.size), own)
            assertEquals(entries.toString(), include, granted(entries.joinToString(":")))
        }
    }

    // M36-08
    @Test
    fun `missing, empty and short written settings`() {
        assertEquals(false, granted(null))
        assertEquals(false, granted(""))
        assertEquals(false, granted(":::"))
        assertEquals(true, granted(own))
        assertEquals(true, granted("$pkg/.notify.PaymentNotificationListener"))
        assertEquals(false, granted("com.example/.notify.PaymentNotificationListener"))
    }

    // M36-02：只有微信和支付宝的通知值得读
    @Test
    fun `only WeChat and Alipay are payment sources`() {
        assertEquals(true, PaymentRecognizer.isPaymentSource("com.tencent.mm"))
        assertEquals(true, PaymentRecognizer.isPaymentSource("com.eg.android.AlipayGphone"))
        for (name in listOf("", "com.tencent.mmx", "com.tencent", "com.eg.android.alipaygphone", "com.example.chat", "app.tally")) {
            assertEquals(name, false, PaymentRecognizer.isPaymentSource(name))
        }
    }
}
