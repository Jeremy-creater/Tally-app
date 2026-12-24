package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.time.YearMonth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** F16：现金余额、净转入、总览里的资金部分、资金记录的校验、流水混排。数据全是假的。 */
class CashLedgerTest {
    private val zone = InvestTradeGen.zone
    private val now = at("2026-12-16 12:00")

    private fun entry(
        id: Long, kind: CashKind, currency: InvestCurrency, amountE8: Long, time: String = "2026-12-01 10:00",
    ) = CashEntry(id, at(time), kind, currency, amountE8, "", "")

    private fun exchange(
        id: Long, from: InvestCurrency, fromMinor: Long, to: InvestCurrency, toE8: Long, fromExternal: Boolean = true, toExternal: Boolean = true,
    ) = Exchange(id, at("2026-12-02 10:00"), from, fromMinor, to, toE8, "", "", fromExternal, toExternal)

    private fun yuan(x: Long) = x * 100_000_000L // 元 → 放大 1e8

    // ---- 现金簿：什么时候算“有资金” ----

    @Test
    fun `without cash records or exchanges the book is inactive and empty`() {
        val book = CashLedger.build(emptyList(), emptyList(), listOf(TradeFlow(CNY, 3_000_000, 0)))
        assertFalse(book.active)
        assertEquals(emptyList<CashLine>(), book.lines)
    }

    @Test
    fun `any exchange makes the book active, whatever its legacy source and destination flags`() {
        for (from in listOf(true, false)) for (to in listOf(true, false)) {
            val book = CashLedger.build(emptyList(), listOf(exchange(1, CNY, 100, USDT, 100_000_000, from, to)), emptyList())
            assertTrue("$from $to", book.active)
        }
    }

    // ---- 兑换一律动现金（PRD F16-3，0.12.0）：旧的“账本外/账本内”标记不再起作用 ----

    @Test
    fun `yuan into another currency is a transfer in of that currency, the yuan side never touches yuan cash`() {
        val entries = listOf(entry(1, CashKind.IN, CNY, yuan(100_000))) // 手动转入的人民币，用来买 A 股
        val book = CashLedger.build(entries, listOf(exchange(1, CNY, 8_000_000, USDT, 1_111_122_223_333)), emptyList())
        val cny = book.lines.single { it.currency == CNY }
        val usdt = book.lines.single { it.currency == USDT }
        assertEquals(yuan(100_000), cny.balanceE8) // 人民币现金一分没动
        assertEquals(0L, cny.exchangeOutE8)
        assertEquals(yuan(80_000), cny.extInE8) // 本金：花掉的人民币 = 换入的 USDT × 这笔自己的汇率
        assertEquals(1_111_122_223_333L, usdt.balanceE8)
        assertEquals(1_111_122_223_333L, usdt.exchangeInE8)
        assertEquals(0L, usdt.extOutE8)
    }

    @Test
    fun `another currency back into yuan is a transfer out of that currency, and takes the yuan received off the principal`() {
        val book = CashLedger.build(
            listOf(entry(1, CashKind.IN, USDT, yuan(1_000))),
            listOf(exchange(1, USDT, 50_000, CNY, yuan(3_600))),
            emptyList(),
        )
        val usdt = book.lines.single { it.currency == USDT }
        val cny = book.lines.single { it.currency == CNY }
        assertEquals(yuan(500), usdt.balanceE8) // 1000 − 500
        assertEquals(0L, cny.balanceE8) // 拿回的人民币进了银行卡，不进账本现金
        assertEquals(-yuan(3_600), cny.exchangeNetE8)
    }

    @Test
    fun `an exchange between two non-yuan currencies moves cash on both sides and leaves the principal alone`() {
        val book = CashLedger.build(
            listOf(entry(1, CashKind.IN, USDT, yuan(1_000))),
            listOf(exchange(1, USDT, 50_000, HKD, yuan(3_900))),
            emptyList(),
        )
        assertEquals(yuan(500), book.lines.single { it.currency == USDT }.balanceE8)
        assertEquals(yuan(3_900), book.lines.single { it.currency == HKD }.balanceE8)
        assertEquals(0L, book.lines.sumOf { it.exchangeNetE8 })
    }

    @Test
    fun `the legacy source and destination flags decide nothing, only the currencies do`() {
        val entries = listOf(entry(1, CashKind.IN, USDT, yuan(1_000)))
        for ((from, to) in listOf(CNY to USDT, USDT to CNY, USDT to HKD)) {
            val x = { f: Boolean, t: Boolean -> listOf(exchange(1, from, 50_000, to, yuan(3_600), f, t)) }
            val reference = CashLedger.build(entries, x(true, true), emptyList())
            for (f in listOf(true, false)) for (t in listOf(true, false)) {
                assertEquals("$from→$to $f $t", reference, CashLedger.build(entries, x(f, t), emptyList()))
            }
        }
    }

    // ---- 示例：8 万人民币换 11111.22223333 USDT，再转入 10 万，分批买入 ----

    private val scenarioEntries = listOf(entry(1, CashKind.IN, CNY, yuan(100_000)))
    private val scenarioExchange = exchange(1, CNY, 8_000_000, USDT, 1_111_122_223_333)
    private val scenarioFlows = listOf(TradeFlow(CNY, 3_000_000, 0), TradeFlow(USDT, 900_000, 0))

    @Test
    fun `the 80 thousand yuan exchange credits USDT cash and counts as principal without any yuan transfer record`() {
        val book = CashLedger.build(scenarioEntries, listOf(scenarioExchange), scenarioFlows)
        val cny = book.lines.single { it.currency == CNY }
        val usdt = book.lines.single { it.currency == USDT }
        // 人民币：转入 10 万，买入 3 万 → 剩 7 万；兑换里的人民币是银行卡，不扣人民币现金
        assertEquals(yuan(70_000), cny.balanceE8)
        assertEquals(yuan(80_000), cny.extInE8)
        // USDT：兑入 11111.22223333，买入 9000 → 2111.22223333
        assertEquals(211_122_223_333L, usdt.balanceE8)
        assertEquals(listOf(CNY, USDT), book.lines.map { it.currency })
    }

    @Test
    fun `with no yuan cash at all, exchanging into USDT still leaves yuan cash at zero, not negative`() {
        val book = CashLedger.build(emptyList(), listOf(scenarioExchange), emptyList())
        assertEquals(0L, book.lines.single { it.currency == CNY }.balanceE8)
        assertEquals(1_111_122_223_333L, book.lines.single { it.currency == USDT }.balanceE8)
    }

