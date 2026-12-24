package app.tally.core.notify

import app.tally.core.entry.EntryType
import app.tally.core.notify.SeenChannel.BILL_DETAIL
import app.tally.core.notify.SeenChannel.NOTIFICATION
import app.tally.core.notify.SeenChannel.SUCCESS_PAGE
import app.tally.core.notify.SeenDecision.Ignored
import app.tally.core.notify.SeenDecision.New
import app.tally.core.notify.SeenDecision.Paired
import app.tally.core.notify.SeenDecision.Same
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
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
import kotlin.random.Random

class ScreenMemoryTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val alipay = "com.eg.android.AlipayGphone"
    private val taobao = "com.taobao.taobao"
    private val shop = "示例咖啡"

    /** 2026-03-10 12:00:00 北京时间。 */
    private val t = LocalDateTime.of(2026, 3, 10, 12, 0).toInstant(ZoneOffset.ofHours(8)).toEpochMilli()
    private val sec = 1000L
    private val min = 60 * sec
    private val hour = 60 * min
    private val day = 24 * hour

    private fun note(at: Long, cents: Long = 1250, type: EntryType = EntryType.EXPENSE, app: String = alipay) =
        Observation(NOTIFICATION, app, type, cents, shop, at)

    private fun success(at: Long, cents: Long = 1250, app: String = alipay, merchant: String = "") =
        Observation(SUCCESS_PAGE, app, EntryType.EXPENSE, cents, merchant, at)

    private fun detail(
        paidAt: Long,
        cents: Long = 1250,
        app: String = alipay,
        type: EntryType = EntryType.EXPENSE,
        merchant: String = shop,
    ) = Observation(BILL_DETAIL, app, type, cents, merchant, paidAt)

    /** 按顺序喂给记忆，记下每一步的结论。 */
    private inner class Feed(var memory: ScreenMemory = ScreenMemory(), val enabledAt: Long = t - 200 * day) {
        private var next = 0

        /** [now] 不写时就是付款时间本身；返回结论，关联号依次是 p1、p2…… */
        fun see(observation: Observation, now: Long = observation.paidAt): SeenDecision {
            val result = memory.observe(observation, now, "p${++next}", zone, enabledAt)
            memory = result.memory
            return result.decision
        }
    }

    private fun kind(decision: SeenDecision): String = when (decision) {
        is New -> "New ${decision.payment.link}"
        is Paired -> "Paired ${decision.payment.link}"
        is Same -> "Same ${decision.payment.link}"
        Ignored -> "Ignored"
    }

    private fun kinds(vararg observations: Observation): List<String> {
        val feed = Feed()
        return observations.map { kind(feed.see(it)) }
    }

    // M-01
    @Test
    fun `a success page seen again within two minutes of the last sighting is the same page`() {
        val times = listOf(0L, 110 * sec, 220 * sec, 340 * sec, 460 * sec + 1)
        assertEquals(
            listOf("New p1", "Same p1", "Same p1", "Same p1", "New p5"),
            kinds(*times.map { success(t + it) }.toTypedArray()),
        )
    }

    // M-02
    @Test
    fun `success pages of another app or amount are different payments`() {
        assertEquals(
            listOf("New p1", "New p2", "New p3"),
            kinds(success(t), success(t + 10 * sec, app = taobao), success(t + 20 * sec, cents = 1251)),
        )
    }

    // F10-26
    @Test
    fun `success pages are the same page only if the merchants agree or one is missing`() {
        assertEquals(
            listOf("New p1", "New p2"),
            kinds(success(t, merchant = shop), success(t + 30 * sec, merchant = "示例书店")),
        )
        assertEquals(listOf("New p1", "Same p1"), kinds(success(t, merchant = shop), success(t + 30 * sec)))
        assertEquals(listOf("New p1", "Same p1"), kinds(success(t), success(t + 30 * sec, merchant = shop)))
    }

    // F10-26
    @Test
    fun `WeChat and Alipay never pair across channels`() {
        val wechat = "com.tencent.mm"
        assertEquals(listOf("New p1", "New p2"), kinds(note(t, app = wechat), success(t + sec)))
        assertEquals(listOf("New p1", "New p2"), kinds(note(t), success(t + sec, app = wechat)))
        assertEquals(listOf("New p1", "New p2"), kinds(success(t, app = wechat), detail(t + sec)))
        // 已经和第三方页面配过对的微信付款，也不再收支付宝的
        assertEquals(
            listOf("New p1", "Paired p1", "New p3"),
            kinds(note(t, app = wechat), success(t + sec, app = taobao), detail(t + 2 * sec)),
        )
        assertEquals(listOf("New p1", "Paired p1"), kinds(note(t, app = wechat), detail(t + sec, app = wechat)))
    }

    // M-03
    @Test
    fun `a bill detail is known by app, amount and payment time for good`() {
        val feed = Feed()
        assertEquals("New p1", kind(feed.see(detail(t))))
        assertEquals("Same p1", kind(feed.see(detail(t), now = t + hour)))
        assertEquals("Same p1", kind(feed.see(detail(t, type = EntryType.INCOME), now = t + 30 * day)))
        assertEquals("New p4", kind(feed.see(detail(t + 6 * min), now = t + 30 * day)))
    }

    // M-04
    @Test
    fun `channels pair within five minutes inclusive, whatever the app`() {
        assertEquals(listOf("New p1", "Paired p1"), kinds(note(t), success(t + 5 * min, app = taobao)))
        assertEquals(listOf("New p1", "New p2"), kinds(note(t), success(t + 5 * min + 1, app = taobao)))
        assertEquals(listOf("New p1", "Paired p1"), kinds(note(t), success(t - 5 * min, app = taobao)))
    }

    // M-05
    @Test
    fun `different type or amount never pairs`() {
        assertEquals(listOf("New p1", "New p2"), kinds(note(t, type = EntryType.INCOME), detail(t)))
        assertEquals(listOf("New p1", "New p2"), kinds(note(t), detail(t, cents = 1251)))
    }

    // M-06
    @Test
    fun `pairing is one to one`() {
        assertEquals(listOf("New p1", "Paired p1", "New p3"), kinds(note(t), detail(t + 10 * sec), note(t + 20 * sec)))
    }

    // M-07
    @Test
    fun `the nearest unpaired payment is chosen`() {
        assertEquals(
            listOf("New p1", "New p2", "Paired p2", "Paired p1"),
            kinds(note(t), note(t + 4 * min), success(t + 3 * min), detail(t + min)),
        )
    }

    // M-08
    @Test
    fun `the same channel never pairs with itself`() {
        assertEquals(listOf("New p1", "New p2"), kinds(note(t), note(t)))
        assertEquals(listOf("New p1", "New p2"), kinds(detail(t), detail(t + min)))
    }

    // M-09
    @Test
    fun `a bill paid before reading was turned on is ignored and remembered nowhere`() {
        val feed = Feed(enabledAt = t + 700)
        assertEquals("New p1", kind(feed.see(detail(t), now = t + min)))
        val before = feed.memory
        assertEquals("Ignored", kind(feed.see(detail(t - sec), now = t + min)))
        assertEquals(before, feed.memory)
    }

    // M-10
    @Test
    fun `payments are kept for ninety days`() {
        val feed = Feed()
        feed.see(note(t))
        feed.see(note(t + 90 * day, cents = 1))
        assertEquals(listOf("p1", "p2"), feed.memory.payments.map { it.link })
        feed.see(note(t + 90 * day + 1, cents = 2))
        assertEquals(listOf("p2", "p3"), feed.memory.payments.map { it.link })
    }

    // M-10 / A4
    @Test
    fun `a bill older than ninety days is ignored`() {
        assertEquals("New p1", kind(Feed().see(detail(t), now = t + 90 * day)))
        assertEquals("Ignored", kind(Feed().see(detail(t), now = t + 90 * day + 1)))
    }

    // M-10 / A4
    @Test
    fun `at most a thousand payments are kept and older bills are then ignored`() {
        val feed = Feed()
        for (i in 0..1000) feed.see(detail(t + i * sec, cents = 100L + i), now = t + hour)
        assertEquals(1000, feed.memory.payments.size)
        assertEquals("p2", feed.memory.payments.first().link)
        // 挤掉的那一笔、以及更早的账单都不再记
        assertEquals("Ignored", kind(feed.see(detail(t, cents = 100), now = t + hour)))
        assertEquals("Ignored", kind(feed.see(detail(t - sec), now = t + hour)))
        assertEquals("Same p2", kind(feed.see(detail(t + sec, cents = 101), now = t + hour)))
    }

    private val channels = listOf(NOTIFICATION, SUCCESS_PAGE, BILL_DETAIL)

    private fun report(channel: SeenChannel, at: Long) = when (channel) {
        NOTIFICATION -> note(at)
        SUCCESS_PAGE -> success(at)
        BILL_DETAIL -> detail(at)
    }

    private fun rows(reports: List<Observation>): Int {
        val feed = Feed()
        val made = reports.count {
            feed.see(it, now = if (it.channel == SUCCESS_PAGE) it.paidAt else t + 10 * day) is New
        }
        assertEquals(made, feed.memory.payments.size)
        return made
    }

    // M-11 a
    @Test
    fun `same-amount payments close together give as many rows as the busiest channel`() = runBlocking<Unit> {
        checkAll(1000, Arb.int(1, 5), Arb.int(0, 1_000_000)) { k, seed ->
            val random = Random(seed)
            // 成功页要隔开 2 分钟以上，5 分钟里最多放得下 3 笔
            val usable = if (k <= 3) channels else channels - SUCCESS_PAGE
            val step = if (k <= 3) 130 * sec else 60 * sec
            val reports = (0 until k).flatMap { i ->
                usable.shuffled(random).take(1 + random.nextInt(usable.size)).map { report(it, t + i * step) }
            }.shuffled(random)
            val busiest = reports.groupingBy { it.channel }.eachCount().values.max()
            assertEquals(reports.toString(), busiest, rows(reports))
        }
    }

    // M-11 b
    @Test
    fun `payments far apart give one row each however they are reported`() = runBlocking<Unit> {
        checkAll(1000, Arb.int(1, 5), Arb.int(0, 1_000_000)) { k, seed ->
            val random = Random(seed)
            val reports = (0 until k).flatMap { i ->
                channels.shuffled(random).take(1 + random.nextInt(channels.size))
                    .map { report(it, t + i * 11 * min + random.nextLong(60 * sec)) }
            }.shuffled(random)
            assertEquals(reports.toString(), k, rows(reports))
        }
    }

    private val observations: Arb<Observation> = arbitrary {
        val channel = Arb.element(channels).bind()
        Observation(
            channel,
            Arb.element(alipay, taobao).bind(),
            Arb.element(EntryType.EXPENSE, EntryType.INCOME).bind(),
            Arb.element(100L, 200L).bind(),
            Arb.element("", shop).bind(),
            t + Arb.long(0, 20).bind() * min,
        )
    }

    // M-12
    @Test
    fun `replaying pages changes neither rows nor later decisions`() = runBlocking<Unit> {
        checkAll(500, Arb.list(observations, 1..15), Arb.int(0, 1_000_000)) { sequence, seed ->
            val random = Random(seed)
            val plain = Feed()
            val replayed = Feed()
            val details = mutableListOf<Observation>()
            val now = t + hour
            for (observation in sequence) {
                val time = if (observation.channel == SUCCESS_PAGE) observation.paidAt else now
                val first = plain.memory.observe(observation, time, "x${plain.memory.payments.size}", zone, t - day)
                plain.memory = first.memory
                val again = replayed.memory.observe(observation, time, "x${replayed.memory.payments.size}", zone, t - day)
                replayed.memory = again.memory
                assertEquals(first.decision.javaClass, again.decision.javaClass)
                if (observation.channel == SUCCESS_PAGE) assertEquals(Same::class.java, replayed.see(observation, time).javaClass)
                if (observation.channel == BILL_DETAIL) details += observation
                if (details.isNotEmpty()) assertEquals(Same::class.java, replayed.see(details.random(random), now).javaClass)
            }
            assertEquals(plain.memory.payments.size, replayed.memory.payments.size)
        }
    }

    private val awkward: Arb<String> = arbitrary {
        Arb.element("", shop, "a,b;c|d", "\"引号\" '单' \\", "第一行\n第二行\t", "咖啡☕🧋", "{}[]:").bind() +
            Arb.string(0..8).bind()
    }

    private val sightings: Arb<Sighting> = arbitrary {
        val at = t + Arb.long(-1000L, 1000L).bind() * sec
        Sighting(Arb.element(channels).bind(), awkward.bind(), awkward.bind(), at, at + Arb.long(0L, 1000L).bind())
    }

    private val memories: Arb<ScreenMemory> = arbitrary {
        val payments = Arb.list(
            arbitrary {
                SeenPayment(
                    Arb.element(EntryType.EXPENSE, EntryType.INCOME).bind(),
                    Arb.long(1L, 1_000_000_000L).bind(),
                    awkward.bind(),
                    Arb.list(sightings, 1..3).bind(),
                )
            },
            0..6,
        ).bind()
        ScreenMemory(payments, Arb.element(Long.MIN_VALUE, 0L, t).bind())
    }

    // M-13
    @Test
    fun `memory survives encoding and decoding`() = runBlocking<Unit> {
        checkAll(500, memories, observations) { memory, next ->
            val back = ScreenMemory.decode(memory.encode())
            assertEquals(memory, back)
            assertEquals(
                memory.observe(next, t + hour, "n", zone, t - day),
                back.observe(next, t + hour, "n", zone, t - day),
            )
        }
    }

    // M-14
    @Test
    fun `corrupt storage reads as empty memory`() = runBlocking<Unit> {
        val feed = Feed()
        feed.see(note(t))
        assertEquals(1, feed.memory.payments.size)
        val good = feed.memory.encode()
        assertEquals(feed.memory, ScreenMemory.decode(good))
        val broken = listOf(
            "", "garbage", "{", "[]", "null", good.dropLast(3), good.replace("1250", "12x0"),
            good.replace("NOTIFICATION", "FAX"),
            """{"payments":[{"type":"EXPENSE","cents":1,"link":"a","sightings":[]}]}""",
        )
        assertEquals(broken.map { ScreenMemory() }, broken.map { ScreenMemory.decode(it) })
        checkAll(500, Arb.string(0..60)) { assertEquals(ScreenMemory(), ScreenMemory.decode(it)) }
    }

    // G1
    @Test
    fun `pairing compares payment times, not the time of viewing`() {
        val late = Feed()
        late.see(note(t))
        assertEquals("Paired p1", kind(late.see(detail(t), now = t + day)))

        val old = Feed()
        assertEquals("New p1", kind(old.see(detail(t - day), now = t)))
        assertEquals("New p2", kind(old.see(note(t))))

        val delayed = Feed()
        delayed.see(detail(t))
        assertEquals("Paired p1", kind(delayed.see(note(t), now = t + hour)))
    }

    // G3（核心部分：通知身份由调用方先判重）
    @Test
    fun `one notification absorbs only one of two bills`() {
        assertEquals(listOf("New p1", "Paired p1", "New p3"), kinds(note(t), detail(t), detail(t + min)))
    }

    // G4
    @Test
    fun `a page seen again after it paired is the same page`() {
        assertEquals(
            listOf("New p1", "Paired p1", "Same p1", "Same p1"),
            kinds(note(t), success(t + sec), success(t + 5 * sec), success(t + 100 * sec)),
        )
        assertEquals(listOf("New p1", "Paired p1", "Same p1"), kinds(note(t), detail(t), detail(t)))
    }

    private fun repeated(feed: Feed, observation: Observation): Boolean {
        val decision = feed.see(observation)
        assertTrue("$decision", decision is New)
        return (decision as New).seenEarlierToday
    }

    // F10-24：同一天里又看到一模一样的成功页
    @Test
    fun `an identical success page later the same day is flagged`() {
        val feed = Feed()
        val page = { at: Long -> success(at, merchant = shop) }
        assertEquals(false, repeated(feed, page(t)))
        assertEquals(true, repeated(feed, page(t + hour)))
        assertEquals(false, repeated(feed, page(t + day)))
    }

    @Test
    fun `the same day is the local calendar day`() {
        val midnight = t + 12 * hour
        val feed = Feed()
        feed.see(success(midnight - 10 * min))
        assertEquals(false, repeated(feed, success(midnight)))
        assertEquals(true, repeated(feed, success(midnight + 23 * hour)))
    }

    @Test
    fun `another app, amount or merchant is not identical`() {
        val feed = Feed()
        feed.see(success(t, merchant = shop))
        assertEquals(false, repeated(feed, success(t + hour, merchant = "示例书店")))
        assertEquals(false, repeated(feed, success(t + 2 * hour, merchant = shop, app = taobao)))
        assertEquals(false, repeated(feed, success(t + 3 * hour, merchant = shop, cents = 1)))
    }

    @Test
    fun `a success page that paired with a notification still counts as seen today`() {
        val feed = Feed()
        feed.see(note(t))
        feed.see(success(t + sec))
        assertEquals(true, repeated(feed, success(t + hour)))
    }

    // F10-24：后看到的页面带商户名
    @Test
    fun `later sightings hand back the first link, and a merchant is picked up when it was missing`() {
        val feed = Feed()
        feed.see(success(t))
        assertEquals("Paired p1", kind(feed.see(detail(t + sec))))

        val again = Feed()
        again.see(success(t))
        val same = again.see(success(t + sec, merchant = shop))
        assertEquals("Same p1", kind(same))
        assertEquals(listOf(shop), (same as Same).payment.sightings.map { it.merchant })
        assertEquals(true, repeated(again, success(t + hour, merchant = shop)))
    }
}
