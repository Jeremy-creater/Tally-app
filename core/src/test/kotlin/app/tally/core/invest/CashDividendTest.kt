package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestTradeGen.ONE
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.CASH_DIVIDEND
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** F12-13 现金分红：金额、校验、重放、汇总、总览、现金、预览。数据全是假的。 */
class CashDividendTest {
    private val zone = InvestTradeGen.zone

    private fun buy(id: Long = 1, qty: Long = 100, price: Long = 10, fee: Long = 500, time: String = "2026-03-01 10:00", sec: Long = 1) =
        Trade(id, sec, BUY, at(time), qty * ONE, price * ONE, fee)

    private fun sell(id: Long = 3, qty: Long = 40, price: Long = 12, time: String = "2026-05-01 10:00", sec: Long = 1) =
        Trade(id, sec, SELL, at(time), qty * ONE, price * ONE, 0)

    private fun div(amount: Long = 3_000, id: Long = 2, time: String = "2026-04-01 10:00", sec: Long = 1) =
        Trade(id, sec, CASH_DIVIDEND, at(time), 0, 0, 0, gross = amount)

    private fun share(qty: Long = 10, id: Long = 4, time: String = "2026-03-15 10:00") =
        Trade(id, 1, DIVIDEND, at(time), qty * ONE, 0, 0)

    private fun position(vararg t: Trade): Position? =
        (runCatching { PositionReplay.of(t.toList()) }.getOrNull() as? ReplayResult.Ok)?.position

    /** The public figures of a position, without the dividend list. */
    private data class Figures(val qty: Long, val net: Long, val basis: Long, val realized: Long, val closed: Boolean, val last: Long?)

    private fun figures(vararg t: Trade): Figures? = position(*t)?.let {
        Figures(it.qtyE8, it.netInvestedMinor, it.basisMinor, it.realizedTotalMinor, it.closed, it.lastTradePriceE8)
    }

    // ---------- TradeMath ----------

    private fun amounts(q: Long, p: Long, fee: Long, gross: Long): TradeAmountsResult? =
        runCatching { TradeMath.amounts(CASH_DIVIDEND, q, p, fee, gross) }.getOrNull()

    @Test
    fun `M1 a cash dividend is just its amount, from 1 to the cap`() {
        for (g in listOf(1L, TradeMath.GROSS_MAX)) assertEquals(TradeAmountsResult.Ok(TradeAmounts(g, 0, 0)), amounts(0, 0, 0, g))
    }

    @Test
    fun `M2 an amount outside the range is refused`() {
        for (g in listOf(0L, -1L)) assertEquals(TradeAmountsResult.Err(TradeAmountError.GrossTooSmall), amounts(0, 0, 0, g))
        assertEquals(TradeAmountsResult.Err(TradeAmountError.GrossOverCap), amounts(0, 0, 0, TradeMath.GROSS_MAX + 1))
    }