    @Test
    fun `trade flow counts buys, sells and opening holdings with fees, and ignores dividends`() {
        val trades = listOf(
            Trade(1, 1, BUY, at("2026-12-01 10:00"), 100_000_000, 1_000_000_000, 0),
            Trade(2, 1, SELL, at("2026-12-02 10:00"), 50_000_000, 1_200_000_000, 100),
            Trade(3, 1, DIVIDEND, at("2026-12-03 10:00"), 1_000_000, 500_000_000, 0, gross = 7_777),
            Trade(4, 1, OPENING, at("2026-12-04 10:00"), 100_000_000, 0, 0, gross = 100_000),
        )
        val flow = CashLedger.tradeFlow(CNY, trades)
        // 买入 1 份 × 10 元 = 10.00；卖出 0.5 份 × 12 元 = 6.00，手续费 1.00 → 拿回 5.00；期初持仓成本 1000.00 也要扣（F14-7，需求变了：以前不扣）；分红不动现金
        assertEquals(TradeFlow(CNY, buyMinor = 1_000 + 100_000, sellMinor = 500), flow)
    }

    @Test
    fun `an opening holding is charged as cost plus fee`() {
        val t = Trade(1, 1, OPENING, at("2026-12-04 10:00"), 10_000_000_000, 0, 500, gross = 300_000)
        assertEquals(TradeFlow(CNY, 300_500, 0), CashLedger.tradeFlow(CNY, listOf(t)))
    }

    @Test
    fun `opening cost at the smallest and the largest legal amounts`() {
        fun o(id: Long, gross: Long, fee: Long) = Trade(id, 1, OPENING, at("2026-12-04 10:00"), 100_000_000, 0, fee, gross = gross)
        assertEquals(1L, CashLedger.tradeFlow(CNY, listOf(o(1, 1, 0))).buyMinor)
        val both = CashLedger.tradeFlow(CNY, listOf(o(1, 1, 0), o(2, 10_000_000_000_000L, 10_000_000_000_000L)))
        assertEquals(1L + 10_000_000_000_000L + 10_000_000_000_000L, both.buyMinor)
    }

    @Test
    fun `invalid opening rows add nothing, valid neighbours still count`() {
        fun o(id: Long, gross: Long, fee: Long) = Trade(id, 1, OPENING, at("2026-12-04 10:00"), 100_000_000, 0, fee, gross = gross)
        val flow = CashLedger.tradeFlow(CNY, listOf(o(1, 0, 0), o(2, 10_000_000_000_001L, 0), o(3, 200_000, 300)))
        assertEquals(TradeFlow(CNY, 200_300, 0), flow)
    }

    private fun flowOf(currency: InvestCurrency, vararg t: Trade) = CashLedger.tradeFlow(currency, t.toList())

    @Test
    fun `property - an opening costs exactly what a buy with the same amount and fee costs`() = runBlocking<Unit> {
        checkAll(200, Arb.long(1L..1_000_000_000_000L), Arb.long(1L..100_000_000L), Arb.long(0L..1_000_000L)) { qty, price, fee ->
            val g = TradeMath.gross(qty, price)
            if (g is MoneyResult.Ok) {
                val buy = Trade(1, 1, BUY, now, qty, price, fee)
                val opening = Trade(1, 1, OPENING, now, qty, 0, fee, gross = g.value)
                assertEquals(flowOf(CNY, buy), flowOf(CNY, opening))
                assertEquals(g.value + fee, flowOf(CNY, opening).buyMinor)
            }
        }
    }

    private data class Spec(val kind: Int, val gross: Long, val fee: Long)

    private val specs = arbitrary { rs ->
        val gross = rs.random.nextLong(1L, 1_000_001L)
        Spec(rs.random.nextInt(4), gross, rs.random.nextLong(0L, minOf(gross, 10_000L) + 1))
    }

    private fun tradeOf(i: Int, s: Spec): Trade = when (s.kind) {
        0 -> Trade(i.toLong(), 1, BUY, now, 1_000_000, s.gross * 100_000_000, s.fee) // 0.01 份 × (gross×1e8) 的价 = gross 分
        1 -> Trade(i.toLong(), 1, SELL, now, 1_000_000, s.gross * 100_000_000, s.fee)
        2 -> Trade(i.toLong(), 1, DIVIDEND, now, 1_000_000, 500_000_000, 0, gross = s.gross)
        else -> Trade(i.toLong(), 1, OPENING, now, 100_000_000, 0, s.fee, gross = s.gross)
    }

    @Test
    fun `property - flow is the sum of costs and proceeds, adds over any split and ignores order`() = runBlocking<Unit> {
        checkAll(300, Arb.list(specs, 0..12), Arb.int(0..12), Arb.long()) { list, cut, seed ->
            val trades = list.mapIndexed { i, s -> tradeOf(i, s) }
            val expectedBuy = list.filter { it.kind == 0 || it.kind == 3 }.sumOf { it.gross + it.fee }
            val expectedSell = list.filter { it.kind == 1 }.sumOf { it.gross - it.fee }
            val whole = CashLedger.tradeFlow(CNY, trades)
            assertEquals(TradeFlow(CNY, expectedBuy, expectedSell), whole)
            val k = minOf(cut, trades.size)
            val a = CashLedger.tradeFlow(CNY, trades.take(k))
            val b = CashLedger.tradeFlow(CNY, trades.drop(k))
            assertEquals(TradeFlow(CNY, a.buyMinor + b.buyMinor, a.sellMinor + b.sellMinor), whole)
            assertEquals(whole, CashLedger.tradeFlow(CNY, trades.shuffled(java.util.Random(seed))))
        }
    }

    // ---- 期初持仓扣现金后的现金簿（PRD F14-7） ----

    @Test
    fun `funds 10000 and an opening holding of 3000 plus fee 5 leave 6995 and the principal untouched`() {
        val holding = Trade(1, 1, OPENING, now, 10_000_000_000, 0, 500, gross = 300_000)
        val book = CashLedger.build(listOf(entry(1, CashKind.OPENING, CNY, yuan(10_000))), emptyList(), listOf(CashLedger.tradeFlow(CNY, listOf(holding))))
        val line = book.lines.single()
        assertEquals(300_500_000_000L, line.buyE8)
        assertEquals(699_500_000_000L, line.balanceE8)
        assertEquals(1_000_000_000_000L, line.openingE8)
        assertEquals(1_000_000_000_000L, line.recordsNetE8)
    }

    @Test
    fun `an opening holding alone, with no funds record, does not switch the cash book on`() {
        assertEquals(CashBook(false, emptyList()), CashLedger.build(emptyList(), emptyList(), listOf(TradeFlow(CNY, 300_500, 0))))
    }

