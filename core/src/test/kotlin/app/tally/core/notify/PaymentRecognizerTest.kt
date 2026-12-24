package app.tally.core.notify

import app.tally.core.entry.EntryType
import app.tally.core.notify.NotifySamples.A
import app.tally.core.notify.NotifySamples.W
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

class PaymentRecognizerTest {

    private val titles = mapOf(
        W to listOf("微信支付", "微信收款助手"),
        A to listOf("支付宝", "支付宝通知", "交易提醒"),
    )

    private fun recognize(pkg: String, title: String, text: String) = PaymentRecognizer.recognize(pkg, title, text)

    private fun checkSamples(vararg ids: String) {
        val chosen = NotifySamples.all.filter { it.id in ids }
        assertEquals(ids.size, chosen.size)
        assertEquals(
            chosen.map { it.id to it.expected },
            chosen.map { it.id to recognize(it.pkg, it.title, it.text) },
        )
    }

    private fun ids(prefix: String, range: IntRange) = range.map { prefix + it.toString().padStart(2, '0') }.toTypedArray()

    // M31-01
    @Test
    fun `expense samples give type, cents and merchant`() = checkSamples(*ids("s", 1..9))

    // M31-02
    @Test
    fun `income samples give type, cents and merchant`() = checkSamples(*ids("s", 10..14))

    // M31-03
    @Test
    fun `marketing, balance, bill and refund wording never becomes a payment`() =
        checkSamples(*ids("m", 1..5), *ids("b", 1..7))

    // M31-04
    @Test
    fun `chats and other sources are discarded or unrecognized`() = checkSamples(*ids("c", 1..9))

    // M31-05
    @Test
    fun `malformed, foreign or competing amounts are never a payment`() = checkSamples(*ids("x", 1..13))

    // M31-06
    @Test
    fun `any other package or title is always discarded`() = runBlocking<Unit> {
        val allTitles = titles.values.flatten()
        val nearMisses = allTitles.flatMap { listOf(it + " ", " $it", it + "群", it.drop(1), it.dropLast(1), "$it：") }
        val sources = arbitrary {
            val pkg = Arb.element(W, A, "com.example.chat", "com.tencent.mm2", "com.tencent", "").bind()
            val title = if (Arb.boolean().bind()) Arb.element(allTitles + nearMisses).bind() else Arb.string(0, 12).bind()
            val text = if (Arb.boolean().bind()) Arb.element(NotifySamples.all.map { it.text }).bind() else Arb.string(0, 40).bind()
            Triple(pkg, title, text)
        }
        checkAll(1000, sources) { (pkg, title, text) ->
            if (title !in titles[pkg].orEmpty()) {
                assertEquals(Recognition.Discard, recognize(pkg, title, text))
            }
        }
    }

    private data class Template(val pkg: String, val type: EntryType, val make: (String) -> String)

    private val templates = listOf(
        Template(W, EntryType.EXPENSE) { "已支付¥$it" },
        Template(W, EntryType.EXPENSE) { "向虚构超市付款￥$it" },
        Template(A, EntryType.EXPENSE) { "你有一笔${it}元的支出" },
        Template(A, EntryType.EXPENSE) { "你向虚构超市付款${it}元" },
        Template(W, EntryType.INCOME) { "微信支付收款${it}元" },
        Template(W, EntryType.INCOME) { "收款到账¥$it" },
        Template(A, EntryType.INCOME) { "支付宝成功收款${it}元" },
        Template(A, EntryType.INCOME) { "你有一笔${it}元的收入" },
    )

    private fun amountText(cents: Long, grouped: Boolean): String {
        val whole = (cents / 100).toString()
        val head = if (grouped) whole.reversed().chunked(3).joinToString(",").reversed() else whole
        return head + "." + (cents % 100).toString().padStart(2, '0')
    }

    // M31-07
    @Test
    fun `the written cents come out exactly, with or without separators`() = runBlocking<Unit> {
        checkAll(1000, Arb.long(1L..1_000_000_000L), Arb.boolean(), Arb.element(templates)) { cents, grouped, t ->
            val result = recognize(t.pkg, titles.getValue(t.pkg).first(), t.make(amountText(cents, grouped)))
            assertTrue("$result", result is Recognition.Payment)
            result as Recognition.Payment
            assertEquals(t.type, result.type)
            assertEquals(cents, result.cents)
        }
    }

