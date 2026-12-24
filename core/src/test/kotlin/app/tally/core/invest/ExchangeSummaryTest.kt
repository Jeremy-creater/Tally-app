package app.tally.core.invest

import app.tally.core.invest.ExchangeTestData.X4
import app.tally.core.invest.ExchangeTestData.r1
import app.tally.core.invest.ExchangeTestData.r2
import app.tally.core.invest.ExchangeTestData.r3
import app.tally.core.invest.ExchangeTestData.r4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.InvestTradeGen.zone
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** M8 WI-1：币种对统计（D6）、按月分组、用过的渠道。 */
class ExchangeSummaryTest {

    private lateinit var defaultZone: TimeZone

    // 默认时区换成 UTC：分组必须按传入的账本时区
    @Before
    fun useUtcDefault() {
        defaultZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.UTC))
    }

    @After
    fun restoreDefault() = TimeZone.setDefault(defaultZone)

    private val usdtCny = CurrencyPair(base = USDT, quote = CNY)
    private val usdUsdt = CurrencyPair(base = USD, quote = USDT)

    private fun ex(id: Long, time: String, from: InvestCurrency, fromMinor: Long, to: InvestCurrency, toMinor: Long, channel: String = "") =
        Exchange(id, at(time), from, fromMinor, to, ExchangeTestData.cents(toMinor), channel, "")

    private fun records(rnd: Random): List<Exchange> {
        val ids = (1L..500L).shuffled(rnd).take(rnd.nextInt(0, 41))
        return ids.map { ExchangeTestData.record(rnd, it) }
    }

    @Test
    fun `M8-1_16 the four fake records add up per pair`() {
        val byPair = ExchangeSummary.byPair(X4).associateBy { it.pair }
        assertEquals(setOf(usdtCny, usdUsdt), byPair.keys)
        // 净换入 1,389.47 + 2,785.52 − 500.00 = 3,674.99；均买 30,000.00 / 4,174.99
        assertEquals(PairSummary(usdtCny, c(3_000_000), c(361_250), c(367_499), 7_185_646, 7_225_000), byPair[usdtCny])
        assertEquals(PairSummary(usdUsdt, 0, c(99_860), c(-100_000), null, 998_600), byPair[usdUsdt])
    }

    @Test
    fun `M8-1_17 one direction, a net of zero and nothing at all`() {
        assertEquals(
            listOf(PairSummary(usdtCny, c(3_000_000), 0, c(417_499), 7_185_646, null)),
            ExchangeSummary.byPair(listOf(r1, r2)),
        )
        val there = ex(1, "2026-01-01 10:00", CNY, 70_000, USDT, 10_000)
        val back = ex(2, "2026-01-02 10:00", USDT, 10_000, CNY, 71_000)
        assertEquals(
            listOf(PairSummary(usdtCny, c(70_000), c(71_000), 0, 7_000_000, 7_100_000)),
            ExchangeSummary.byPair(listOf(there, back)),
        )
        assertEquals(emptyList<PairSummary>(), ExchangeSummary.byPair(emptyList()))
    }

    @Test
    fun `M8-1_18 an average price comes from the totals, not from the rates`() {
        val small = ex(1, "2026-01-01 10:00", CNY, 1_000, USDT, 100) // 1.00 at 10
        val large = ex(2, "2026-01-02 10:00", CNY, 69_300, USDT, 9_900) // 99.00 at 7
        assertEquals(7_030_000L, ExchangeSummary.byPair(listOf(small, large)).singleOrNull()?.avgBuyE6)
    }

    @Test
    fun `M8-1_19 the pair used most recently comes first`() {
        val older = ex(9, "2026-01-01 10:00", CNY, 100, USDT, 100)
        val newer = ex(1, "2026-02-01 10:00", CNY, 100, HKD, 100)
        val oldestOfOlder = ex(2, "2025-01-01 10:00", CNY, 100, USDT, 100)
        val tieLow = ex(5, "2026-03-01 10:00", USD, 100, CNY, 100)
        val tieHigh = ex(7, "2026-03-01 10:00", USD, 100, HKD, 100)
        val all = listOf(oldestOfOlder, older, newer, tieLow, tieHigh)
        val want = listOf(
            CurrencyPair(USD, HKD), CurrencyPair(USD, CNY), CurrencyPair(HKD, CNY), CurrencyPair(USDT, CNY),
        )
        assertEquals(want, ExchangeSummary.byPair(all).map { it.pair })
        assertEquals(want, ExchangeSummary.byPair(all.reversed()).map { it.pair })
    }

    @Test
    fun `M8-1_20 months are the ledger zone's, newest first, and a shared minute puts the higher id first`() {
        val jan = ex(1, "2026-01-31 23:59", CNY, 100, USD, 100)
        val febLow = ex(2, "2026-02-01 00:00", CNY, 100, USD, 100)
        val febHigh = ex(3, "2026-02-01 00:00", CNY, 100, USD, 100)
        val lastYear = ex(4, "2025-12-31 23:59", CNY, 100, USD, 100)
        assertEquals(
            listOf(
                MonthExchanges(YearMonth.of(2026, 2), listOf(febHigh, febLow)),
                MonthExchanges(YearMonth.of(2026, 1), listOf(jan)),
                MonthExchanges(YearMonth.of(2025, 12), listOf(lastYear)),
            ),
            ExchangeGroups.byMonth(listOf(jan, lastYear, febLow, febHigh), ZoneId.of("Asia/Shanghai")),
        )
        assertEquals(emptyList<MonthExchanges>(), ExchangeGroups.byMonth(emptyList(), zone))
    }

    @Test
    fun `M8-1_21 channels used before, most recent first, without blanks or repeats`() {
        val list = listOf(
            ex(1, "2026-01-01 10:00", CNY, 100, USD, 100, "银行"),
            ex(2, "2026-01-02 10:00", CNY, 100, USD, 100, "交易所"),
            ex(3, "2026-01-03 10:00", CNY, 100, USD, 100, ""),
            ex(4, "2026-01-04 10:00", CNY, 100, USD, 100, "银行"),
            ex(5, "2025-01-01 10:00", CNY, 100, USD, 100, "朋友"),
        )
        assertEquals(listOf("银行", "交易所", "朋友"), ExchangeChannels.used(list))
        assertEquals(emptyList<String>(), ExchangeChannels.used(listOf(r2, r3, r4)))
    }

    @Test
    fun `M8-1_22 the net is bought minus sold, order does not matter and no record is lost in the months`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val rnd = Random(seed)
            val list = records(rnd)
            val summaries = ExchangeSummary.byPair(list)
            val pairs = list.map { setOf(it.from, it.to) }.toSet()
            assertEquals("seed $seed", pairs, summaries.map { setOf(it.pair.base, it.pair.quote) }.toSet())
            assertEquals("seed $seed", pairs.size, summaries.size)
            for (s in summaries) {
                val buys = list.filter { it.to == s.pair.base && it.from == s.pair.quote }
                val sells = list.filter { it.from == s.pair.base && it.to == s.pair.quote }
                val bought = buys.sumOf { it.toE8 }
                val sold = sells.sumOf { c(it.fromMinor) }
                assertEquals("seed $seed", bought - sold, s.netBaseE8)
                assertEquals("seed $seed", buys.sumOf { c(it.fromMinor) }, s.spentE8)
                assertEquals("seed $seed", sells.sumOf { it.toE8 }, s.receivedE8)
                assertEquals("seed $seed", average(s.spentE8, bought), s.avgBuyE6)
                assertEquals("seed $seed", average(s.receivedE8, sold), s.avgSellE6)
            }
            assertEquals("seed $seed", summaries, ExchangeSummary.byPair(list.shuffled(rnd)))

            val months = ExchangeGroups.byMonth(list, zone)
            assertEquals(
                "seed $seed",
                list.sortedWith(compareByDescending<Exchange> { it.occurredAt }.thenByDescending { it.id }),
                months.flatMap { it.items },
            )
            assertTrue("seed $seed", months.zipWithNext().all { (a, b) -> a.month > b.month })
            for (m in months) {
                assertTrue("seed $seed", m.items.all { YearMonth.from(Instant.ofEpochMilli(it.occurredAt).atZone(zone)) == m.month })
            }
            assertEquals("seed $seed", months, ExchangeGroups.byMonth(list.shuffled(rnd), zone))
        }
    }

    private fun c(minor: Long): Long = ExchangeTestData.cents(minor)

    private fun average(quote: Long, base: Long): Long? =
        if (base == 0L) null else ExchangeTestData.oracleRate(quote, base).also { check(it.bitLength() < 64) }.let(BigInteger::toLong)

    @Test
    fun `M8-1_23 adding a record changes only its own pair`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val rnd = Random(seed)
            val list = records(rnd)
            val x = ExchangeTestData.record(rnd, 1_000)
            val own = setOf(x.from, x.to)
            val before = ExchangeSummary.byPair(list)
            val after = ExchangeSummary.byPair(list + x)
            fun others(all: List<PairSummary>) = all.filterNot { setOf(it.pair.base, it.pair.quote) == own }
            assertEquals("seed $seed", others(before), others(after))
            assertEquals("seed $seed: the added pair is there", 1, after.size - others(after).size)
        }
    }
}