    @Test
    fun `a holding bigger than the funds gives a negative balance, not an error`() {
        val book = CashLedger.build(listOf(entry(1, CashKind.OPENING, CNY, 1_000L * 1_000_000)), emptyList(), listOf(TradeFlow(CNY, 1_001, 0)))
        assertEquals(-1_000_000L, book.lines.single().balanceE8)
    }

    @Test
    fun `an opening holding in one currency never touches another currency line`() {
        val book = CashLedger.build(
            listOf(entry(1, CashKind.OPENING, CNY, 1_000_000L * 1_000_000), entry(2, CashKind.OPENING, USDT, 500_000L * 1_000_000)),
            emptyList(), listOf(TradeFlow(USDT, 300_500, 0)),
        )
        assertEquals(listOf(CNY, USDT), book.lines.map { it.currency })
        assertEquals(1_000_000L * 1_000_000, book.lines[0].balanceE8)
        assertEquals((500_000L - 300_500L) * 1_000_000, book.lines[1].balanceE8)
    }

    @Test
    fun `property - adding opening holdings lowers only that currency's cash by exactly cost plus fee`() = runBlocking<Unit> {
        val amounts = Arb.list(Arb.long(1L..10_000_000_000L), 0..5)
        val fees = Arb.list(Arb.long(0L..1_000_000L), 5..5)
        checkAll(200, amounts, amounts, fees, Arb.long(1L..1_000_000_000_000L), Arb.int(0..2)) { cnyGross, usdtGross, feeList, funds, nx ->
            val entries = listOf(
                entry(1, CashKind.IN, CNY, funds * 1_000_000), entry(2, CashKind.OPENING, USDT, funds * 1_000_000),
                entry(3, CashKind.OUT, CNY, 1_000_000),
            )
            val exchanges = (1..nx).map { exchange(it.toLong(), CNY, 10_000L * it, USDT, 1_000_000L * it) }
            fun flow(c: InvestCurrency, gs: List<Long>) = CashLedger.tradeFlow(
                c, gs.mapIndexed { i, g -> Trade(i + 1L, 1, OPENING, now, 100_000_000, 0, feeList[i], gross = g) },
            )
            val costCny = cnyGross.withIndex().sumOf { (i, g) -> g + feeList[i] }
            val costUsdt = usdtGross.withIndex().sumOf { (i, g) -> g + feeList[i] }
            val without = CashLedger.build(entries, exchanges, emptyList())
            val with = CashLedger.build(entries, exchanges, listOf(flow(CNY, cnyGross), flow(USDT, usdtGross)))
            for ((cur, cost) in listOf(CNY to costCny, USDT to costUsdt)) {
                val before = without.lines.single { it.currency == cur }
                val after = with.lines.single { it.currency == cur }
                assertEquals(before.copy(buyE8 = cost * 1_000_000), after)
                assertEquals(before.balanceE8 - cost * 1_000_000, after.balanceE8)
            }
        }
    }

    @Test
    fun `a trade flow with nothing bought or sold leaves no line, and either half alone still counts`() {
        val none = CashLedger.build(listOf(entry(1, CashKind.IN, CNY, yuan(1))), emptyList(), listOf(TradeFlow(USDT, 0, 0)))
        assertEquals(listOf(CNY), none.lines.map { it.currency })
        val buyOnly = CashLedger.build(emptyList(), listOf(exchange(1, CNY, 100, USDT, yuan(1))), listOf(TradeFlow(USDT, 500, 0)))
        assertEquals(500L * 1_000_000, buyOnly.lines.first { it.currency == USDT }.buyE8)
        val sellOnly = CashLedger.build(listOf(entry(1, CashKind.IN, CNY, yuan(1))), emptyList(), listOf(TradeFlow(CNY, 0, 700)))
        assertEquals(700L * 1_000_000, sellOnly.lines.single().sellE8)
    }

    @Test
    fun `a trade the math rejects adds nothing to the flow, and the valid ones beside it still count`() {
        val bad = Trade(1, 1, BUY, at("2026-12-01 10:00"), 100_000_000, 0, 0) // 买入价格 0：算不出成交额
        val good = Trade(2, 1, BUY, at("2026-12-02 10:00"), 100_000_000, 1_000_000_000, 0)
        assertEquals(TradeFlow(CNY, 1_000, 0), CashLedger.tradeFlow(CNY, listOf(bad, good)))
    }

    @Test
    fun `cash lines arithmetic never wraps`() {
        val huge = entry(1, CashKind.IN, CNY, Long.MAX_VALUE)
        assertThrows(ArithmeticException::class.java) {
            CashLedger.build(listOf(huge, huge.copy(id = 2)), emptyList(), emptyList())
        }
    }

    // ---- 总览 ----

    private fun portfolio(id: Long, currency: InvestCurrency, vararg securities: SecurityHistory) =
        OverviewPortfolio.of(id, id.toInt(), currency, null, securities.toList())

    private fun security(id: Long, qtyE8: Long, buyPriceE8: Long, nowPriceE8: Long) = SecurityHistory(
        id, 0,
        listOf(Trade(id * 10, id, BUY, at("2026-12-01 10:00"), qtyE8, buyPriceE8, 0)),
        listOf(PriceEntry(id, nowPriceE8, at("2026-12-10 10:00"))),
    )

    private val rates = InvestRates(CNY, mapOf(USDT to 7_000_000L))

    private val etf = portfolio(1, CNY, security(11, 10_000 * 100_000_000L, 300_000_000, 312_000_000)) // 买 3 万，现值 31,200
    private val crypto = portfolio(
        2, USDT,
        security(21, 100_000_000L, 400_000_000_000L, 424_000_000_000L), // 买 4000，现值 4240
        security(22, 10 * 100_000_000L, 50_000_000_000L, 52_400_000_000L), // 买 5000，现值 5240
    )

    private fun scenarioOverview(): Overview {
        val book = CashLedger.build(scenarioEntries, listOf(scenarioExchange), scenarioFlows)
        return OverviewBuilder.build(listOf(etf, crypto), rates, now, zone, book)
    }

    @Test
    fun `no cash book leaves the overview exactly as before`() {
        val plain = OverviewBuilder.build(listOf(etf, crypto), rates, now, zone)
        assertNull(plain.cash)
        val inactive = OverviewBuilder.build(listOf(etf, crypto), rates, now, zone, CashBook(false, emptyList()))
        assertNull(inactive.cash)
        assertEquals(plain, inactive)
    }