    // M31-08
    @Test
    fun `the merchant comes out exactly as written`() = runBlocking<Unit> {
        val chars = "测试超市面馆书店便利付款向你天一二三abcXYZ789".toList()
        val merchants = arbitrary { Arb.list(Arb.element(chars), 1..20).bind().joinToString("") }
        checkAll(1000, merchants, Arb.long(1L..1_000_000_000L)) { merchant, cents ->
            val amount = amountText(cents, grouped = true)
            val expected = Recognition.Payment(EntryType.EXPENSE, cents, merchant)
            assertEquals(expected, recognize(W, "微信支付", "向${merchant}付款¥$amount"))
            assertEquals(expected, recognize(A, "支付宝", "你向${merchant}付款${amount}元"))
        }
    }

    // M31-09
    @Test
    fun `count and sender prefixes do not change the result`() = runBlocking<Unit> {
        val plain = NotifySamples.all.filterNot { it.text.startsWith("[") }
        checkAll(1000, Arb.element(plain), Arb.int(1..999), Arb.element("", ": ", "：")) { s, n, sep ->
            val sender = if (sep.isEmpty()) "" else s.title + sep
            assertEquals(
                s.id,
                recognize(s.pkg, s.title, s.text),
                recognize(s.pkg, s.title, "[${n}条]$sender${s.text}"),
            )
            assertEquals(s.id, recognize(s.pkg, s.title, s.text), recognize(s.pkg, s.title, sender + s.text))
        }
    }

    // M31-10
    @Test
    fun `hostile text never throws and never becomes a payment without a digit`() = runBlocking<Unit> {
        val pieces = listOf(
            "(", "((((", ")", "[", "]", "条", "¥", "￥", "$", "元", "向", "付款", "已支付", "1", "0", ",", ".", "-",
            " ", "\n", ":", "：", "😀", "x".repeat(500), "1,000".repeat(2000), "9".repeat(10_000), "向".repeat(10_000),
        )
        val texts = arbitrary { Arb.list(Arb.element(pieces), 0..8).bind().joinToString("") }
        checkAll(1000, texts) { text ->
            val result = recognize(W, "微信支付", text)
            if (text.none { it.isDigit() }) assertEquals(Recognition.Discard, result)
            if (result is Recognition.Payment) assertTrue(result.cents in 1..1_000_000_000L)
        }
    }

    // 超长的分组数字不能把正则撑爆
    @Test
    fun `a very long grouped number is unrecognized, not a crash`() {
        assertEquals(Recognition.Unrecognized, recognize(W, "微信支付", "已支付¥1" + ",000".repeat(5000)))
    }

    // 商户位置上又出现金额：几个金额抢着算，不能记
    @Test
    fun `a second amount hidden in the merchant position is unrecognized`() {
        assertEquals(Recognition.Unrecognized, recognize(W, "微信支付", "向虚构超市付款¥1.00，向虚构书店付款¥2.00"))
        assertEquals(Recognition.Unrecognized, recognize(A, "支付宝", "你向虚构超市付款1.00元，向虚构书店付款2.00元"))
    }

    // R2：只容忍写明的尾巴，且只在对应的通知上
    @Test
    fun `tolerated tails apply only where they belong`() {
        assertEquals(
            Recognition.Payment(EntryType.EXPENSE, 4560, "虚构超市"),
            recognize(A, "支付宝", "你向虚构超市付款45.60元，点击领取12个支付宝积分。"),
        )
        assertEquals(Recognition.Unrecognized, recognize(A, "支付宝", "支付宝成功收款15.80元，点击领取1个支付宝积分。"))
        assertEquals(Recognition.Unrecognized, recognize(W, "微信支付", "已支付¥12.50(朋友到店)"))
    }

    // R3：只有货币记号旁边的数字才算金额
    @Test
    fun `a number counts as an amount only next to a currency mark`() {
        assertEquals(Recognition.Discard, recognize(W, "微信支付", "你有3个积分待领取"))
        assertEquals(Recognition.Unrecognized, recognize(W, "微信支付", "消费 USD 5"))
        assertEquals(Recognition.Unrecognized, recognize(A, "支付宝", "到账 5 元"))
        assertEquals(Recognition.Unrecognized, recognize(W, "微信支付", "已支付¥１２.５０"))
    }
}
