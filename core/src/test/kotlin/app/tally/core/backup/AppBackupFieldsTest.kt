package app.tally.core.backup

import app.tally.core.backup.AppBackupSamples.cashbookLedger
import app.tally.core.backup.AppBackupSamples.golden
import app.tally.core.backup.AppBackupSamples.goldenCashbook
import app.tally.core.backup.AppBackupSamples.goldenInvest
import app.tally.core.backup.AppBackupSamples.investLedger
import app.tally.core.ledger.LedgerType
import org.junit.Assert.assertEquals
import org.junit.Test

/** 恢复时要一项项取出来写进库的内容，和校验结果里指出的位置。 */
class AppBackupFieldsTest {
    @Test
    fun `each field of a decoded file is in the property that restore writes from`() {
        val b = (AppBackupCodec.decode(AppBackupSamples.goldenText()) as AppBackupDecodeResult.Full).backup
        assertEquals(listOf("tally-backup", 10), listOf(b.magic, b.formatVersion))
        assertEquals(listOf("green" to "book", "navy" to "chart"), b.ledgers.map { it.color to it.icon })
        val data = requireNotNull(b.ledgers[1].invest)
        assertEquals(
            listOf(listOf("A股", 6000, 0, "green"), listOf("美股", null, 1, null)),
            data.portfolios.map { listOf(it.name, it.targetBp, it.sortOrder, it.colorKey) },
        )
        assertEquals(listOf("上交所"), data.markets.map { it.name })
        assertEquals(
            listOf(listOf("沪深300ETF", "510300", 0), listOf("假标的", null, 0)),
            data.securities.map { listOf(it.name, it.code, it.sortOrder) },
        )
        assertEquals(listOf("定投", "", ""), data.trades.map { it.note })
        assertEquals(listOf(1_796_000_000_000), data.prices.map { it.enteredAt })
        assertEquals(
            listOf(1_767_578_400_000 to "银行", 1_767_751_200_000 to "假渠道", 1_767_664_800_000 to ""),
            data.exchanges.map { it.occurredAt to it.channel },
        )
        assertEquals(listOf("", "两项都填", "假备注"), data.exchanges.map { it.note })
        assertEquals("7100000", data.settings["invest.rate.USD"])
    }

    @Test
    fun `a refusal says which ledger, table and row it is about`() {
        fun issue(b: AppBackup) = (AppBackupValidator.validate(b) as AppBackupValidation.Invalid).issue
        val cash = golden.ledgers[0]
        fun second(ledger: BackupLedger) = golden.copy(ledgers = listOf(cash, ledger))
        fun invest(change: (InvestBackup) -> InvestBackup) = issue(second(investLedger(3, "A股", change(goldenInvest))))
        val i = goldenInvest
        val buy = i.trades[0]

        assertEquals(1L, (issue(second(investLedger(1, "A股"))) as AppBackupIssue.DuplicateLedgerId).ledgerId)
        assertEquals(3L, (issue(second(investLedger(3, ""))) as AppBackupIssue.BadLedgerName).ledgerId)
        assertEquals(3L, (issue(second(investLedger(3, "生活账本"))) as AppBackupIssue.DuplicateLedgerName).ledgerId)
        assertEquals(3L, (issue(second(cashbookLedger(3, "A股").copy(type = LedgerType.INVESTMENT))) as AppBackupIssue.ContentMismatch).ledgerId)
        assertEquals(3L, (issue(golden.copy(targetLedgerId = 3)) as AppBackupIssue.BadTarget).targetId)
        assertEquals(8L, (issue(golden.copy(lastUsedLedgerId = 8)) as AppBackupIssue.BadLastUsed).lastUsedId)
        val broken = cashbookLedger(3, "旅行", goldenCashbook.copy(entryTags = listOf(BackupEntryTag(1, 9))))
        val inner = issue(second(broken)) as AppBackupIssue.Cashbook
        assertEquals(3L to BackupIssue.DanglingTag(9), inner.ledgerId to inner.issue)

        val invalid = invest { it.copy(markets = listOf(BackupMarket(0, "x"))) } as AppBackupIssue.InvalidId
        assertEquals(listOf(3L, InvestTable.MARKET, 0L), listOf(invalid.ledgerId, invalid.table, invalid.rowId))
        val twice = invest { it.copy(prices = it.prices + it.prices) } as AppBackupIssue.DuplicateId
        assertEquals(listOf(3L, InvestTable.PRICE, 1L), listOf(twice.ledgerId, twice.table, twice.rowId))
        val dangling = invest { it.copy(portfolios = it.portfolios.take(1)) } as AppBackupIssue.Dangling
        assertEquals(listOf(3L, InvestTable.SECURITY, 2L), listOf(dangling.ledgerId, dangling.table, dangling.rowId))
        val oversell = invest { it.copy(trades = listOf(i.trades[2])) } as AppBackupIssue.Oversell
        assertEquals(3L to 3L, oversell.ledgerId to oversell.rowId)
        val range = invest { it.copy(trades = listOf(buy.copy(qtyE8 = 0))) } as AppBackupIssue.OutOfRange
        assertEquals(listOf(3L, InvestTable.TRADE, 1L), listOf(range.ledgerId, range.table, range.rowId))
        val gross = invest { it.copy(trades = listOf(buy.copy(gross = 1))) } as AppBackupIssue.GrossMismatch
        assertEquals(3L to 1L, gross.ledgerId to gross.rowId)
        val currency = invest { it.copy(exchanges = listOf(i.exchanges[0].copy(toCurrency = "EUR"))) } as AppBackupIssue.UnknownCurrency
        assertEquals(listOf(3L, InvestTable.EXCHANGE, 1L), listOf(currency.ledgerId, currency.table, currency.rowId))
        val same = invest { it.copy(exchanges = listOf(i.exchanges[0].copy(toCurrency = "CNY"))) } as AppBackupIssue.SameCurrencyExchange
        assertEquals(3L to 1L, same.ledgerId to same.rowId)
    }

    @Test
    fun `refused files and restore plans carry their details`() {
        assertEquals(11, (AppBackupCodec.decode("""{"magic":"tally-backup","formatVersion":11}""") as AppBackupDecodeResult.NewerVersion).version)
        assertEquals(0, (AppBackupCodec.decode("""{"magic":"tally-backup","formatVersion":0}""") as AppBackupDecodeResult.UnsupportedVersion).version)
        val legacy = AppBackupCodec.decode(BackupCodec.encode(goldenCashbook)) as AppBackupDecodeResult.Legacy
        assertEquals(goldenCashbook, legacy.snapshot)

        assertEquals("生活账本", (RestorePlanner.legacyTarget(emptyList()) as LegacyTarget.Create).name)
        val existing = RestorePlanner.legacyTarget(listOf(PlanLedger(4, "生活账本", LedgerType.CASHBOOK)))
        assertEquals(4L, (existing as LegacyTarget.Overwrite).id)

        val note = LocalUnrecognized("com.fake.pay", "支付", "假通知", 5)
        val phone = listOf(OldLedger(1, "生活账本", LedgerType.CASHBOOK, unrecognized = listOf(note)))
        val moved = RestorePlanner.localState(phone, 1, golden).getValue(1).unrecognized.single()
        assertEquals(listOf("com.fake.pay", "支付", "假通知", 5L), listOf(moved.source, moved.title, moved.text, moved.postedAt))
    }
}