    @Test
    fun `the overview adds cash to assets and measures profit against net principal`() {
        val o = scenarioOverview()
        val cash = requireNotNull(o.cash)
        assertEquals(9_756_000L, o.totalMinor) // 持仓 97,560.00（和以前一样）
        assertEquals(listOf(CNY, USDT), cash.cash.map { it.currency })
        assertEquals(7_000_000L, cash.cash[0].baseMinor) // 70,000.00
        assertEquals(1_477_856L, cash.cash[1].baseMinor) // 2111.22223333 × 7 = 14,778.56
        assertEquals(8_477_856L, cash.cashBaseMinor)
        assertEquals(18_233_856L, cash.assetsMinor) // 182,338.56
        assertEquals(10_000_000L, cash.principalRecordsMinor)
        assertEquals(8_000_000L, cash.principalExchangeMinor)
        assertEquals(18_000_000L, cash.principalMinor) // 净转入 180,000.00
        assertEquals(233_856L, cash.plMinor) // 总盈亏 2,338.56
        assertEquals(130L, cash.returnBp) // 1.30%
        assertTrue(o.missing.isEmpty())
    }

    @Test
    fun `positions say how much of each currency is held and how much is cash, adding to 100 percent`() {
        val cash = requireNotNull(scenarioOverview().cash)
        val cny = cash.positions.single { it.currency == CNY }
        val usdt = cash.positions.single { it.currency == USDT }
        assertEquals(3_120_000L, cny.holdingsMinor)
        assertEquals(3083, cny.holdingsBp) // 30.83%
        assertEquals(6917, cny.cashBp)
        assertEquals(8179, usdt.holdingsBp) // 81.79%
        assertEquals(1821, usdt.cashBp)
        for (p in cash.positions) assertEquals(10_000, (p.holdingsBp ?: 0) + (p.cashBp ?: 0))
    }

    // ---- 组合页“占总资产”和总览同口径（PRD F18-1） ----

    @Test
    fun `asset share includes cash when there are funds, and is picked by portfolio id not by position`() {
        // 排序和 id 相反、传入顺序也打乱
        val list = listOf(etf.copy(sortOrder = 5), crypto.copy(sortOrder = 1))
        val book = CashLedger.build(scenarioEntries, listOf(scenarioExchange), scenarioFlows)
        val withFunds = OverviewBuilder.build(list, rates, now, zone, book)
        val without = OverviewBuilder.build(list, rates, now, zone)
        assertEquals(171, withFunds.assetShareMille(1))
        assertEquals(364, withFunds.assetShareMille(2))
        assertEquals(320, without.assetShareMille(1))
        assertEquals(680, without.assetShareMille(2))
    }

    @Test
    fun `asset share counts negative cash as zero`() {
        val book = CashLedger.build(listOf(entry(1, CashKind.OUT, CNY, yuan(1_000))), emptyList(), listOf(TradeFlow(CNY, 3_000_000, 0)))
        assertEquals(1000, OverviewBuilder.build(listOf(etf), rates, now, zone, book).assetShareMille(1))
    }

    @Test
    fun `a portfolio without a reference rate has no asset share while the others still do`() {
        val hk = portfolio(3, HKD, security(31, 100_000_000L, 1_000_000_000, 1_000_000_000))
        val book = CashLedger.build(listOf(entry(1, CashKind.IN, CNY, yuan(31_200))), emptyList(), emptyList())
        val o = OverviewBuilder.build(listOf(etf, hk), rates, now, zone, book)
        assertNull(o.assetShareMille(3))
        assertEquals(500, o.assetShareMille(1))
    }

    @Test
    fun `property - with cash the shares add up to 1000, and cash never raises a portfolio share`() = runBlocking<Unit> {
        checkAll(300, Arb.list(Arb.long(1L..1_000_000_000L), 1..4), Arb.long(-1_000_000_000L..1_000_000_000L)) { values, x ->
            // 每个组合 1 份，价格 = 市值
            val list = values.mapIndexed { i, mv -> portfolio(i + 1L, CNY, security(i + 11L, 100_000_000L, mv * 1_000_000, mv * 1_000_000)) }
            val kind = if (x < 0) CashKind.OUT else CashKind.IN
            val book = CashLedger.build(listOf(entry(1, kind, CNY, kotlin.math.abs(x) * 1_000_000)), emptyList(), emptyList())
            val o = OverviewBuilder.build(list, rates, now, zone, book)
            val plain = OverviewBuilder.build(list, rates, now, zone)
            val cashShares = requireNotNull(o.cash).cashShares
            val shares = list.map { requireNotNull(o.assetShareMille(it.portfolioId)) }
            assertEquals(1000, shares.sum() + cashShares.sumOf { it ?: 0 })
            list.forEachIndexed { i, p ->
                val before = requireNotNull(plain.assetShareMille(p.portfolioId))
                if (x <= 0) assertEquals(before, shares[i]) else assertTrue("${shares[i]} > $before + 1", shares[i] <= before + 1)
            }
        }
    }

    // ---- 汇兑盈亏（PRD F18-2） ----

    private val scenarioBook get() = CashLedger.build(scenarioEntries, listOf(scenarioExchange), scenarioFlows)

    private fun usdtAt(rateE6: Long) = InvestRates(CNY, mapOf(USDT to rateE6))

    private fun cashAt(r: InvestRates, list: List<OverviewPortfolio> = listOf(etf, crypto)): CashOverview =
        requireNotNull(OverviewBuilder.build(list, r, now, zone, scenarioBook).cash)

    @Test
    fun `exchange gain follows the reference rate, up and down, and the rest is investment gain`() {
        for ((rate, fx, invest) in listOf(
            Triple(7_000_000L, -222_144L, 456_000L),
            Triple(7_200_000L, 80L, 465_600L),
            Triple(6_800_000L, -444_369L, 446_400L),
        )) {
            val c = cashAt(usdtAt(rate))
            assertEquals("$rate", fx, c.fxPlMinor)
            assertEquals("$rate", invest, c.plMinor - c.fxPlMinor)
        }
    }

    @Test
    fun `exchange gain counts yuan taken back out, and both sides of a swap between foreign currencies`() {
        val entries = listOf(entry(1, CashKind.IN, USDT, yuan(1_000)))
        assertEquals(10_000L, cashOnly(entries, listOf(exchange(1, USDT, 50_000, CNY, yuan(3_600)))).fxPlMinor)
        val three = InvestRates(CNY, mapOf(USDT to 7_000_000L, HKD to 920_000L))
        assertEquals(8_800L, cashOnly(entries, listOf(exchange(1, USDT, 50_000, HKD, yuan(3_900))), three).fxPlMinor)
    }

