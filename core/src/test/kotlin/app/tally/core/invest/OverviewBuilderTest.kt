package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestTradeGen.NOW
import app.tally.core.invest.InvestTradeGen.ONE
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OverviewBuilderTest {

    private val shanghai: ZoneId = InvestTradeGen.zone

    private fun t(id: Long, sec: Long, type: TradeType, time: String, qty: Long, priceE8: Long, fee: Long = 0) =
        Trade(id, sec, type, at(time), qty, priceE8, fee)

    // ---- Fixture FOUR ----

    private val fourRates = mapOf(USD to 7_200_000L, USDT to 7_100_000L)

    private fun p1(sortOrder: Int = 0, extra: List<SecurityHistory> = emptyList()) = OverviewPortfolio.of(
        1, sortOrder, CNY, 3500,
        listOf(
            SecurityHistory(
                11, 0,
                listOf(t(101, 11, BUY, "2026-03-02 10:00", 30_000 * ONE, 391_200_000)),
                listOf(PriceEntry(1, 408_600_000, at("2026-12-10 20:00"))),
            ),
        ) + extra,
    )

    private fun p2(sortOrder: Int = 1) = OverviewPortfolio.of(
        2, sortOrder, USD, 4000,
        listOf(
            SecurityHistory(
                21, 0,
                listOf(
                    t(201, 21, BUY, "2026-02-10 10:00", 30 * ONE, 40_000_000_000, 100),
                    t(202, 21, SELL, "2026-11-20 10:00", 10 * ONE, 45_000_000_000, 100),
                ),
                listOf(PriceEntry(2, 44_680_000_000, at("2026-12-09 21:00"))),
            ),
            SecurityHistory(
                22, 1,
                listOf(
                    t(203, 22, BUY, "2025-06-01 10:00", 20 * ONE, 20_000_000_000),
                    t(204, 22, SELL, "2025-12-31 23:59", 10 * ONE, 21_000_000_000),
                    t(205, 22, SELL, "2026-01-01 00:30", 10 * ONE, 22_000_000_000),
                ),
                emptyList(),
            ),
            SecurityHistory(23, 2, emptyList(), emptyList()),
        ),
    )

    private fun p3(sortOrder: Int = 2) = OverviewPortfolio.of(
        3, sortOrder, USDT, 2000,
        listOf(
            SecurityHistory(
                31, 0,
                listOf(
                    t(301, 31, BUY, "2026-01-15 10:00", 3_000_000, 7_690_000_000_000, 120),
                    t(302, 31, BUY, "2026-04-01 10:00", 4_000_000, 8_050_000_000_000, 120),
                    t(303, 31, SELL, "2026-10-08 10:00", 1_500_000, 9_120_000_000_000, 120),
                ),
                listOf(PriceEntry(3, 9_000_000_000_000, at("2026-12-08 09:00"))),
            ),
        ),
    )

    private fun p4(sortOrder: Int = 3) = OverviewPortfolio.of(
        4, sortOrder, USDT, 500,
        listOf(SecurityHistory(41, 0, listOf(t(401, 41, BUY, "2026-11-01 10:00", 1_000 * ONE, 25_000_000, 50)), emptyList())),
    )

    private fun four(
        rates: Map<InvestCurrency, Long> = fourRates,
        now: Long = NOW,
        zone: ZoneId = shanghai,
        portfolios: List<OverviewPortfolio> = listOf(p1(), p2(), p3(), p4()),
    ): Overview? = runCatching { OverviewBuilder.build(portfolios, InvestRates(CNY, rates), now, zone) }.getOrNull()

    private val fourPortfolioRows = listOf(
        PortfolioRow(1, CNY, 3500, 12_258_000, 12_258_000, 548),
        PortfolioRow(2, USD, 4000, 893_600, 6_433_920, 287),
        PortfolioRow(3, USDT, 2000, 495_000, 3_514_500, 157),
        PortfolioRow(4, USDT, 500, 25_000, 177_500, 8),
    )

    private val fourCurrencyRows = listOf(
        CurrencyRow(CNY, 12_258_000, 1_000_000, 12_258_000, 548),
        CurrencyRow(USD, 893_600, 7_200_000, 6_433_920, 287),
        CurrencyRow(USDT, 520_000, 7_100_000, 3_692_000, 165),
    )

    @Test
    fun `M7-5_04 FOUR hero numbers`() {
        val o = four()
        assertEquals(22_383_920L, o?.totalMinor)
        assertEquals(20_270_741L, o?.netInvestedMinor)
        assertEquals(2_113_179L, o?.plMinor)
        assertEquals(1_042L, o?.returnBp)
        assertEquals(632_212L, o?.realizedThisYearMinor)
        assertEquals(emptyList<InvestCurrency>(), o?.missing)
        assertEquals(at("2026-12-08 09:00"), o?.priceUpdatedAt)
        assertEquals(true, o?.pricePartial)
        assertEquals(CNY, o?.base)
    }

    @Test
    fun `M7-5_05 FOUR distribution, targets, per-currency totals`() {
        val o = four()
        assertEquals(fourPortfolioRows, o?.portfolios)
        assertEquals(fourCurrencyRows, o?.currencies)
        assertEquals(10_000, o?.targetSumBp)
        assertEquals(false, o?.targetOver100)
    }

    @Test
    fun `M7-5_06 a missing USD rate excludes P2 but keeps its per-currency total`() {
        val o = four(rates = mapOf(USDT to 7_100_000L))
        assertEquals(listOf(USD), o?.missing)
        assertEquals(15_950_000L, o?.totalMinor)
        assertEquals(14_869_301L, o?.netInvestedMinor)
        assertEquals(1_080_699L, o?.plMinor)
        assertEquals(727L, o?.returnBp)
        assertEquals(129_170L, o?.realizedThisYearMinor)
        assertEquals(
            listOf(
                PortfolioRow(1, CNY, 3500, 12_258_000, 12_258_000, 769),
                PortfolioRow(2, USD, 4000, 893_600, null, null),
                PortfolioRow(3, USDT, 2000, 495_000, 3_514_500, 220),
                PortfolioRow(4, USDT, 500, 25_000, 177_500, 11),
            ),
            o?.portfolios,
        )
        assertEquals(
            listOf(
                CurrencyRow(CNY, 12_258_000, 1_000_000, 12_258_000, 769),
                CurrencyRow(USD, 893_600, null, null, null),
                CurrencyRow(USDT, 520_000, 7_100_000, 3_692_000, 231),
            ),
            o?.currencies,
        )
    }

    @Test
    fun `M7-5_07 this year is measured in the ledger zone`() {
        assertEquals(632_212L, four(zone = shanghai)?.realizedThisYearMinor)
        val utc = four(zone = ZoneId.of("UTC"))
        assertEquals(488_212L, utc?.realizedThisYearMinor)
        assertEquals(22_383_920L, utc?.totalMinor)
    }

    @Test
    fun `M7-5_08 boundaries - no portfolios, all MV 0, only missing-rate portfolios, sum N at or below 0`() {
        val a = four(portfolios = emptyList())
        assertEquals(
            Overview(CNY, 0, 0, 0, null, 0, emptyList(), emptyList(), emptyList(), 0, false, null, false),
            a,
        )

        val b = four(
            portfolios = listOf(
                OverviewPortfolio.of(1, 0, CNY, null, emptyList()),
                OverviewPortfolio.of(2, 1, CNY, null, emptyList()),
            ),
        )
        assertEquals(0L, b?.totalMinor)
        assertNull(b?.returnBp)
        assertEquals(listOf(0, 0), b?.portfolios?.map { it.shareMille })
        assertEquals(listOf(CurrencyRow(CNY, 0, 1_000_000, 0, 0)), b?.currencies)

        val c = four(rates = emptyMap(), portfolios = listOf(p2()))
        assertEquals(0L, c?.totalMinor)
        assertEquals(0L, c?.plMinor)
        assertEquals(listOf(USD), c?.missing)
        assertEquals(listOf(PortfolioRow(2, USD, 4000, 893_600, null, null)), c?.portfolios)
        assertNull(c?.returnBp)
        assertEquals(0L, c?.realizedThisYearMinor)

        val d = four(
            portfolios = listOf(
                OverviewPortfolio.of(
                    1, 0, CNY, null,
                    listOf(
                        SecurityHistory(
                            1, 0,
                            listOf(t(1, 1, BUY, "2026-02-01 10:00", 100 * ONE, 1_000_000_000), t(2, 1, SELL, "2026-03-01 10:00", 60 * ONE, 2_000_000_000)),
                            emptyList(),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(80_000L, d?.totalMinor)
        assertEquals(-20_000L, d?.netInvestedMinor)
        assertEquals(100_000L, d?.plMinor)
        assertNull(d?.returnBp)
    }

    private fun plain(id: Long, sortOrder: Int, ccy: InvestCurrency, mv: Long, n: Long, target: Int? = null, sells: List<DatedRealized> = emptyList()) =
        OverviewPortfolio(
            id, sortOrder, ccy, target,
            PortfolioSummary(mv, n, mv - n, null, 0, emptyList(), emptyList(), emptyList(), false),
            sells,
        )

    @Test
    fun `M7-5_09 a largest-remainder tie goes to the earlier sortOrder, targets over 100 percent warn`() {
        val a = four(portfolios = listOf(plain(3, 2, CNY, 100, 0), plain(1, 0, CNY, 100, 0), plain(2, 1, CNY, 100, 0)))
        assertEquals(listOf(1L, 2L, 3L), a?.portfolios?.map { it.portfolioId })
        assertEquals(listOf(334, 333, 333), a?.portfolios?.map { it.shareMille })

        val b = four(
            portfolios = listOf(
                plain(1, 0, CNY, 100, 0, 3500), plain(2, 1, CNY, 100, 0, 4000),
                plain(3, 2, CNY, 100, 0, 2000), plain(4, 3, CNY, 100, 0, 600),
            ),
        )
        assertEquals(10_100, b?.targetSumBp)
        assertEquals(true, b?.targetOver100)
        assertEquals(400L, b?.totalMinor)
        assertEquals(listOf(3500, 4000, 2000, 600), b?.portfolios?.map { it.targetBp })
    }

    @Test
    fun `M7-5_13 现价更新于 is the oldest latest entry among current holdings`() {
        fun holding(sec: Long, latest: String, extraEntries: List<PriceEntry> = emptyList()) = SecurityHistory(
            sec, 0,
            listOf(t(sec * 10, sec, BUY, "2026-03-02 10:00", 10 * ONE, 100_000_000)),
            listOf(PriceEntry(sec * 10, 110_000_000, at(latest))) + extraEntries,
        )
        val h1 = holding(1, "2026-12-10 10:00", listOf(PriceEntry(901, 90_000_000, at("2026-11-01 10:00"))))
        val h2 = holding(2, "2026-12-08 10:00", listOf(PriceEntry(902, 90_000_000, at("2026-11-01 10:00"))))
        val base = OverviewPortfolio.of(1, 0, CNY, null, listOf(h1, h2))

        val a = four(portfolios = listOf(base))
        assertEquals(at("2026-12-08 10:00"), a?.priceUpdatedAt)
        assertEquals(false, a?.pricePartial) // (b) every holding has an entry

        val closed = SecurityHistory(
            3, 0,
            listOf(t(30, 3, BUY, "2026-03-02 10:00", ONE, 100_000_000), t(31, 3, SELL, "2026-04-02 10:00", ONE, 100_000_000)),
            listOf(PriceEntry(30, 100_000_000, at("2026-10-01 10:00"))),
        )
        val c = four(portfolios = listOf(OverviewPortfolio.of(1, 0, CNY, null, listOf(h1, h2, closed))))
        assertEquals(at("2026-12-08 10:00"), c?.priceUpdatedAt)
        assertEquals(false, c?.pricePartial)

        val usd = OverviewPortfolio.of(2, 1, USD, null, listOf(holding(4, "2026-12-01 10:00")))
        val d = four(rates = emptyMap(), portfolios = listOf(base, usd))
        assertEquals(listOf(USD), d?.missing)
        assertEquals(at("2026-12-01 10:00"), d?.priceUpdatedAt)
    }

    @Test
    fun `M7-5_21 (added) a holding priced by fallback or not at all makes the time partial`() {
        val fallbackOnly = OverviewPortfolio.of(
            1, 0, CNY, null,
            listOf(SecurityHistory(1, 0, listOf(t(1, 1, BUY, "2026-03-02 10:00", ONE, 100_000_000)), emptyList())),
        )
        val o = four(portfolios = listOf(fallbackOnly))
        assertNull(o?.priceUpdatedAt)
        assertEquals(true, o?.pricePartial)
        val dividendOnly = OverviewPortfolio.of(
            1, 0, CNY, null,
            listOf(SecurityHistory(1, 0, listOf(t(1, 1, DIVIDEND, "2026-03-02 10:00", ONE, 0)), emptyList())),
        )
        val d = four(portfolios = listOf(dividendOnly))
        assertNull(d?.priceUpdatedAt)
        assertEquals(true, d?.pricePartial)
        assertEquals(0L, d?.totalMinor)
    }

    @Test
    fun `M7-5_14 portfolio order follows sortOrder, not MV`() {
        val o = four(portfolios = listOf(p1(1), p2(2), p3(0), p4(3)))
        assertEquals(listOf(3L, 1L, 2L, 4L), o?.portfolios?.map { it.portfolioId })
        assertEquals(listOf(157, 548, 287, 8), o?.portfolios?.map { it.shareMille })
    }

    @Test
    fun `M7-5_15 a USDT base converts CNY in`() {
        val o = runCatching {
            OverviewBuilder.build(listOf(plain(1, 0, CNY, 12_258_000, 11_736_000)), InvestRates(USDT, mapOf(CNY to 140_845L)), NOW, shanghai)
        }.getOrNull()
        assertEquals(USDT, o?.base)
        assertEquals(1_726_478L, o?.totalMinor)
        assertEquals(1_652_957L, o?.netInvestedMinor)
        assertEquals(73_521L, o?.plMinor)
        assertEquals(445L, o?.returnBp)
        assertEquals(listOf(CurrencyRow(CNY, 12_258_000, 140_845, 1_726_478, 1000)), o?.currencies)
    }

    @Test
    fun `M7-5_16 今年 comes from the injected now, not the system clock`() {
        val ref = four()
        val a = four(now = at("2027-02-01 10:00"))
        assertEquals(0L, a?.realizedThisYearMinor)
        assertEquals(ref?.copy(realizedThisYearMinor = 0), a)
        assertEquals(22_383_920L, a?.totalMinor)
        assertEquals(2_113_179L, a?.plMinor)
        assertEquals(1_042L, a?.returnBp)
        assertEquals(listOf(548, 287, 157, 8), a?.portfolios?.map { it.shareMille })
        assertEquals(at("2026-12-08 09:00"), a?.priceUpdatedAt)
        assertEquals(true, a?.pricePartial)

        val b = four(now = at("2025-12-31 23:59"))
        assertEquals(72_000L, b?.realizedThisYearMinor)
        assertEquals(ref?.copy(realizedThisYearMinor = 72_000), b)
    }

    @Test
    fun `M7-5_17 a sell at exactly 1 January 00_00 counts, 31 December 23_59 does not`() {
        fun testB(buyAt: String, sellAt: String) = SecurityHistory(
            12, 1,
            listOf(t(111, 12, BUY, buyAt, 100 * ONE, 100_000_000), t(112, 12, SELL, sellAt, 100 * ONE, 150_000_000)),
            emptyList(),
        )
        val a = four(portfolios = listOf(p1(extra = listOf(testB("2025-12-31 23:59", "2026-01-01 00:00"))), p2(), p3(), p4()))
        assertEquals(637_212L, a?.realizedThisYearMinor)
        assertEquals(22_383_920L, a?.totalMinor)
        assertEquals(2_113_179L, a?.plMinor)
        assertEquals(true, a?.pricePartial)

        val b = four(portfolios = listOf(p1(extra = listOf(testB("2025-12-31 23:58", "2025-12-31 23:59"))), p2(), p3(), p4()))
        assertEquals(632_212L, b?.realizedThisYearMinor)
        assertEquals(22_383_920L, b?.totalMinor)
        assertEquals(2_113_179L, b?.plMinor)
        assertEquals(true, b?.pricePartial)
    }

    @Test
    fun `M7-5_18 overview return ties round away from zero`() {
        fun buy100At2(price: Long) = SecurityHistory(
            1, 0,
            listOf(t(1, 1, BUY, "2026-03-02 10:00", 100 * ONE, 200_000_000)),
            listOf(PriceEntry(1, price, at("2026-12-01 10:00"))),
        )
        val a = four(portfolios = listOf(OverviewPortfolio.of(1, 0, CNY, null, listOf(buy100At2(200_050_000)))))
        assertEquals(20_005L, a?.totalMinor)
        assertEquals(5L, a?.plMinor)
        assertEquals(3L, a?.returnBp)
        val b = four(portfolios = listOf(OverviewPortfolio.of(1, 0, CNY, null, listOf(buy100At2(199_950_000)))))
        assertEquals(-5L, b?.plMinor)
        assertEquals(-3L, b?.returnBp)

        val usd = OverviewPortfolio.of(
            1, 0, USD, null,
            listOf(
                SecurityHistory(
                    1, 0,
                    listOf(t(1, 1, BUY, "2026-03-02 10:00", 20 * ONE, 200_000_000)),
                    listOf(PriceEntry(1, 200_050_000, at("2026-12-01 10:00"))),
                ),
            ),
        )
        val c = four(rates = mapOf(USD to 5_000_000L), portfolios = listOf(usd))
        assertEquals(20_005L, c?.totalMinor)
        assertEquals(5L, c?.plMinor)
        assertEquals(3L, c?.returnBp)
    }

    @Test
    fun `M7-5_19 realized this year is converted once per portfolio`() {
        val usd = OverviewPortfolio.of(
            1, 0, USD, null,
            listOf(
                SecurityHistory(
                    1, 0,
                    listOf(
                        t(1, 1, BUY, "2026-02-01 10:00", 2 * ONE, 1_000_000),
                        t(2, 1, SELL, "2026-03-01 10:00", ONE, 2_000_000),
                        t(3, 1, SELL, "2026-04-01 10:00", ONE, 2_000_000),
                    ),
                    emptyList(),
                ),
            ),
        )
        val o = runCatching { OverviewBuilder.build(listOf(usd), InvestRates(CNY, mapOf(USD to 1_500_000L)), NOW, shanghai) }.getOrNull()
        assertEquals(3L, o?.realizedThisYearMinor)
        assertEquals(listOf(DatedRealized(at("2026-03-01 10:00"), 1), DatedRealized(at("2026-04-01 10:00"), 1)), usd.sells)
    }

    @Test
    fun `M7-5_22 (added) OverviewPortfolio of carries every sell with its time, across securities`() {
        val p = p2()
        assertEquals(
            setOf(
                DatedRealized(at("2026-11-20 10:00"), 49_867),
                DatedRealized(at("2025-12-31 23:59"), 10_000),
                DatedRealized(at("2026-01-01 00:30"), 20_000),
            ),
            p.sells.toSet(),
        )
        assertEquals(3, p.sells.size)
        assertEquals(PortfolioSummary.of(p2Histories()), p.summary)
    }

    private fun p2Histories(): List<SecurityHistory> = listOf(
        SecurityHistory(
            21, 0,
            listOf(
                t(201, 21, BUY, "2026-02-10 10:00", 30 * ONE, 40_000_000_000, 100),
                t(202, 21, SELL, "2026-11-20 10:00", 10 * ONE, 45_000_000_000, 100),
            ),
            listOf(PriceEntry(2, 44_680_000_000, at("2026-12-09 21:00"))),
        ),
        SecurityHistory(
            22, 1,
            listOf(
                t(203, 22, BUY, "2025-06-01 10:00", 20 * ONE, 20_000_000_000),
                t(204, 22, SELL, "2025-12-31 23:59", 10 * ONE, 21_000_000_000),
                t(205, 22, SELL, "2026-01-01 00:30", 10 * ONE, 22_000_000_000),
            ),
            emptyList(),
        ),
        SecurityHistory(23, 2, emptyList(), emptyList()),
    )

    @Test
    fun `M7-5_23 (added) totals beyond a Long are refused loudly`() {
        val big = Long.MAX_VALUE / 2 + 1
        assertThrows(ArithmeticException::class.java) {
            OverviewBuilder.build(listOf(plain(1, 0, CNY, big, 0), plain(2, 1, CNY, big, 0)), InvestRates(CNY, emptyMap()), NOW, shanghai)
        }
        assertThrows(ArithmeticException::class.java) {
            OverviewBuilder.build(listOf(plain(1, 0, USD, Long.MAX_VALUE, 0)), InvestRates(CNY, mapOf(USD to 7_200_000L)), NOW, shanghai)
        }
    }

    // ---- Properties: M7-5.10, 5.11, 5.12 ----

    private val million = BigInteger.valueOf(1_000_000)

    private fun conv(a: Long, rate: Long): Long =
        InvestTradeGen.roundHalfAway(BigInteger.valueOf(a).multiply(BigInteger.valueOf(rate)), million).toLong()

    private val sellTimes = listOf(
        "2025-06-01 10:00", "2025-12-31 23:59", "2026-01-01 00:00", "2026-01-01 07:59",
        "2026-01-01 08:00", "2026-06-01 10:00", "2026-12-11 09:00",
    ).map { at(it) }

    private val zones = listOf(shanghai, ZoneId.of("UTC"), ZoneId.of("America/New_York"))

    private class Draw(val portfolios: List<OverviewPortfolio>, val base: InvestCurrency, val rates: Map<InvestCurrency, Long>, val zone: ZoneId)

    private fun draw(rnd: Random): Draw {
        if (rnd.nextInt(100) < 20) {
            // Return tie: N 20,000, MV 20,000 ± 5·(2j+1), so PL·10000/N = ±2.5·(2j+1).
            val j = rnd.nextLong(0, 1_000)
            val mv = if (rnd.nextBoolean()) 20_000 + 5 * (2 * j + 1) else 20_000 - 5 * (2 * j + 1)
            return Draw(listOf(plain(1, 0, CNY, mv, 20_000)), CNY, emptyMap(), shanghai)
        }
        val ccys = InvestCurrency.entries
        val base = ccys[rnd.nextInt(ccys.size)]
        val rates = ccys.filter { it != base && rnd.nextBoolean() }.associateWith { rnd.nextLong(1, 1_000_000_001) }
        val portfolios = List(rnd.nextInt(0, 7)) { i ->
            val sells = List(rnd.nextInt(0, 5)) {
                DatedRealized(sellTimes[rnd.nextInt(sellTimes.size)], rnd.nextLong(-1_000_000_000, 1_000_000_001))
            }
            plain(
                i + 1L, rnd.nextInt(0, 4), ccys[rnd.nextInt(ccys.size)],
                rnd.nextLong(0, 1_000_000_000_001), rnd.nextLong(-100_000_000_000, 1_000_000_000_001),
                if (rnd.nextBoolean()) rnd.nextInt(0, 101) * 100 else null, sells,
            )
        }
        return Draw(portfolios, base, rates, zones[rnd.nextInt(zones.size)])
    }

    private fun build(d: Draw, rates: Map<InvestCurrency, Long> = d.rates): Overview? =
        runCatching { OverviewBuilder.build(d.portfolios, InvestRates(d.base, rates), NOW, d.zone) }.getOrNull()

    @Test
    fun `M7-5_10 total, P-L, return and realized over the included portfolios`(): Unit = runBlocking {
        var tiesUp = 0
        var tiesDown = 0
        var withMissing = 0
        var withRealized = 0
        var total = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            total++
            val d = draw(Random(seed))
            val o = build(d)
            assertTrue("overview computed", o != null)
            o!!
            fun rate(c: InvestCurrency): Long? = if (c == d.base) 1_000_000L else d.rates[c]
            val included = d.portfolios.filter { rate(it.currency) != null }
            val mvBase = included.sumOf { conv(it.summary.marketValueMinor, rate(it.currency)!!) }
            val nBase = included.sumOf { conv(it.summary.netInvestedMinor, rate(it.currency)!!) }
            assertEquals("total", mvBase, o.totalMinor)
            assertEquals("ΣN_base", nBase, o.netInvestedMinor)
            assertEquals("P/L == total − ΣN_base", mvBase - nBase, o.plMinor)
            if (nBase > 0) {
                val ret = o.returnBp
                assertTrue("return known", ret != null)
                val pl = BigInteger.valueOf(o.plMinor).multiply(BigInteger.valueOf(10_000))
                val n = BigInteger.valueOf(nBase)
                val twice = BigInteger.valueOf(ret!!).multiply(n).subtract(pl).abs().shiftLeft(1)
                assertTrue("return bound", twice <= n)
                if (twice == n) {
                    assertTrue("tie away from zero", BigInteger.valueOf(ret).abs().multiply(n) > pl.abs())
                    if (ret > 0) tiesUp++ else tiesDown++
                }
            } else {
                assertNull("return null when ΣN ≤ 0", o.returnBp)
            }
            val missing = d.portfolios.filter { rate(it.currency) == null }.map { it.currency }.distinct().sorted()
            assertEquals("missing", missing, o.missing)
            if (missing.isNotEmpty()) withMissing++
            val byCcy = d.portfolios.groupBy { it.currency }
            assertEquals("currencies listed", byCcy.keys.sorted(), o.currencies.map { it.currency })
            for (row in o.currencies) {
                assertEquals("native total ${row.currency}", byCcy.getValue(row.currency).sumOf { it.summary.marketValueMinor }, row.marketValueMinor)
                assertEquals("rate shown ${row.currency}", rate(row.currency), row.rateE6)
            }
            val year = Instant.ofEpochMilli(NOW).atZone(d.zone).year
            val realized = included.sumOf { p ->
                val native = p.sells.filter { Instant.ofEpochMilli(it.occurredAt).atZone(d.zone).year == year }.sumOf { it.realizedMinor }
                conv(native, rate(p.currency)!!)
            }
            assertEquals("realized this year, converted once per portfolio", realized, o.realizedThisYearMinor)
            if (realized != 0L) withRealized++
            if (mvBase > 0) assertEquals("shares sum to 1000", 1000, o.portfolios.sumOf { it.shareMille ?: 0 })
        }
        assertTrue("≥ 5% positive return ties ($tiesUp / $total)", tiesUp * 20 >= total)
        assertTrue("≥ 5% negative return ties ($tiesDown / $total)", tiesDown * 20 >= total)
        assertTrue("missing currencies generated ($withMissing)", withMissing >= 100)
        assertTrue("realized this year generated ($withRealized)", withRealized >= 100)
    }

    @Test
    fun `M7-5_11 shares sum to 1000, and each is the floor or the ceiling`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 2000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val pool = listOf(0L) + List(3) { rnd.nextLong(0, 10_000_000_000_001) }
            var mvs = List(rnd.nextInt(1, 13)) {
                if (rnd.nextInt(100) < 50) pool[rnd.nextInt(pool.size)] else rnd.nextLong(0, 10_000_000_000_001)
            }
            if (mvs.sum() == 0L) mvs = listOf(1L) + mvs.drop(1)
            val ps = mvs.mapIndexed { i, mv -> plain(i + 1L, i, CNY, mv, 0) }
            val o = runCatching { OverviewBuilder.build(ps, InvestRates(CNY, emptyMap()), NOW, shanghai) }.getOrNull()
            assertTrue("overview computed", o != null)
            val shares = o!!.portfolios.map { it.shareMille }
            assertTrue("every share known", shares.all { it != null })
            val s = shares.map { it!! }
            assertEquals("Σ == 1000", 1000, s.sum())
            val sum = BigInteger.valueOf(mvs.sum())
            for (i in mvs.indices) {
                assertTrue("share ≥ 0", s[i] >= 0)
                val floor = BigInteger.valueOf(mvs[i]).multiply(BigInteger.valueOf(1000)).divide(sum).toInt()
                assertTrue("floor or ceiling: ${s[i]} vs $floor", s[i] == floor || s[i] == floor + 1)
                if (mvs[i] == 0L) assertEquals("zero MV → 0", 0, s[i])
                for (j in mvs.indices) {
                    if (mvs[i] > mvs[j]) assertTrue("monotonic", s[i] >= s[j])
                    if (mvs[i] == mvs[j] && i < j) assertTrue("ties favour the earlier sortOrder", s[i] >= s[j])
                }
            }
        }
    }

    @Test
    fun `M7-5_12 adding a missing rate never lowers the total`(): Unit = runBlocking {
        var exercised = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val d = draw(rnd)
            val before = build(d)
            assertTrue("overview computed", before != null)
            before!!
            if (before.missing.isEmpty()) return@checkAll
            exercised++
            val x = before.missing[rnd.nextInt(before.missing.size)]
            val after = build(d, d.rates + (x to rnd.nextLong(1, 1_000_000_001)))
            assertTrue("overview computed", after != null)
            after!!
            assertTrue("total' ≥ total", after.totalMinor >= before.totalMinor)
            assertFalse("X left missing", x in after.missing)
            assertEquals("other missing unchanged", before.missing - x, after.missing)
        }
        assertTrue("missing currencies exercised ($exercised)", exercised >= 200)
    }
}
