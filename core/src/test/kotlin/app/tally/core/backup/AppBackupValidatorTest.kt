package app.tally.core.backup

import app.tally.core.backup.AppBackupSamples.cashbookLedger
import app.tally.core.backup.AppBackupSamples.emptyInvest
import app.tally.core.backup.AppBackupSamples.golden
import app.tally.core.backup.AppBackupSamples.goldenCashbook
import app.tally.core.backup.AppBackupSamples.goldenInvest
import app.tally.core.backup.AppBackupSamples.investLedger
import app.tally.core.entry.EntryType
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.random.Random

/** 整机备份的校验（矩阵 4.8～4.13）。每一条都是在一份合法备份上只改一处。 */
class AppBackupValidatorTest {
    private val cash = cashbookLedger(1, "生活账本")
    private val inv = investLedger(3, "A股")
    private val base = golden

    private fun ok(b: AppBackup) = assertEquals(AppBackupValidation.Ok, AppBackupValidator.validate(b))

    private fun bad(issue: AppBackupIssue, b: AppBackup) =
        assertEquals(AppBackupValidation.Invalid(issue), AppBackupValidator.validate(b))

    private fun ledgers(vararg l: BackupLedger) = base.copy(ledgers = l.toList())

    private fun withInvest(change: (InvestBackup) -> InvestBackup) = ledgers(cash, inv.copy(invest = change(goldenInvest)))

    private fun trades(vararg t: BackupTrade) = withInvest { it.copy(trades = t.toList()) }

    private fun exchanges(vararg e: BackupExchange) = withInvest { it.copy(exchanges = e.toList()) }

    private val buy = goldenInvest.trades[0]
    private val dividend = goldenInvest.trades[1]
    private val sell = goldenInvest.trades[2]
    private val exchange = goldenInvest.exchanges[0]

    private fun range(table: InvestTable, row: Long) = AppBackupIssue.OutOfRange(3, table, row)

    // 4.8
    @Test
    fun `the ledger list itself must be sound`() {
        ok(base)
        bad(AppBackupIssue.NoLedgers, base.copy(ledgers = emptyList()))
        bad(AppBackupIssue.DuplicateLedgerId(1), ledgers(cash, inv.copy(id = 1)))
        for (name in listOf("", "   ", "一二三四五六七八九十一二三")) {
            bad(AppBackupIssue.BadLedgerName(3), ledgers(cash, inv.copy(name = name)))
        }
        ok(ledgers(cash, inv.copy(name = "一二三四五六七八九十一二")))
        bad(AppBackupIssue.DuplicateLedgerName(3), ledgers(cash.copy(name = "Trip"), inv.copy(name = " trip ")))
    }

    // 4.9
    @Test
    fun `content matches the type and the two pointers point at the right ledgers`() {
        val wrong = listOf(
            cash.copy(cashbook = null, invest = goldenInvest),
            cash.copy(cashbook = null),
            cash.copy(invest = goldenInvest),
            cash.copy(cashbook = goldenCashbook.copy(formatVersion = 4)),
            cash.copy(cashbook = goldenCashbook.copy(magic = "other")),
        )
        for (ledger in wrong) bad(AppBackupIssue.ContentMismatch(1), ledgers(ledger, inv))
        for (ledger in listOf(inv.copy(invest = null, cashbook = goldenCashbook), inv.copy(invest = null), inv.copy(cashbook = goldenCashbook))) {
            bad(AppBackupIssue.ContentMismatch(3), ledgers(cash, ledger))
        }
        bad(AppBackupIssue.BadTarget(3), base.copy(targetLedgerId = 3))
        bad(AppBackupIssue.BadTarget(99), base.copy(targetLedgerId = 99))
        bad(AppBackupIssue.BadTarget(null), base.copy(targetLedgerId = null))
        bad(AppBackupIssue.BadTarget(1), base.copy(ledgers = listOf(inv), targetLedgerId = 1))
        bad(AppBackupIssue.BadLastUsed(99), base.copy(lastUsedLedgerId = 99))
    }