    @Test
    fun `property - without any exchange the exchange gain is exactly zero`() = runBlocking<Unit> {
        val currencies = listOf(CNY, USDT, HKD)
        val records = Arb.list(
            arbitrary { rs -> Triple(rs.random.nextInt(3), rs.random.nextInt(3), rs.random.nextLong(1, 100_000_000_000_000L)) }, 1..8,
        )
        val flows = Arb.list(
            arbitrary { rs -> Triple(rs.random.nextInt(3), rs.random.nextLong(0, 1_000_000_000L), rs.random.nextLong(0, 1_000_000_000L)) }, 0..4,
        )
        checkAll(200, records, flows, Arb.long(1L..20_000_000L), Arb.long(1L..20_000_000L), Arb.int(0..1)) { list, f, r1, r2, b ->
            val base = listOf(CNY, USDT)[b]
            val r = InvestRates(base, currencies.filter { it != base }.zip(listOf(r1, r2)).toMap())
            val entries = list.mapIndexed { i, (k, c, a) ->
                entry(i + 1L, listOf(CashKind.IN, CashKind.OUT, CashKind.OPENING)[k], currencies[c], a)
            }
            val book = CashLedger.build(entries, emptyList(), f.map { (c, buy, sell) -> TradeFlow(currencies[c], buy, sell) })
            assertEquals(0L, requireNotNull(OverviewBuilder.build(emptyList(), r, now, zone, book).cash).fxPlMinor)
        }
    }

    /** 一个组合的历史：期初、买入、卖出、分红，数量是整份、价格和费用是整元。 */
    private data class Hist(
        val currency: Int, val opened: Long, val openCost: Long, val openFee: Long, val bought: Long, val buyPrice: Long,
        val soldPercent: Int, val sellPrice: Long, val dividend: Long, val nowPrice: Long,
    )

    @Test
    fun `property - total gain minus exchange gain is exactly what the holdings and trades made`() = runBlocking<Unit> {
        val currencies = listOf(CNY, USDT, HKD)
        val histories = Arb.list(
            arbitrary { rs ->
                val r = rs.random
                Hist(
                    r.nextInt(3), r.nextLong(0, 1_000), r.nextLong(1, 100_000), r.nextLong(0, 100), r.nextLong(1, 1_000), r.nextLong(2, 1_000),
                    r.nextInt(101), r.nextLong(2, 1_000), r.nextLong(0, 100), r.nextLong(1, 1_000),
                )
            },
            0..4,
        )
        // (种类, 币种, 整数金额)
        val records = Arb.list(arbitrary { rs -> Triple(rs.random.nextInt(3), rs.random.nextInt(3), rs.random.nextLong(1, 1_000_000)) }, 1..5)
        // (换出币种, 换入是另外两个里的哪个, 换出整数金额, 换入整数金额)
        val swaps = Arb.list(
            arbitrary { rs -> listOf(rs.random.nextLong(0, 3), rs.random.nextLong(1, 3), rs.random.nextLong(1, 1_000_000), rs.random.nextLong(1, 1_000_000)) },
            0..5,
        )
        checkAll(200, histories, records, swaps, Arb.int(1..2_000), Arb.int(1..2_000), Arb.int(0..1)) { hs, rec, sw, k1, k2, b ->
            val base = listOf(CNY, USDT)[b]
            val cents = currencies.filter { it != base }.zip(listOf(k1, k2)).toMap() // 汇率 = k / 100
            val r = InvestRates(base, cents.mapValues { it.value * 10_000L })
            val made = LongArray(3) // 每个币种：市值 + 卖出拿回 − 买入花费（分）
            val flows = mutableListOf<TradeFlow>()
            val list = hs.mapIndexed { i, h ->
                val id = i + 1L
                val trades = mutableListOf<Trade>()
                if (h.opened > 0) {
                    trades += Trade(id * 10, id, OPENING, at("2026-12-01 10:00"), h.opened * 100_000_000, 0, h.openFee * 100, gross = h.openCost * 100)
                    made[h.currency] -= (h.openCost + h.openFee) * 100
                }
                trades += Trade(id * 10 + 1, id, BUY, at("2026-12-02 10:00"), h.bought * 100_000_000, h.buyPrice * 100_000_000, 0)
                made[h.currency] -= h.bought * h.buyPrice * 100
                val sold = (h.opened + h.bought) * h.soldPercent / 100
                if (sold > 0) {
                    trades += Trade(id * 10 + 2, id, SELL, at("2026-12-03 10:00"), sold * 100_000_000, h.sellPrice * 100_000_000, 100)
                    made[h.currency] += (sold * h.sellPrice - 1) * 100
                }
                if (h.dividend > 0) trades += Trade(id * 10 + 3, id, DIVIDEND, at("2026-12-04 10:00"), h.dividend * 100_000_000, 0, 0)
                made[h.currency] += (h.opened + h.bought - sold + h.dividend) * h.nowPrice * 100
                flows += CashLedger.tradeFlow(currencies[h.currency], trades)
                val history = SecurityHistory(id, 0, trades, listOf(PriceEntry(id, h.nowPrice * 100_000_000, at("2026-12-10 10:00"))))
                portfolio(id, currencies[h.currency], history)
            }
            val entries = rec.mapIndexed { i, (k, c, a) ->
                entry(i + 1L, listOf(CashKind.IN, CashKind.OUT, CashKind.OPENING)[k], currencies[c], yuan(a))
            }
            val exchanges = sw.mapIndexed { i, (from, step, out, into) ->
                exchange(i + 1L, currencies[from.toInt()], out * 100, currencies[((from + step) % 3).toInt()], yuan(into))
            }
            val book = CashLedger.build(entries, exchanges, flows)
            val c = requireNotNull(OverviewBuilder.build(list, r, now, zone, book).cash)
            val expected = currencies.indices.sumOf { i ->
                if (currencies[i] == base) made[i] else made[i] / 100 * cents.getValue(currencies[i])
            }
            assertEquals(expected, c.plMinor - c.fxPlMinor)
        }
    }

    @Test
    fun `current prices and dividends do not change the exchange gain`() {
        val r = usdtAt(7_200_000)
        val original = cashAt(r)
        val doubled = cashAt(
            r,
            listOf(
                portfolio(1, CNY, security(11, 10_000 * 100_000_000L, 300_000_000, 624_000_000)),
                portfolio(2, USDT, security(21, 100_000_000L, 400_000_000_000L, 848_000_000_000L), security(22, 10 * 100_000_000L, 50_000_000_000L, 104_800_000_000L)),
            ),
        )
        val base = security(21, 100_000_000L, 400_000_000_000L, 424_000_000_000L)
        val paid = base.copy(trades = base.trades + Trade(999, 21, DIVIDEND, at("2026-12-05 10:00"), 100_000_000L, 0, 0))
        val dividend = cashAt(r, listOf(etf, portfolio(2, USDT, paid, security(22, 10 * 100_000_000L, 50_000_000_000L, 52_400_000_000L))))
        for (c in listOf(original, doubled, dividend)) assertEquals(80L, c.fxPlMinor)
        assertTrue("${doubled.plMinor} > ${original.plMinor}", doubled.plMinor > original.plMinor)
    }