    @Test
    fun `M3 quantity, price and fee never change a cash dividend's amounts`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 500), Arb.long(1L..TradeMath.GROSS_MAX), Arb.long(), Arb.long(), Arb.long()) { g, q, p, f ->
            assertEquals(TradeAmountsResult.Ok(TradeAmounts(g, 0, 0)), amounts(q, p, f, g))
        }
    }

    // ---------- TradeDraftValidator ----------

    private val now = at("2026-12-16 12:00")

    private fun draft(gross: String, quantity: String = "", price: String = "", fee: String = "", occurredAt: Long = now) =
        TradeDraft(CASH_DIVIDEND, 1, quantity, price, fee, occurredAt, gross = gross)

    private fun valid(gross: Long, time: Long = now, note: String? = null) = TradeDraftResult.Valid(
        CASH_DIVIDEND, 1, 0, 0, 0, TradeAmounts(gross, 0, 0), time, note,
    )

    private fun errors(d: TradeDraft): Map<TradeDraftField, String> =
        (TradeDraftValidator.validate(d, now) as? TradeDraftResult.Invalid)?.errors?.mapValues { it.value.message } ?: emptyMap()

    @Test
    fun `V1 the typed amount becomes gross, the time is cut to the minute, the note trimmed`() {
        val d = draft("123.45", occurredAt = at("2026-06-01 10:00") + 59_999).copy(note = " 到账 ")
        assertEquals(valid(12_345, at("2026-06-01 10:00"), "到账"), TradeDraftValidator.validate(d, now))
    }

    @Test
    fun `V2 leftover quantity, price and fee text never blocks saving`() {
        val d = draft("1", quantity = "abc", price = "-1", fee = "9.999").copy(openingByUnitPrice = true)
        assertEquals(valid(100), TradeDraftValidator.validate(d, now))
    }

    @Test
    fun `V3 a bad amount is reported on the amount, and nothing else`() {
        val cases = mapOf(
            "" to "请填金额", "0" to "金额要大于 0", "-5" to "金额不能是负数",
            "1.234" to "金额最多 2 位小数", "abc" to "金额要填数字",
        )
        for ((text, message) in cases) assertEquals(text, mapOf(TradeDraftField.GROSS to message), errors(draft(text)))
    }

    @Test
    fun `V4 the smallest and the largest amounts`() {
        assertEquals(valid(1), TradeDraftValidator.validate(draft("0.01"), now))
        assertEquals(valid(TradeMath.GROSS_MAX), TradeDraftValidator.validate(draft("100000000000.00"), now))
        assertEquals(mapOf(TradeDraftField.GROSS to "金额太大"), errors(draft("100000000000.01")))
    }

    @Test
    fun `V5 future time and missing security are still refused`() {
        assertEquals(valid(100), TradeDraftValidator.validate(draft("1"), now))
        assertEquals(setOf(TradeDraftField.TIME), errors(draft("1", occurredAt = now + 1)).keys)
        assertEquals(setOf(TradeDraftField.SECURITY, TradeDraftField.GROSS), errors(draft("").copy(securityId = null)).keys)
    }

    @Test
    fun `V6 an opening holding still calls its amount cost`() {
        val d = TradeDraft(OPENING, 1, "1", "", "", now)
        assertEquals("请填成本", errors(d)[TradeDraftField.GROSS])
        assertEquals("请填金额", errors(draft(""))[TradeDraftField.GROSS])
    }

    @Test
    fun `V7 any amount round trips through its text whatever the other boxes hold`(): Unit = runBlocking {
        val junk = listOf("", "abc", "-1", "0", "5", "1e3", "9.999999999")
        checkAll(PropTestConfig(iterations = 500), Arb.long(1L..TradeMath.GROSS_MAX), Arb.long()) { g, seed ->
            val r = Random(seed)
            val d = draft(FeeParser.formatPlain(g), junk.random(r), junk.random(r), junk.random(r))
            assertEquals(valid(g), TradeDraftValidator.validate(d, now))
        }
    }

    // ---------- PositionReplay ----------

    @Test
    fun `R1 a cash dividend lowers net and adds to realized, quantity and basis stay`() {
        assertEquals(Figures(100 * ONE, 97_500, 100_500, 3_000, false, 10 * ONE), figures(buy(), div()))
        assertEquals(listOf(DividendRealized(2, 3_000)), position(buy(), div())?.dividends)
    }

    @Test
    fun `R2 a later sell realizes the same as without the dividend`() {
        assertEquals(Figures(60 * ONE, 49_500, 60_300, 10_800, false, 12 * ONE), figures(buy(), div(), sell()))
        assertEquals(listOf(SellRealized(3, 7_800)), position(buy(), div(), sell())?.sells)
    }

    @Test
    fun `R3 a dividend with nothing held only adds to realized`() {
        assertEquals(Figures(0, 0, 0, 3_000, true, null), figures(div()))
    }

    @Test
    fun `R4 a dividend between rounds does not carry into the next one`() {
        val all = sell(qty = 100, time = "2026-03-10 10:00")
        val again = buy(id = 5, qty = 10, fee = 0, time = "2026-06-01 10:00")
        assertEquals(Figures(10 * ONE, 10_000, 10_000, 22_500, false, 10 * ONE), figures(buy(), all, div(), again))
    }

    @Test
    fun `R5 at the same minute the id decides`() {
        val b = buy(id = 10, qty = 10, fee = 0)
        val before = div(id = 9, time = "2026-03-01 10:00")
        val after = div(id = 11, time = "2026-03-01 10:00")
        assertEquals(10_000L, position(b, before)?.netInvestedMinor)
        assertEquals(10_000L, position(before, b)?.netInvestedMinor)
        assertEquals(7_000L, position(b, after)?.netInvestedMinor)
        assertEquals(7_000L, position(after, b)?.netInvestedMinor)
    }

    @Test
    fun `R6 net can go to zero or below and then there is no return rate`() {
        for ((amount, net) in listOf(200_000L to -99_500L, 100_500L to 0L)) {
            val p = position(buy(), div(amount))
            assertEquals(net, p?.netInvestedMinor)
            val m = HoldingMetrics.of(p!!, CurrentPrice.Entered(10 * ONE, 0))
            assertNull(m.returnBp)
            assertEquals(net < 0, m.dilutedCostE8!! < 0)
        }
    }

    @Test
    fun `R7 share dividends behave as before next to a cash dividend`() {
        assertEquals(Figures(110 * ONE, 100_500, 100_500, 0, false, 10 * ONE), figures(buy(), share()))
        assertEquals(Figures(110 * ONE, 97_500, 100_500, 3_000, false, 10 * ONE), figures(buy(), share(), div()))
    }

    @Test
    fun `R8 a cash dividend adds no shares to sell`() {
        val r = runCatching { PositionReplay.of(listOf(buy(), div(), sell(qty = 101))) }.getOrNull()
        assertEquals(SellExceedsHolding(3, 100 * ONE, 101 * ONE), r)
    }

    /** Buys, sells, share dividends, openings and cash dividends; some sequences oversell. */
    private fun history(rnd: Random): List<Trade> {
        val base = InvestTradeGen.accepted(rnd, listOf(1L), large = false, maxPerSecurity = 8)
        var id = base.size.toLong()
        fun time() = InvestTradeGen.minutes.random(rnd)
        val extra = buildList {
            if (rnd.nextBoolean()) add(Trade(++id, 1, OPENING, time(), rnd.nextLong(1, 1_000) * ONE, 0, 0, gross = rnd.nextLong(1, 1_000_000)))
            if (rnd.nextBoolean()) add(Trade(++id, 1, CASH_DIVIDEND, time(), 0, 0, 0, gross = rnd.nextLong(1, 100_000)))
            if (rnd.nextInt(4) == 0) add(Trade(++id, 1, SELL, time(), rnd.nextLong(1, 100) * ONE * 100, ONE, 0))
        }
        return base + extra
    }

    @Test
    fun `R9 inserting a cash dividend of x changes only realized and net`(): Unit = runBlocking {
        var lowered = 0
        var kept = 0
        var rejected = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val trades = history(rnd)
            val x = rnd.nextLong(1, 1_000_000_001)
            val extra = Trade(rnd.nextLong(1_000, 2_000).let { if (rnd.nextBoolean()) it else -it }, 1, CASH_DIVIDEND, InvestTradeGen.minutes.random(rnd), 0, 0, 0, gross = x)
            val without = runCatching { PositionReplay.of(trades) }.getOrNull()
            val with = runCatching { PositionReplay.of(trades + extra) }.getOrNull()
            if (without !is ReplayResult.Ok) {
                rejected++
                assertEquals(without, with)
                return@checkAll
            }
            assertTrue("accepted stays accepted: $with", with is ReplayResult.Ok)
            val a = without.position
            val b = (with as ReplayResult.Ok).position
            var q = 0L
            var inserted = false
            var held = false
            for (t in (trades + extra).sortedWith(compareBy<Trade>({ it.occurredAt }, { it.id }))) {
                if (t.id == extra.id) {
                    inserted = true
                    held = q > 0
                } else {
                    q += if (t.type == SELL) -t.qtyE8 else t.qtyE8
                    if (inserted && q == 0L) held = false
                }
            }
            if (held) lowered++ else kept++
            assertEquals(a.qtyE8, b.qtyE8)
            assertEquals(a.basisMinor, b.basisMinor)
            assertEquals(a.lastTradePriceE8, b.lastTradePriceE8)
            assertEquals(a.sells, b.sells)
            assertEquals(a.realizedTotalMinor + x, b.realizedTotalMinor)
            assertEquals(a.netInvestedMinor - if (held) x else 0L, b.netInvestedMinor)
        }
        assertTrue("lowered $lowered", lowered >= 100)
        assertTrue("kept $kept", kept >= 100)
        assertTrue("rejected $rejected", rejected >= 100)
    }

    // ---------- PortfolioSummary ----------

    private fun history(id: Long, vararg t: Trade) = SecurityHistory(id, 0, t.map { it.copy(securityId = id) }, emptyList())

    private fun summary(vararg s: SecurityHistory): PortfolioSummary? = runCatching { PortfolioSummary.of(s.toList()) }.getOrNull()

    @Test
    fun `P1 a security with only cash dividends is listed as closed by dividend`() {
        val s = summary(history(1, div()))
        assertEquals(
            PortfolioSummary(0, 0, 0, null, 3_000, emptyList(), listOf(ClosedRow(1, 3_000, at("2026-04-01 10:00"), true)), emptyList(), false),
            s,
        )
    }

    @Test
    fun `P2 the date is the latest cash dividend whatever the list order`() {
        val later = div(500, id = 7, time = "2026-05-02 10:00")
        for (s in listOf(summary(history(1, div(), later)), summary(history(1, later, div())))) {
            assertEquals(listOf(ClosedRow(1, 3_500, at("2026-05-02 10:00"), true)), s?.closed)
        }
    }

    @Test
    fun `P3 a sold out security keeps its last sell date after a later dividend`() {
        val all = sell(qty = 100, time = "2026-03-01 11:00")
        val s = summary(history(1, buy(), all, div(time = "2026-05-01 10:00")))
        assertEquals(listOf(ClosedRow(1, 22_500, at("2026-03-01 11:00"), false)), s?.closed)
    }

    @Test
    fun `P4 a dividend raises floating profit and realized`() {
        val price = listOf(PriceEntry(1, 10 * ONE, at("2026-06-01 10:00")))
        val s = summary(SecurityHistory(1, 0, listOf(buy(), div()), price))
        assertEquals(listOf(100_000L, 2_500L, 3_000L), listOf(s?.marketValueMinor, s?.plMinor, s?.realizedAllMinor))
    }

    @Test
    fun `P5 sell dates and dividend dates sort together, newest first, ties by id`() {
        val soldApril = history(3, buy(), sell(qty = 100, time = "2026-04-01 10:00"))
        val divMay = history(2, div(time = "2026-05-01 10:00"))
        val soldMay = history(1, buy(), sell(qty = 100, time = "2026-05-01 10:00"))
        assertEquals(listOf(1L, 2L, 3L), summary(soldApril, divMay, soldMay)?.closed?.map { it.securityId })
    }

    @Test
    fun `P6 the three columns partition any mix of securities and realized adds up`(): Unit = runBlocking {
        var dividendOnly = 0
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val rnd = Random(seed)
            val secs = (1L..rnd.nextLong(1, 6)).map { id ->
                when (rnd.nextInt(4)) {
                    0 -> history(id)
                    1 -> { dividendOnly++; history(id, *Array(rnd.nextInt(1, 4)) { div(rnd.nextLong(1, 1_000), id = it + 1L) }) }
                    2 -> history(id, buy(), div())
                    else -> history(id, buy(), sell(qty = 100), div(time = "2026-06-01 10:00"))
                }
            }
            val s = summary(*secs.toTypedArray())
            assertTrue("summary computed", s != null)
            val ids = s!!.holdings.map { it.securityId } + s.closed.map { it.securityId } + s.noTrade
            assertEquals(secs.map { it.securityId }, ids.sorted())
            assertEquals(secs.sumOf { position(*it.trades.toTypedArray())!!.realizedTotalMinor }, s.realizedAllMinor)
        }
        assertTrue("dividend only $dividendOnly", dividendOnly >= 50)
    }

    // ---------- OverviewBuilder ----------

    private fun portfolio(id: Long, vararg s: SecurityHistory, currency: InvestCurrency = CNY) =
        OverviewPortfolio.of(id, id.toInt(), currency, null, s.toList())

    private val rates = InvestRates(CNY, mapOf(USD to 7_100_000L))

    private fun overview(portfolios: List<OverviewPortfolio>, cash: CashBook? = null, time: String = "2026-12-16 12:00"): Overview =
        OverviewBuilder.build(portfolios, rates, at(time), zone, cash)

    @Test
    fun `O1 a dividend counts in the year of its date`() {
        for ((time, year) in listOf("2026-12-31 23:59" to 0L, "2027-01-01 00:00" to 3_000L)) {
            val p = runCatching { portfolio(1, history(1, div(time = time))) }.getOrNull()
            assertEquals(3_000L, p?.summary?.realizedAllMinor)
            assertEquals(time, year, overview(listOf(p!!), time = "2027-06-01 10:00").realizedThisYearMinor)
        }
    }

    @Test
    fun `O2 dividends and sells add up across portfolios`() {
        val result = runCatching {
            overview(listOf(portfolio(1, history(1, div())), portfolio(2, history(2, buy(), sell()))))
        }.getOrNull()
        assertEquals(3_000L + 7_800L, result?.realizedThisYearMinor)
    }

    @Test
    fun `O3 this year is the sells plus the dividends dated in it`(): Unit = runBlocking {
        val days = listOf("2025-12-31 23:59", "2026-01-01 00:00", "2026-06-01 10:00", "2027-01-01 00:00")
        checkAll(PropTestConfig(iterations = 200), Arb.long()) { seed ->
            val rnd = Random(seed)
            val divs = List(rnd.nextInt(1, 5)) { div(rnd.nextLong(1, 100_000), id = it + 10L, time = days.random(rnd)) }
            val sold = history(2, buy(time = "2025-01-01 10:00"), sell(time = "2026-05-01 10:00"))
            val result = runCatching {
                overview(listOf(portfolio(1, history(1, *divs.toTypedArray())), portfolio(2, sold)))
            }.getOrNull()
            val expected = 7_800L + divs.filter { it.occurredAt >= at("2026-01-01 00:00") && it.occurredAt < at("2027-01-01 00:00") }.sumOf { it.gross }
            assertEquals(expected, result?.realizedThisYearMinor)
        }
    }

    // ---------- CashLedger and the cash figures ----------

    private fun yuan(x: Long) = x * 100_000_000L

    private fun transferIn(e8: Long, c: InvestCurrency = CNY, id: Long = 1) =
        CashEntry(id, at("2026-01-01 10:00"), CashKind.IN, c, e8, "", "")

    private fun flow(c: InvestCurrency, vararg t: Trade) = CashLedger.tradeFlow(c, t.toList())

    @Test
    fun `C1 the flow itemises buys, sells and cash dividends`() {
        assertEquals(TradeFlow(CNY, 100_500, 48_000, 3_000), flow(CNY, buy(), sell(), div(), share()))
    }

    @Test
    fun `C2 a currency with only dividends still gets a cash line`() {
        val book = CashLedger.build(listOf(transferIn(yuan(1))), emptyList(), listOf(TradeFlow(HKD, 0, 0, 3_000)))
        val line = book.lines.firstOrNull { it.currency == HKD }
        assertEquals(CashLine(HKD, dividendE8 = 3_000_000_000), line)
        assertEquals(3_000_000_000L, line?.balanceE8)
    }

    @Test
    fun `G2 dividends of several flows of one currency add up and survive a flow without any`() {
        val flows = listOf(TradeFlow(CNY, 0, 0, 3_000), TradeFlow(CNY, 0, 0, 500), TradeFlow(CNY, 0, 700, 0))
        val line = CashLedger.build(listOf(transferIn(yuan(1))), emptyList(), flows).lines.single()
        assertEquals(3_500_000_000L, line.dividendE8)
        assertEquals(yuan(1) + 700_000_000L + 3_500_000_000L, line.balanceE8)
    }

    @Test
    fun `C3 dividends alone do not switch the cash book on`() {
        val book = CashLedger.build(emptyList(), emptyList(), listOf(TradeFlow(CNY, 0, 0, 3_000)))
        assertFalse(book.active)
        assertEquals(emptyList<CashLine>(), book.lines)
        assertNull(runCatching { overview(listOf(portfolio(1, history(1, div()))), book) }.getOrThrow().cash)
    }

    @Test
    fun `C4 a dividend raises cash, assets and total profit, not the principal`() {
        val trades = listOf(buy(), div())
        val p = portfolio(1, SecurityHistory(1, 0, trades, listOf(PriceEntry(1, 10 * ONE, at("2026-06-01 10:00")))))
        val book = CashLedger.build(listOf(transferIn(yuan(5_000))), emptyList(), listOf(CashLedger.tradeFlow(CNY, trades)))
        val c = overview(listOf(p), book).cash!!
        assertEquals(402_500_000_000L, c.cash.single().balanceE8)
        assertEquals(listOf(500_000L, 502_500L, 2_500L, 0L), listOf(c.principalMinor, c.assetsMinor, c.plMinor, c.fxPlMinor))
        assertEquals(50L, c.returnBp)
    }

    @Test
    fun `C5 a foreign dividend is investment profit, not exchange profit`() {
        val trades = listOf(Trade(1, 1, BUY, at("2026-03-01 10:00"), 10 * ONE, 50 * ONE, 0), div(1_234))
        val p = portfolio(1, SecurityHistory(1, 0, trades, listOf(PriceEntry(1, 50 * ONE, at("2026-06-01 10:00")))), currency = USD)
        val x = Exchange(1, at("2026-02-01 10:00"), CNY, 710_000, USD, yuan(1_000), "", "")
        val book = CashLedger.build(emptyList(), listOf(x), listOf(CashLedger.tradeFlow(USD, trades)))
        val c = overview(listOf(p), book).cash!!
        assertEquals(listOf(8_761L, 0L, 710_000L), listOf(c.plMinor, c.fxPlMinor, c.principalMinor))
    }

    @Test
    fun `C6 a dividend in a currency without a rate is left out and reported`() {
        val entries = listOf(transferIn(yuan(100)))
        fun o(amount: Long) = OverviewBuilder.build(
            emptyList(), InvestRates(CNY, emptyMap()), at("2026-12-16 12:00"), zone,
            CashLedger.build(entries, emptyList(), listOf(TradeFlow(USD, 0, 0, amount))),
        )
        val with = o(3_000)
        assertEquals(listOf(USD), with.missing)
        assertEquals(o(0).cash!!.assetsMinor, with.cash!!.assetsMinor)
        assertEquals(o(0).cash!!.plMinor, with.cash!!.plMinor)
    }

    @Test
    fun `C7 the return rate includes the dividend and is absent without positive principal`() {
        fun c(entry: CashEntry) = overview(emptyList(), CashLedger.build(listOf(entry), emptyList(), listOf(TradeFlow(CNY, 0, 0, 3_000)))).cash!!
        assertEquals(3_000L, c(transferIn(yuan(1_000))).plMinor)
        assertEquals(300L, c(transferIn(yuan(1_000))).returnBp)
        assertNull(c(transferIn(yuan(1_000)).copy(kind = CashKind.OUT)).returnBp)
    }

    @Test
    fun `C8 an overflowing dividend throws instead of wrapping`() {
        val entries = listOf(transferIn(yuan(1)))
        assertThrows(ArithmeticException::class.java) {
            CashLedger.build(entries, emptyList(), listOf(TradeFlow(CNY, 0, 0, Long.MAX_VALUE / 1_000)))
        }
        val half = Long.MAX_VALUE / 1_000_000
        assertThrows(ArithmeticException::class.java) {
            CashLedger.build(entries, emptyList(), listOf(TradeFlow(CNY, 0, half, half))).lines.single().balanceE8
        }
    }

    @Test
    fun `C9 adding a dividend of x adds x to cash, assets and profit and nothing to principal or exchange`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 300), Arb.long()) { seed ->
            val rnd = Random(seed)
            val foreign = rnd.nextBoolean()
            val c = if (foreign) USD else CNY
            val x = rnd.nextLong(1, 10_000_000)
            val entries = listOf(transferIn(rnd.nextLong(1, yuan(1_000_000)), c), transferIn(yuan(1), CNY, 2))
            val exchanges = if (rnd.nextBoolean()) listOf(Exchange(1, at("2026-02-01 10:00"), CNY, rnd.nextLong(1, 1_000_000), USD, rnd.nextLong(1, yuan(10_000)), "", "")) else emptyList()
            val base = TradeFlow(c, rnd.nextLong(0, 1_000_000), rnd.nextLong(0, 1_000_000), rnd.nextLong(0, 1_000))
            val r = InvestRates(CNY, mapOf(USD to rnd.nextLong(1_000_000, 10_000_000)))
            fun o(f: TradeFlow) = OverviewBuilder.build(emptyList(), r, at("2026-12-16 12:00"), zone, CashLedger.build(entries, exchanges, listOf(f))).cash!!
            val a = o(base)
            val b = o(base.copy(dividendMinor = base.dividendMinor + x))
            val before = a.cash.single { it.currency == c }.balanceE8
            val after = b.cash.single { it.currency == c }.balanceE8
            assertEquals(before + x * 1_000_000, after)
            assertEquals(a.principalMinor, b.principalMinor)
            assertEquals(a.fxPlMinor, b.fxPlMinor)
            val expected = (r.convertE8(after, c) as Converted.Ok).minor - (r.convertE8(before, c) as Converted.Ok).minor
            assertEquals(expected, b.assetsMinor - a.assetsMinor)
            assertEquals(expected, b.plMinor - a.plMinor)
            assertTrue(Math.abs(expected - (r.convert(x, c) as Converted.Ok).minor) <= 1)
            assertEquals(expected, (b.plMinor - b.fxPlMinor) - (a.plMinor - a.fxPlMinor))
        }
    }

    @Test
    fun `C10 the flow ignores order and adds over any split`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 300), Arb.long()) { seed ->
            val rnd = Random(seed)
            val trades = history(rnd) + div(rnd.nextLong(1, 100_000), id = 500)
            val (a, b) = trades.partition { rnd.nextBoolean() }
            val whole = flow(CNY, *trades.toTypedArray())
            val fa = flow(CNY, *a.toTypedArray())
            val fb = flow(CNY, *b.toTypedArray())
            assertEquals(trades.filter { it.type == CASH_DIVIDEND }.sumOf { it.gross }, whole.dividendMinor)
            assertEquals(TradeFlow(CNY, fa.buyMinor + fb.buyMinor, fa.sellMinor + fb.sellMinor, fa.dividendMinor + fb.dividendMinor), whole)
            assertEquals(whole, flow(CNY, *trades.shuffled(rnd).toTypedArray()))
        }
    }

    // ---------- TradePreview ----------

    private fun preview(trades: List<Trade>, draft: Trade): PreviewResult? = runCatching { TradePreview.after(trades, draft) }.getOrNull()

    @Test
    fun `T1 the preview of a dividend on a holding shows the lower diluted cost`() {
        assertEquals(
            PreviewResult.Ok(DraftPreview(100 * ONE, 97_500, InvestRounding.dilutedCostE8(97_500, 100 * ONE), null, InvestRounding.dilutedCostE8(100_500, 100 * ONE))),
            preview(listOf(buy()), div(id = TradePreview.NEW_ID)),
        )
    }

    @Test
    fun `T2 the preview of a dividend with nothing held`() {
        assertEquals(PreviewResult.Ok(DraftPreview(0, 0, null, null, null)), preview(emptyList(), div(id = TradePreview.NEW_ID)))
    }

    @Test
    fun `T3 turning a buy that a sell needs into a dividend is an oversell`() {
        val r = preview(listOf(buy(), sell()), div(id = 1, time = "2026-03-01 10:00"))
        assertEquals(PreviewResult.Oversell(SellExceedsHolding(3, 0, 40 * ONE)), r)
    }

    @Test
    fun `T4 the preview equals the replay of the edited list`(): Unit = runBlocking {
        var ok = 0
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val rnd = Random(seed)
            val trades = InvestTradeGen.accepted(rnd, listOf(1L), large = false, maxPerSecurity = 6)
            val id = if (trades.isNotEmpty() && rnd.nextBoolean()) trades.random(rnd).id else TradePreview.NEW_ID
            val draft = Trade(id, 1, CASH_DIVIDEND, InvestTradeGen.minutes.random(rnd), 0, 0, 0, gross = rnd.nextLong(1, 100_000))
            val replayed = runCatching { PositionReplay.of(trades.filter { it.id != id } + draft) }.getOrNull()
            val r = preview(trades, draft)
            if (replayed is ReplayResult.Ok) {
                ok++
                val p = replayed.position
                val got = (r as? PreviewResult.Ok)?.preview
                assertEquals(listOf(p.qtyE8, p.netInvestedMinor), listOf(got?.qtyE8, got?.netInvestedMinor))
                assertEquals(InvestRounding.dilutedCostE8(p.netInvestedMinor, p.qtyE8), got?.dilutedCostE8)
                assertNull(got?.realizedMinor)
            } else {
                assertEquals(replayed, (r as? PreviewResult.Oversell)?.error)
            }
        }
        assertTrue("accepted $ok", ok >= 50)
    }
}