    // 4.10
    @Test
    fun `row ids are positive and unique in every investment table`() {
        val i = goldenInvest
        val cases: List<Triple<InvestTable, (Long) -> InvestBackup, Long>> = listOf(
            Triple(InvestTable.PORTFOLIO, { id -> i.copy(portfolios = i.portfolios + i.portfolios[0].copy(id = id)) }, 1L),
            Triple(InvestTable.MARKET, { id -> i.copy(markets = i.markets + i.markets[0].copy(id = id)) }, 1L),
            Triple(InvestTable.SECURITY, { id -> i.copy(securities = i.securities + i.securities[0].copy(id = id)) }, 1L),
            Triple(InvestTable.TRADE, { id -> i.copy(trades = i.trades + buy.copy(id = id)) }, 3L),
            Triple(InvestTable.PRICE, { id -> i.copy(prices = i.prices + i.prices[0].copy(id = id)) }, 1L),
            Triple(InvestTable.EXCHANGE, { id -> i.copy(exchanges = i.exchanges + exchange.copy(id = id)) }, 2L),
            Triple(InvestTable.CASH, { id -> i.copy(cash = i.cash + i.cash[0].copy(id = id)) }, i.cash[0].id),
        )
        for ((table, make, taken) in cases) {
            for (id in listOf(0L, -5L)) bad(AppBackupIssue.InvalidId(3, table, id), withInvest { make(id) })
            bad(AppBackupIssue.DuplicateId(3, table, taken), withInvest { make(taken) })
        }
    }

    // 4.10
    @Test
    fun `references inside an investment ledger must resolve`() {
        val i = goldenInvest
        bad(
            AppBackupIssue.Dangling(3, InvestTable.SECURITY, 2),
            withInvest { it.copy(securities = listOf(i.securities[0], i.securities[1].copy(portfolioId = 9))) },
        )
        bad(
            AppBackupIssue.Dangling(3, InvestTable.SECURITY, 2),
            withInvest { it.copy(securities = listOf(i.securities[0], i.securities[1].copy(marketId = 9))) },
        )
        bad(AppBackupIssue.Dangling(3, InvestTable.TRADE, 1), trades(buy.copy(securityId = 9)))
        bad(AppBackupIssue.Dangling(3, InvestTable.PRICE, 1), withInvest { it.copy(prices = listOf(i.prices[0].copy(securityId = 9))) })
    }

    // 4.11
    @Test
    fun `selling more than held at that moment is refused even if the final holding is positive`() {
        val early = sell.copy(occurredAt = buy.occurredAt - 60_000)
        bad(AppBackupIssue.Oversell(3, 3), trades(buy, early))
        // Same minute: the id decides the order.
        bad(AppBackupIssue.Oversell(3, 1), trades(buy.copy(id = 4), sell.copy(id = 1, occurredAt = buy.occurredAt)))
        ok(trades(buy, sell.copy(occurredAt = buy.occurredAt)))
    }

    // 4.11
    @Test
    fun `quantities prices fees and amounts outside what the app accepts are refused`() {
        for (qty in listOf(0L, -1L, 100_000_000_000_000_001L)) bad(range(InvestTable.TRADE, 1), trades(buy.copy(qtyE8 = qty)))
        bad(range(InvestTable.TRADE, 2), trades(buy, dividend.copy(qtyE8 = 0)))
        for (price in listOf(0L, -1L, 10_000_000_000_000_001L)) bad(range(InvestTable.TRADE, 1), trades(buy.copy(priceE8 = price)))
        for (fee in listOf(-1L, 10_000_000_000_001L)) {
            bad(range(InvestTable.TRADE, 1), trades(buy.copy(fee = fee)))
            bad(range(InvestTable.TRADE, 2), trades(buy, dividend.copy(fee = fee)))
        }
        bad(range(InvestTable.TRADE, 2), trades(buy, dividend.copy(priceE8 = -100)))
        bad(range(InvestTable.TRADE, 2), trades(buy, dividend.copy(priceE8 = 10_000_000_000_000_001L)))
        // sell fee above the gross of 81720; amount under one cent; amount over the cap
        bad(range(InvestTable.TRADE, 3), trades(buy, sell.copy(fee = 81_721)))
        bad(range(InvestTable.TRADE, 1), trades(buy.copy(qtyE8 = 1, priceE8 = 100, gross = 0)))
        bad(range(InvestTable.TRADE, 1), trades(buy.copy(qtyE8 = 100_000_000_000_000_000L, priceE8 = 10_000_000_000_000_000L)))
        // the holding itself no longer fits a Long
        val huge = (1L..93L).map { BackupTrade(it, 1, TradeType.BUY, it * 60_000, 100_000_000_000_000_000L, 100, 0, 100_000, "") }
        bad(range(InvestTable.TRADE, 93), withInvest { it.copy(trades = huge) })
        for (price in listOf(0L, -1L, 10_000_000_000_000_001L)) {
            bad(range(InvestTable.PRICE, 1), withInvest { it.copy(prices = listOf(it.prices[0].copy(priceE8 = price))) })
        }
    }

    // 4.11
    @Test
    fun `a stored gross that disagrees with quantity times price is refused`() {
        bad(AppBackupIssue.GrossMismatch(3, 1), trades(buy.copy(gross = buy.gross + 1)))
        bad(AppBackupIssue.GrossMismatch(3, 3), trades(buy, sell.copy(gross = sell.gross - 1)))
        bad(AppBackupIssue.GrossMismatch(3, 2), trades(buy, dividend.copy(gross = 1)))
    }