    @Test
    fun `a currency without a reference rate is left out of the exchange gain`() {
        val book = CashLedger.build(emptyList(), listOf(exchange(1, CNY, 92_000, HKD, yuan(1_000)), exchange(2, CNY, 8_000_000, USDT, 1_111_122_223_333)), emptyList())
        val o = OverviewBuilder.build(emptyList(), rates, now, zone, book)
        assertEquals(listOf(HKD), o.missing)
        assertEquals(-314_144L, requireNotNull(o.cash).fxPlMinor) // −2,221.44 − 920
    }

    // ---- 净转入口径（对抗检查补的）：期初资金算本金，转出减本金；兑换不动本金 ----

    private fun cashOnly(entries: List<CashEntry>, exchanges: List<Exchange> = emptyList(), r: InvestRates = rates): CashOverview =
        requireNotNull(OverviewBuilder.build(emptyList(), r, now, zone, CashLedger.build(entries, exchanges, emptyList())).cash)

    @Test
    fun `principal counts opening cash and transfers in, and takes transfers out off`() {
        val c = cashOnly(
            listOf(entry(1, CashKind.OPENING, CNY, yuan(50_000)), entry(2, CashKind.IN, CNY, yuan(10_000)), entry(3, CashKind.OUT, CNY, yuan(4_000))),
        )
        assertEquals(5_600_000L, c.principalMinor) // 50,000 + 10,000 − 4,000
        assertEquals(5_600_000L, c.assetsMinor)
        assertEquals(0L, c.plMinor)
        assertEquals(0L, c.returnBp)
    }

    @Test
    fun `yuan into USDT puts the yuan spent into the principal, and USDT back into yuan takes the yuan received off`() {
        // 100 USDT 换 700 元：本金 +700 元；总资产 100 USDT × 7.00 = 700，总盈亏 0
        val inbound = cashOnly(emptyList(), listOf(exchange(1, CNY, 70_000, USDT, yuan(100))))
        assertEquals(70_000L, inbound.principalExchangeMinor)
        assertEquals(70_000L, inbound.principalMinor)
        assertEquals(0L, inbound.plMinor)
        // 之后 USDT 涨到 7.20：本金不变，总盈亏才体现涨跌
        val risen = cashOnly(emptyList(), listOf(exchange(1, CNY, 70_000, USDT, yuan(100))), InvestRates(CNY, mapOf(USDT to 7_200_000L)))
        assertEquals(70_000L, risen.principalMinor)
        assertEquals(2_000L, risen.plMinor)
        // 把 100 USDT 换回 700 元取走（USDT 之前是转入的）：本金减 700 元
        val back = cashOnly(listOf(entry(1, CashKind.IN, USDT, yuan(100))), listOf(exchange(1, USDT, 10_000, CNY, yuan(700))))
        assertEquals(70_000L - 70_000L, back.principalMinor) // 转入 100 USDT × 7.00 = 700，减去拿回的 700 元
        assertEquals(-70_000L, back.principalExchangeMinor)
    }

    @Test
    fun `an exchange between two non-yuan currencies does not change net principal`() {
        val c = cashOnly(listOf(entry(1, CashKind.IN, USDT, yuan(100))), listOf(exchange(1, USDT, 10_000, HKD, yuan(780))))
        assertEquals(0L, c.principalExchangeMinor)
        assertEquals(70_000L, c.principalMinor)
    }

    @Test
    fun `with USDT as the base currency, base lines are not converted and CNY lines use the CNY rate`() {
        val usdtBase = InvestRates(USDT, mapOf(CNY to 142_857L))
        val c = cashOnly(
            listOf(entry(1, CashKind.OPENING, CNY, yuan(70_000)), entry(2, CashKind.OPENING, USDT, yuan(1_000))),
            r = usdtBase,
        )
        assertEquals(1_099_999L, c.assetsMinor) // 70,000 × 0.142857 = 9,999.99，加 1,000.00
        assertEquals(1_099_999L, c.principalMinor)
        assertEquals(0L, c.plMinor)
    }

    @Test
    fun `distribution shares include cash and add up to exactly 1000`() {
        val cash = requireNotNull(scenarioOverview().cash)
        assertEquals(listOf(171, 364), cash.portfolioShares) // 17.1%、36.4%
        assertEquals(listOf(384, 81), cash.cashShares)
        assertEquals(1000, (cash.portfolioShares + cash.cashShares).sumOf { it ?: 0 })
        // 按币种：人民币 持仓 31,200 + 现金 70,000，USDT 持仓 66,360 + 现金 14,778.56
        assertEquals(listOf(CNY to 555, USDT to 445), cash.currencyShares)
    }

    @Test
    fun `negative cash is flagged by its balance, counts as zero in the distribution and has no share`() {
        val book = CashLedger.build(listOf(entry(1, CashKind.OUT, CNY, yuan(1_000))), emptyList(), listOf(TradeFlow(CNY, 3_000_000, 0)))
        val cash = requireNotNull(OverviewBuilder.build(listOf(etf), rates, now, zone, book).cash)
        assertEquals(-yuan(31_000), cash.cash.single().balanceE8)
        assertEquals(-3_100_000L, cash.cash.single().baseMinor) // 总资产里照常减掉
        val position = cash.positions.single()
        assertNull(position.holdingsBp)
        assertNull(position.cashBp)
        assertEquals(0, cash.cashShares.single())
        assertEquals(1000, cash.portfolioShares.single())
    }

    @Test
    fun `a currency without a reference rate is left out of totals and reported as missing`() {
        val book = CashLedger.build(listOf(entry(1, CashKind.IN, HKD, yuan(1_000)), entry(2, CashKind.IN, CNY, yuan(500))), emptyList(), emptyList())
        val o = OverviewBuilder.build(listOf(etf), rates, now, zone, book)
        val cash = requireNotNull(o.cash)
        assertEquals(listOf(HKD), o.missing)
        assertNull(cash.cash.single { it.currency == HKD }.baseMinor)
        assertEquals(50_000L, cash.cashBaseMinor) // 只有人民币 500
        assertEquals(50_000L, cash.principalMinor)
        assertEquals(3_120_000L, cash.plMinor) // 总盈亏 = 持仓 3,120,000 + 现金 50,000 − 净转入 50,000
    }

    @Test
    fun `return rate is hidden when net principal is not positive`() {
        val book = CashLedger.build(listOf(entry(1, CashKind.OUT, CNY, yuan(100))), emptyList(), emptyList())
        val cash = requireNotNull(OverviewBuilder.build(emptyList(), rates, now, zone, book).cash)
        assertEquals(-10_000L, cash.principalMinor)
        assertNull(cash.returnBp)
    }

