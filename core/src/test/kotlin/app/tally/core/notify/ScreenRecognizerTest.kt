package app.tally.core.notify

import app.tally.core.entry.EntryType
import app.tally.core.notify.ScreenRecognition.BillDetail
import app.tally.core.notify.ScreenRecognition.Discard
import app.tally.core.notify.ScreenRecognition.PaymentSuccess
import app.tally.core.notify.ScreenRecognition.Unrecognized
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class ScreenRecognizerTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val alipay = "com.eg.android.AlipayGphone"
    private val wechat = "com.tencent.mm"

    /** 2026-03-10 12:00:00 北京时间。 */
    private val t = LocalDateTime.of(2026, 3, 10, 12, 0).toInstant(ZoneOffset.ofHours(8)).toEpochMilli()
    private val time = "2026-03-10 12:00:00"
    private val shop = "示例咖啡"

    private fun recognize(nodes: List<String>, pkg: String = alipay) = ScreenRecognizer.recognize(pkg, nodes, zone)

    private fun detail(amount: String, merchant: String = shop, paidAt: String = time) =
        listOf("账单详情", merchant, amount, "交易成功", "支付时间", paidAt)

    private fun success(amount: String) = listOf("支付成功", amount)

    private fun assertAll(expected: ScreenRecognition, vararg pages: List<String>) =
        assertEquals(pages.map { it to expected }, pages.map { it to recognize(it) })

    private fun assertNotAPayment(vararg pages: List<String>) {
        pages.forEach {
            val result = recognize(it)
            assertTrue("$it -> $result", result !is PaymentSuccess && result !is BillDetail)
        }
    }

    // R-01
    @Test
    fun `an expense detail page gives type, cents, merchant and time`() {
        assertEquals(BillDetail(EntryType.EXPENSE, 1250, shop, t), recognize(detail("-12.50")))
    }

    // R-02
    @Test
    fun `income with separators and the time label in the same node`() {
        val nodes = listOf("账单详情", shop, "+1,234.56", "交易成功", "支付时间 $time")
        assertEquals(BillDetail(EntryType.INCOME, 123456, shop, t), recognize(nodes))
        val colon = listOf(shop, "+1,234.56", "交易成功", "支付时间：$time")
        assertEquals(BillDetail(EntryType.INCOME, 123456, shop, t), recognize(colon))
    }

    // R-03
    @Test
    fun `detail amounts are limited like manual entry`() {
        assertEquals(BillDetail(EntryType.EXPENSE, 1, shop, t), recognize(detail("-0.01")))
        assertEquals(BillDetail(EntryType.EXPENSE, 1_000_000_000, shop, t), recognize(detail("-10,000,000.00")))
        assertAll(Discard, detail("-10,000,000.01"), detail("-0.00"))
    }

    // R-04
    @Test
    fun `malformed amounts on a detail page are discarded`() {
        assertAll(
            Discard,
            detail("-12,34.00"),
            detail("12.50"),
            detail("-12.5"),
            detail("-12"),
            detail("-" + "9".repeat(30) + ".00"),
        )
    }

    // R-05
    @Test
    fun `bad or missing payment time is discarded`() {
        assertAll(
            Discard,
            detail("-12.50", paidAt = "2026-02-30 12:00:00"),
            detail("-12.50", paidAt = "2026-03-10 24:00:00"),
            detail("-12.50", paidAt = "2026-03-10"),
            listOf(shop, "-12.50", "交易成功", time),
            listOf(shop, "-12.50", "交易成功", "支付时间"),
        )
    }

    // R-06
    @Test
    fun `a detail page missing a required element is discarded`() {
        assertAll(
            Discard,
            listOf(shop, "-12.50", "支付时间", time),
            listOf(shop, "-12.50", "-2.00", "交易成功", "支付时间", time),
            listOf(shop, "-12.50", "交易关闭", "支付时间", time),
            listOf("-12.50", "交易成功", "支付时间", time),
            listOf("账单详情", "-12.50", "交易成功", "支付时间", time),
        )
    }

    // R-07, G6
    @Test
    fun `success pages give an expense, with a merchant only from the line in between`() {
        assertEquals(PaymentSuccess(EntryType.EXPENSE, 1250, ""), recognize(success("¥12.50")))
        assertEquals(PaymentSuccess(EntryType.EXPENSE, 100000, ""), recognize(listOf("付款成功", "¥1,000.00")))
        assertEquals(PaymentSuccess(EntryType.EXPENSE, 1250, shop), recognize(listOf("支付成功", shop, "¥12.50")))
        assertEquals(PaymentSuccess(EntryType.EXPENSE, 1250, ""), recognize(listOf("支付成功", "¥12.50", "完成")))
        assertEquals(PaymentSuccess(EntryType.EXPENSE, 1250, ""), recognize(listOf("张三的消息", "支付成功", "¥12.50")))
        assertEquals(PaymentSuccess(EntryType.EXPENSE, 1250, ""), recognize(listOf("支付成功", "¥", "12.50")))
        assertEquals(
            PaymentSuccess(EntryType.EXPENSE, 1250, ""),
            recognize(listOf("支付成功", "收款方", shop, "¥12.50")),
        )
    }

    // G6
    @Test
    fun `impossible amounts on a success page are kept as unrecognized, never a payment`() {
        for (amount in listOf("¥0.00", "¥10,000,000.01", "¥12,34.00", "-12.50")) {
            assertEquals(Unrecognized("支付成功\n$amount"), recognize(success(amount)))
        }
    }

    // R-08, G7
    @Test
    fun `a success page with two amounts keeps only the success word and amount lines`() {
        assertEquals(
            Unrecognized("支付成功\n¥12.50\n优惠 ¥2.00"),
            recognize(listOf("支付成功", "¥12.50", "优惠 ¥2.00", "余额 8,888.00", "张三 138****0000")),
        )
        assertEquals(Unrecognized("付款成功\n12.50\n2.00"), recognize(listOf("付款成功", "12.50", "2.00")))
        assertEquals(
            Unrecognized("支付成功\n¥12.50"),
            recognize(listOf("支付成功", "¥12.50", "账户余额", "8,888.00", "余额 ¥100.00")),
        )
        assertEquals(
            Unrecognized("支付成功\n¥12.50\n优惠 ¥2.00"),
            recognize(listOf("支付成功", "¥12.50", "优惠 ¥2.00\n张三 138****0000")),
        )
    }

    // F10-25：余额不是这笔付的钱
    @Test
    fun `a balance is never taken as the amount paid`() {
        assertEquals(Unrecognized("支付成功"), recognize(listOf("支付成功", "账户余额", "¥100.00")))
        assertEquals(Unrecognized("支付成功"), recognize(listOf("支付成功", "余额 ¥100.00")))
    }

    // F10-26：拆开写的整数金额也算金额，不能拿另一个数字当付款额
    @Test
    fun `an integer amount anywhere on a success page makes it unrecognized`() {
        assertEquals(
            Unrecognized("支付成功\n58\n优惠 ¥5.00"),
            recognize(listOf("支付成功", "¥", "58", "优惠 ¥5.00")),
        )
        assertEquals(Unrecognized("支付成功\n58"), recognize(listOf("支付成功", "￥", "58")))
        assertEquals(
            Unrecognized("支付成功\n¥58\n优惠 ¥5.00"),
            recognize(listOf("支付成功", "¥58", "优惠 ¥5.00")),
        )
        // 另一个数字单独成行时最危险：它会被当成付款额
        assertEquals(Unrecognized("支付成功\n58\n¥5.00"), recognize(listOf("支付成功", "¥", "58", "¥5.00")))
    }

    // F10-26
    @Test
    fun `no success page with a split integer amount ever gives a payment`() = runBlocking<Unit> {
        checkAll(500, Arb.long(1L, 9_999_999L), Arb.long(1L, 999_999L), Arb.element("¥", "￥")) { yuan, off, symbol ->
            val discount = "¥${off / 100}.${(off % 100).toString().padStart(2, '0')}"
            assertNotAPayment(listOf("支付成功", symbol, "$yuan", discount))
        }
    }

    // F10-26
    @Test
    fun `more chat controls mark a chat screen`() {
        val card = listOf("张三", "支付成功", "¥200.00")
        assertAll(
            Discard,
            card + "微信转账",
            card + "聊天信息",
            card + "切换到按住说话",
            card + "表情",
            card + "更多功能按钮，已折叠",
        )
    }

    // F10-26
    @Test
    fun `stored lines of an unrecognized page are short`() {
        val twenty = "优惠 ¥2.00" + "券".repeat(12)
        val sentence = "昨天那顿饭我先垫了¥58你有空记得转给我一下呀"
        assertEquals(20, twenty.length)
        assertEquals(
            Unrecognized("支付成功\n¥12.50\n$twenty"),
            recognize(listOf("支付成功", "¥12.50", twenty, twenty + "券", sentence)),
        )
    }

    // R-09
    @Test
    fun `lists, chat bubbles, balance pages and empty screens are discarded`() {
        assertAll(
            Discard,
            listOf("账单", shop, "-12.50", "示例超市", "-30.00", "示例书店", "-8.00"),
            listOf("张三", "支付成功 ¥5", "好的"),
            listOf("余额", "¥8,888.00", "充值", "提现"),
            listOf("支付成功"),
            listOf("支付成功", "完成"),
            emptyList(),
            listOf(""),
        )
    }

    // G5
    @Test
    fun `chat screens and very long screens are not success pages`() {
        val card = listOf("支付成功", "¥200.00", "微信转账")
        assertAll(
            Discard,
            listOf("张三") + card + "发送",
            listOf("张三") + card + card + "发送",
            listOf("张三") + card + "按住 说话",
            success("¥12.50") + List(29) { "说明$it" },
            listOf("支付成功", "¥12.50", List(29) { "说明$it" }.joinToString("\n")),
        )
        assertEquals(
            PaymentSuccess(EntryType.EXPENSE, 1250, ""),
            recognize(success("¥12.50") + List(28) { "说明$it" }),
        )
    }

    // R-10
    @Test
    fun `only the listed packages are read`() {
        val listed = setOf(
            wechat,
            alipay,
            "com.taobao.taobao",
            "com.jingdong.app.mall",
            "com.sankuai.meituan",
            "com.sankuai.meituan.takeoutnew",
            "com.xunmeng.pinduoduo",
            "com.ss.android.ugc.aweme",
            "com.unionpay",
            "com.vivo.wallet",
        )
        assertEquals(listed, ScreenRecognizer.packages)
        listed.forEach {
            assertEquals(BillDetail(EntryType.EXPENSE, 1250, shop, t), recognize(detail("-12.50"), it))
            assertEquals(PaymentSuccess(EntryType.EXPENSE, 1250, ""), recognize(success("¥12.50"), it))
        }
        listOf("com.example.bank", "com.tencent.mm2", "").forEach {
            assertEquals(Discard, recognize(detail("-12.50"), it))
            assertEquals(Discard, recognize(success("¥12.50"), it))
        }
    }

    private data class Bill(val type: EntryType, val cents: Long, val merchant: String, val at: LocalDateTime, val grouped: Boolean) {
        fun amount(): String {
            val yuan = (cents / 100).toString()
            val whole = if (grouped) yuan.reversed().chunked(3).joinToString(",").reversed() else yuan
            val sign = if (type == EntryType.EXPENSE) "-" else "+"
            return "$sign$whole.${(cents % 100).toString().padStart(2, '0')}"
        }
    }

    private val bills = arbitrary {
        val chars = "示例咖啡超市店AbZq0189 ".toList()
        val middle = Arb.list(Arb.element(chars), 0..12).bind().joinToString("")
        Bill(
            Arb.element(EntryType.EXPENSE, EntryType.INCOME).bind(),
            Arb.long(1L, 1_000_000_000L).bind(),
            // 首字固定是汉字，保证商户不是空白、也不像金额
            "店$middle".trim(),
            LocalDateTime.of(2020, 1, 1, 0, 0).plusSeconds(Arb.long(0L, 300_000_000L).bind()),
            Arb.boolean().bind(),
        )
    }

    private fun Bill.page() = detail(amount(), merchant, at.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))

    private fun Bill.expected() = BillDetail(type, cents, merchant, at.atZone(zone).toInstant().toEpochMilli())

    // R-11
    @Test
    fun `any rendered detail page parses back to the same values`() = runBlocking<Unit> {
        checkAll(1000, bills) { bill -> assertEquals(bill.expected(), recognize(bill.page())) }
    }

    // R-12
    @Test
    fun `unrelated lines do not change a detail result`() = runBlocking<Unit> {
        val noise = Arb.list(Arb.element("账单分类", "餐饮美食", "付款方式", "示例银行卡", "订单号 20260310", "联系商家", ""), 0..8)
        checkAll(500, bills, noise, Arb.int(0, 100)) { bill, extra, seed ->
            val page = bill.page().toMutableList()
            extra.forEachIndexed { i, line ->
                var at = (seed + i * 7) % (page.size + 1)
                // 不插在商户和金额之间，也不拆开时间标签和它的值
                if (at > 0 && at < page.size && (page[at] == bill.amount() || page[at - 1] == "支付时间")) at -= 1
                page.add(at, line)
            }
            assertEquals(bill.expected(), recognize(page))
        }
    }

    // R-13
    @Test
    fun `screens without a decimal amount never become a payment`() = runBlocking<Unit> {
        val words = Arb.element("支付成功", "付款成功", "交易成功", "支付时间", time, "-12", "¥", "¥12", "发送", shop, "完成")
        val lines = arbitrary { if (Arb.boolean().bind()) words.bind() else Arb.string(0, 12).bind().replace(".", "") }
        checkAll(1000, Arb.list(lines, 0..10)) { nodes ->
            assertNotAPayment(nodes)
        }
    }
}