    // F16：资金记录的币种、金额范围（1 到 10 亿，放大 1e8 后 1..1e17）
    @Test
    fun `cash rows need a known currency and an amount between 1 and the cap`() {
        val c = goldenInvest.cash[0]
        fun cash(row: BackupCash) = withInvest { it.copy(cash = listOf(row)) }
        for (code in listOf("EUR", "cny", "")) bad(AppBackupIssue.UnknownCurrency(3, InvestTable.CASH, c.id), cash(c.copy(currency = code)))
        for (amount in listOf(0L, -1L, 100_000_000_000_000_001L)) bad(range(InvestTable.CASH, c.id), cash(c.copy(amountE8 = amount)))
        for (amount in listOf(1L, 100_000_000_000_000_000L)) ok(cash(c.copy(amountE8 = amount)))
    }

    // 每一行都在范围内，但合起来放不进整数：恢复后总览会算不出来，所以备份校验就要拒绝
    @Test
    fun `cash rows that each fit but together overflow the cash book are refused`() {
        val c = goldenInvest.cash[0].copy(kind = app.tally.core.invest.CashKind.IN, amountE8 = 100_000_000_000_000_000L)
        fun many(n: Int) = withInvest { it.copy(cash = (1..n).map { id -> c.copy(id = id.toLong()) }) }
        ok(many(92)) // 92 × 1e17 = 9.2e18，刚好放得下
        bad(range(InvestTable.CASH, 1), many(93)) // 9.3e18 超过 Long 上限
    }

    @Test
    fun `exchanges that each fit but together overflow the cash book are refused`() {
        val e = goldenInvest.exchanges[0].copy(fromMinor = 100_000_000_000L, toE8 = 100_000_000_000_000_000L, fromExternal = false, toExternal = true)
        fun many(n: Int) = withInvest { it.copy(exchanges = (1..n).map { id -> e.copy(id = id.toLong()) }) }
        ok(many(92))
        bad(range(InvestTable.EXCHANGE, 1), many(93))
    }

    // 4.11
    @Test
    fun `currencies and exchange amounts must be ones the app can record`() {
        for (code in listOf("EUR", "cny", "")) {
            bad(
                AppBackupIssue.UnknownCurrency(3, InvestTable.PORTFOLIO, 2),
                withInvest { it.copy(portfolios = listOf(it.portfolios[0], it.portfolios[1].copy(currency = code))) },
            )
            bad(AppBackupIssue.UnknownCurrency(3, InvestTable.EXCHANGE, 1), exchanges(exchange.copy(fromCurrency = code)))
            bad(AppBackupIssue.UnknownCurrency(3, InvestTable.EXCHANGE, 1), exchanges(exchange.copy(toCurrency = code)))
        }
        bad(AppBackupIssue.SameCurrencyExchange(3, 1), exchanges(exchange.copy(toCurrency = "CNY")))
        for (amount in listOf(0L, -1L, 100_000_000_001L)) {
            bad(range(InvestTable.EXCHANGE, 1), exchanges(exchange.copy(fromMinor = amount)))
        }
        for (amount in listOf(0L, -1L, 100_000_000_000_000_001L)) {
            bad(range(InvestTable.EXCHANGE, 1), exchanges(exchange.copy(toE8 = amount)))
        }
        // USDT/CNY rate rounds to 0; and a rate too large for a Long
        bad(range(InvestTable.EXCHANGE, 1), exchanges(exchange.copy(fromMinor = 1, toE8 = 2_000_001_000_000)))
        bad(range(InvestTable.EXCHANGE, 1), exchanges(exchange.copy(fromMinor = 100_000_000_000L, toE8 = 1)))
    }

    // 4.11
    @Test
    fun `each cashbook is checked by the cashbook validator and reports which ledger`() {
        val broken = goldenCashbook.copy(entries = listOf(goldenCashbook.entries[0].copy(categoryId = 99)), entryTags = emptyList())
        bad(
            AppBackupIssue.Cashbook(5, BackupIssue.DanglingCategory(1)),
            ledgers(cash, cashbookLedger(5, "旅行", broken)),
        )
    }