    // ---- 资金记录校验 ----

    private fun draft(amount: String, kind: CashKind = CashKind.IN, currency: InvestCurrency? = CNY, at: Long = now, channel: String = "") =
        CashDraft(kind, currency, amount, at, channel, " 备注 ")

    @Test
    fun `a valid cash draft keeps 8 decimals exactly, cuts the time to the minute and trims the texts`() {
        val r = CashValidator.validate(draft("1003.12345678", at = now + 30_000, channel = " 银行 "), now + 60_000) as CashResult.Valid
        assertEquals(100_312_345_678L, r.entry.amountE8)
        assertEquals(now, r.entry.occurredAt)
        assertEquals("银行", r.entry.channel)
        assertEquals("备注", r.entry.note)
        assertEquals(0L, r.entry.id)
    }

    @Test
    fun `invalid cash drafts list every wrong field`() {
        val r = CashValidator.validate(draft("0", currency = null, at = now + 1, channel = "x".repeat(21)), now) as CashResult.Invalid
        assertEquals(setOf(CashField.CURRENCY, CashField.AMOUNT, CashField.TIME, CashField.CHANNEL), r.errors.keys)
        assertEquals(CashError.Input(InvestInputError.NotPositive), r.errors[CashField.AMOUNT])
    }

    @Test
    fun `amount limits are 8 decimals and one billion`() {
        fun error(text: String) = ((CashValidator.validate(draft(text), now) as CashResult.Invalid).errors[CashField.AMOUNT] as CashError.Input).error
        assertEquals(InvestInputError.TooManyDecimals, error("1.123456789"))
        assertEquals(InvestInputError.OverCap, error("1000000000.00000001"))
        assertEquals(InvestInputError.Empty, error(""))
        assertEquals(InvestInputError.NotANumber, error("abc"))
        assertTrue(CashValidator.validate(draft("1000000000"), now) is CashResult.Valid)
    }

    // ---- 汇率换算 ----

    @Test
    fun `e8 amounts convert to the base currency in cents with half away from zero`() {
        assertEquals(Converted.Ok(1_477_856L), rates.convertE8(211_122_223_333L, USDT))
        assertEquals(Converted.Ok(7_000_000L), rates.convertE8(yuan(70_000), CNY))
        assertEquals(Converted.Ok(-1L), rates.convertE8(-500_000L, CNY)) // −0.005 元 → −0.01
        assertEquals(Converted.Missing(HKD), rates.convertE8(1, HKD))
    }

    // ---- 期初资金：同币种只认最新一条（PRD F16-2，2026-12-16 定为“覆盖”） ----

    @Test
    fun `of several opening rows in one currency only the latest by time counts`() {
        val book = CashLedger.build(
            listOf(
                entry(1, CashKind.OPENING, CNY, yuan(1_000), "2026-12-01 10:00"),
                entry(3, CashKind.OPENING, CNY, yuan(500), "2026-12-05 10:00"),
                entry(2, CashKind.OPENING, CNY, yuan(200), "2026-12-03 10:00"),
            ),
            emptyList(), emptyList(),
        )
        val line = book.lines.single()
        assertEquals(yuan(500), line.openingE8)
        assertEquals(yuan(500), line.balanceE8)
        assertEquals(yuan(500), line.recordsNetE8)
    }

    @Test
    fun `opening rows at the same minute are decided by the larger id, whatever the list order`() {
        val a = entry(5, CashKind.OPENING, CNY, yuan(300), "2026-12-01 10:00")
        val b = entry(9, CashKind.OPENING, CNY, yuan(700), "2026-12-01 10:00")
        assertEquals(yuan(700), CashLedger.build(listOf(a, b), emptyList(), emptyList()).lines.single().openingE8)
        assertEquals(yuan(700), CashLedger.build(listOf(b, a), emptyList(), emptyList()).lines.single().openingE8)
    }

    @Test
    fun `a later opening in one currency does not touch another currency or transfers`() {
        val book = CashLedger.build(
            listOf(
                entry(1, CashKind.OPENING, CNY, yuan(1_000), "2026-12-01 10:00"),
                entry(2, CashKind.OPENING, USDT, yuan(50), "2026-12-01 10:00"),
                entry(3, CashKind.IN, CNY, yuan(100), "2026-12-02 10:00"),
                entry(4, CashKind.OPENING, CNY, yuan(400), "2026-12-04 10:00"),
            ),
            emptyList(), emptyList(),
        )
        val cny = book.lines.first { it.currency == CNY }
        assertEquals(yuan(400), cny.openingE8)
        assertEquals(yuan(500), cny.balanceE8)
        assertEquals(yuan(50), book.lines.first { it.currency == USDT }.openingE8)
    }

    // ---- 被更新的期初覆盖的旧记录（流水里要标出来） ----

    @Test
    fun `superseded opening ids are the older openings of a currency, nothing else`() {
        val entries = listOf(
            entry(1, CashKind.OPENING, CNY, yuan(1), "2026-12-01 10:00"),
            entry(2, CashKind.OPENING, CNY, yuan(2), "2026-12-05 10:00"),
            entry(3, CashKind.OPENING, CNY, yuan(3), "2026-12-03 10:00"),
            entry(4, CashKind.OPENING, USDT, yuan(4), "2026-12-01 10:00"),
            entry(5, CashKind.IN, CNY, yuan(5), "2026-12-01 09:00"),
        )
        assertEquals(setOf(1L, 3L), CashLedger.supersededOpeningIds(entries))
        assertEquals(emptySet<Long>(), CashLedger.supersededOpeningIds(emptyList()))
    }

    // ---- 性质：规则要对任意输入都成立 ----

    private fun randomEntries(r: java.util.Random): List<CashEntry> = (1..r.nextInt(12) + 1).map { i ->
        val kind = CashKind.entries[r.nextInt(3)]
        val cur = listOf(CNY, USDT, HKD)[r.nextInt(3)]
        entry(i.toLong(), kind, cur, (r.nextInt(1_000) + 1) * 1_000_000L, "2026-12-%02d %02d:00".format(r.nextInt(9) + 1, r.nextInt(24)))
    }

    private fun randomExchanges(r: java.util.Random): List<Exchange> = (1..r.nextInt(3)).map { i ->
        exchange(100L + i, CNY, (r.nextInt(1_000) + 1) * 100L, USDT, (r.nextInt(1_000) + 1) * 1_000_000L, r.nextBoolean(), r.nextBoolean())
    }

