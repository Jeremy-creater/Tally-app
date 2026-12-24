package app.tally.core.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 通知来自哪个应用 → 账上标的来源。 */
class EntrySourceTest {
    private val wechat = "com.tencent.mm"
    private val alipay = "com.eg.android.AlipayGphone"

    // M41-01
    @Test
    fun `only the two payment apps themselves give a source`() {
        assertEquals(EntrySource.WECHAT, EntrySource.fromPackage(wechat))
        assertEquals(EntrySource.ALIPAY, EntrySource.fromPackage(alipay))
        for (other in listOf("", "com.example.bank", "$wechat.x", alipay.lowercase())) {
            assertNull(other, EntrySource.fromPackage(other))
        }
    }

    // R1: these names are what the database and backup files hold
    @Test
    fun `stored names are fixed`() {
        assertEquals(listOf("WECHAT", "ALIPAY"), EntrySource.entries.map { it.name })
    }
}