    // 4.12
    @Test
    fun `every state the app itself can create passes`() {
        // price history, no trades, moved into a portfolio of another currency
        ok(withInvest { it.copy(securities = listOf(it.securities[0].copy(portfolioId = 2)), trades = emptyList()) })
        ok(ledgers(cash, inv.copy(name = "恢复的账本 7")))
        ok(withInvest { it.copy(portfolios = it.portfolios.map { p -> p.copy(targetBp = 10_000) }) })
        val later = base.createdAt + 86_400_000
        ok(
            withInvest {
                it.copy(
                    trades = it.trades.map { t -> t.copy(occurredAt = later + t.id) },
                    prices = it.prices.map { p -> p.copy(enteredAt = later) },
                    exchanges = it.exchanges.map { e -> e.copy(occurredAt = later) },
                )
            },
        )
        ok(trades(dividend))
        ok(ledgers(cash.copy(color = "no-such-color", icon = "no-such-icon"), inv))
        ok(withInvest { it.copy(portfolios = it.portfolios.map { p -> p.copy(colorKey = "no-such-color") }) })
        ok(withInvest { it.copy(settings = mapOf("invest.rate.USD" to "abc")) })
        ok(base.copy(ledgers = listOf(inv), targetLedgerId = null))
        ok(base.copy(ledgers = listOf(investLedger(3, "A股", emptyInvest)), targetLedgerId = null))
        ok(ledgers(cash, inv, cashbookLedger(5, "旅行"), investLedger(6, "港美股")))
        ok(base.copy(targetLedgerId = 1, lastUsedLedgerId = 1))
        // edges the validators accept: fee equal to the sale, largest quantity, rate 0.000001 and a huge rate
        ok(trades(buy, sell.copy(fee = sell.gross)))
        ok(trades(buy.copy(qtyE8 = 100_000_000_000_000_000L, priceE8 = 100, gross = 100_000)))
        ok(exchanges(exchange.copy(fromMinor = 1, toE8 = 2_000_000_000_000)))
        ok(exchanges(exchange.copy(fromCurrency = "USD", fromMinor = 2, toCurrency = "CNY", toE8 = 100_000_000_000_000_000L)))
        // same names inside one investment ledger are not a database constraint
        ok(withInvest { it.copy(markets = it.markets + BackupMarket(2, "上交所")) })
    }

    // 4.13
    @Test
    fun `validate never throws whatever a field holds`(): Unit = runBlocking {
        ok(base)
        checkAll(PropTestConfig(iterations = 3_000), AppBackupSamples.validBackups, Arb.long(), Arb.long()) { backup, value, seed ->
            assertNotNull(AppBackupValidator.validate(garble(backup, value, Random(seed))))
        }
        for (value in listOf(Long.MIN_VALUE, -1L, 0L, 1L, Long.MAX_VALUE)) {
            repeat(300) { assertNotNull(AppBackupValidator.validate(garble(base, value, Random(it)))) }
        }
    }

    /** 把随机一处换成任意整数或任意字符串。 */
    private fun garble(b: AppBackup, v: Long, rnd: Random): AppBackup {
        val s = listOf("", " ", "x", "CNY", "USD", v.toString())[rnd.nextInt(6)]
        fun <T> List<T>.one(change: (T) -> T): List<T> {
            if (isEmpty()) return this
            val at = rnd.nextInt(size)
            return mapIndexed { i, x -> if (i == at) change(x) else x }
        }
        return when (rnd.nextInt(5)) {
            0 -> b.copy(lastUsedLedgerId = v)
            1 -> b.copy(targetLedgerId = v)
            else -> b.copy(
                ledgers = b.ledgers.one { l ->
                    val i = l.invest
                    when {
                        rnd.nextInt(10) == 0 -> l.copy(name = s, id = v)
                        rnd.nextInt(10) == 0 -> l.copy(type = LedgerType.entries.random(rnd))
                        i == null -> l.copy(
                            cashbook = l.cashbook?.let { c ->
                                c.copy(entries = c.entries.one { e -> e.copy(cnyCents = v, originalCents = v) })
                            },
                        )
                        else -> l.copy(
                            invest = when (rnd.nextInt(6)) {
                                0 -> i.copy(portfolios = i.portfolios.one { it.copy(currency = s, id = v) })
                                1 -> i.copy(markets = i.markets.one { it.copy(id = v) })
                                2 -> i.copy(securities = i.securities.one { it.copy(portfolioId = v % 4, marketId = v % 3) })
                                3 -> i.copy(
                                    trades = i.trades.one {
                                        when (rnd.nextInt(5)) {
                                            0 -> it.copy(qtyE8 = v)
                                            1 -> it.copy(priceE8 = v)
                                            2 -> it.copy(fee = v)
                                            3 -> it.copy(type = TradeType.entries.random(rnd), securityId = v % 6)
                                            else -> it.copy(gross = v, occurredAt = v)
                                        }
                                    },
                                )
                                4 -> i.copy(prices = i.prices.one { it.copy(priceE8 = v, securityId = v % 6) })
                                else -> i.copy(exchanges = i.exchanges.one { it.copy(fromMinor = v, toCurrency = s) })
                            },
                        )
                    }
                },
            )
        }
    }
}