    @Test
    fun `property - the book does not depend on the order of the records`() {
        for (seed in 1..200) {
            val r = java.util.Random(seed.toLong())
            val entries = randomEntries(r)
            val exchanges = randomExchanges(r)
            val flows = listOf(TradeFlow(CNY, r.nextInt(5_000) * 1L, r.nextInt(5_000) * 1L))
            val a = CashLedger.build(entries, exchanges, flows)
            val b = CashLedger.build(entries.shuffled(r), exchanges.shuffled(r), flows)
            assertEquals("seed $seed", a, b)
        }
    }

    @Test
    fun `property - the legacy source and destination flags make no difference`() {
        for (seed in 1..200) {
            val r = java.util.Random(seed.toLong())
            val entries = randomEntries(r)
            val exchanges = randomExchanges(r)
            val flows = listOf(TradeFlow(CNY, r.nextInt(5_000) * 1L, r.nextInt(5_000) * 1L))
            val plain = exchanges.map { it.copy(fromExternal = true, toExternal = true) }
            assertEquals("seed $seed", CashLedger.build(entries, plain, flows), CashLedger.build(entries, exchanges, flows))
        }
    }

    @Test
    fun `property - only the newest opening counts, and older openings can be added or dropped freely`() {
        for (seed in 1..200) {
            val r = java.util.Random(seed.toLong())
            val entries = randomEntries(r)
            val superseded = CashLedger.supersededOpeningIds(entries)
            val kept = entries.filter { it.id !in superseded }
            assertEquals("seed $seed", CashLedger.build(entries, emptyList(), emptyList()), CashLedger.build(kept, emptyList(), emptyList()))
            // 每个币种至多一条期初算数
            for (cur in listOf(CNY, USDT, HKD)) {
                assertTrue("seed $seed", kept.count { it.kind == CashKind.OPENING && it.currency == cur } <= 1)
            }
        }
    }

    @Test
    fun `property - balance equals records plus exchanges plus trades, and net principal splits cleanly`() {
        for (seed in 1..200) {
            val r = java.util.Random(seed.toLong())
            val flows = listOf(TradeFlow(CNY, r.nextInt(5_000) * 1L, r.nextInt(5_000) * 1L))
            val book = CashLedger.build(randomEntries(r), randomExchanges(r), flows)
            for (l in book.lines) {
                val expected = l.recordsNetE8 + (l.exchangeInE8 - l.exchangeOutE8) + (l.sellE8 - l.buyE8)
                assertEquals("seed $seed ${l.currency}", expected, l.balanceE8)
                assertEquals("seed $seed ${l.currency}", l.extInE8 - l.extOutE8, l.exchangeNetE8)
            }
        }
    }

    // ---- 总览：仓位占比的分母不能悄悄回绕 ----

    @Test
    fun `holdings share stays right when holdings and cash are both huge`() {
        // 持仓 5e10 元 + 现金 5e10 元：放大 1e8 后各约 5e18，相加超过 Long 上限 9.22e18
        val big = portfolio(1, CNY, security(11, 1_000_000 * 100_000_000L, 5_000_000_000_000L, 5_000_000_000_000L))
        val book = CashLedger.build(listOf(entry(1, CashKind.IN, CNY, 5_000_000_000L * 100_000_000L * 10)), emptyList(), emptyList())
        val pos = requireNotNull(OverviewBuilder.build(listOf(big), InvestRates(CNY, emptyMap()), now, zone, book).cash).positions.single()
        assertEquals(5_000, pos.holdingsBp)
        assertEquals(5_000, pos.cashBp)
    }

    // ---- 流水混排 ----

    @Test
    fun `flow groups mix trades and cash records newest first, trades before cash at the same minute, split by month`() {
        val t = at("2026-12-05 10:00")
        val trade = Trade(7, 1, BUY, t, 100_000_000, 100_000_000, 0)
        val sameMinute = CashEntry(7, t, CashKind.IN, CNY, yuan(1), "", "")
        val older = CashEntry(1, at("2026-11-30 23:00"), CashKind.OUT, CNY, yuan(1), "", "")
        val newest = CashEntry(2, at("2026-12-09 09:00"), CashKind.OPENING, CNY, yuan(1), "", "")
        val groups = FlowGroups.mixed(listOf(trade), listOf(older, sameMinute, newest), zone)
        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2026, 11)), groups.map { it.month })
        assertEquals(
            listOf<FlowEntry>(FlowEntry.OfCash(newest), FlowEntry.OfTrade(trade), FlowEntry.OfCash(sameMinute)),
            groups[0].entries,
        )
        assertEquals(listOf<FlowEntry>(FlowEntry.OfCash(older)), groups[1].entries)
    }

    @Test
    fun `exchanges are mixed into the flow too, after trades and cash records at the same minute, newest id first`() {
        val t = at("2026-12-05 10:00")
        val trade = Trade(7, 1, BUY, t, 100_000_000, 100_000_000, 0)
        val cash = CashEntry(7, t, CashKind.IN, CNY, yuan(1), "", "")
        val x1 = Exchange(1, t, CNY, 100, USDT, 100_000_000, "", "")
        val x2 = Exchange(2, t, CNY, 100, USDT, 100_000_000, "", "")
        val oldX = Exchange(3, at("2026-11-02 10:00"), CNY, 100, USDT, 100_000_000, "", "")
        val groups = FlowGroups.mixed(listOf(trade), listOf(cash), zone, listOf(x1, oldX, x2))
        assertEquals(
            listOf<FlowEntry>(FlowEntry.OfTrade(trade), FlowEntry.OfCash(cash), FlowEntry.OfExchange(x2), FlowEntry.OfExchange(x1)),
            groups[0].entries,
        )
        assertEquals(listOf<FlowEntry>(FlowEntry.OfExchange(oldX)), groups[1].entries)
        assertEquals(listOf(x2.occurredAt, x1.occurredAt), groups[0].entries.filterIsInstance<FlowEntry.OfExchange>().map { it.occurredAt })
    }

    @Test
    fun `property - mixing exchanges in neither loses nor duplicates a record, and the order does not depend on input order`() {
        for (seed in 1..100) {
            val r = java.util.Random(seed.toLong())
            val exchanges = randomExchanges(r) + randomExchanges(r).map { it.copy(id = it.id + 1000, occurredAt = it.occurredAt + r.nextInt(5) * 86_400_000L * 15) }
            val entries = randomEntries(r)
            val a = FlowGroups.mixed(emptyList(), entries, zone, exchanges)
            val b = FlowGroups.mixed(emptyList(), entries.shuffled(r), zone, exchanges.shuffled(r))
            assertEquals("seed $seed", a, b)
            assertEquals("seed $seed", entries.size + exchanges.size, a.sumOf { it.entries.size })
        }
    }
}
