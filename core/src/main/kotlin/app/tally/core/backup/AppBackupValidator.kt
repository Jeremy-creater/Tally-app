package app.tally.core.backup

import app.tally.core.invest.CashEntry
import app.tally.core.invest.CashLedger
import app.tally.core.invest.Exchange
import app.tally.core.invest.ExchangeRate
import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.PositionReplay
import app.tally.core.invest.PriceParser
import app.tally.core.invest.QuantityParser
import app.tally.core.invest.SellExceedsHolding
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeAmountsResult
import app.tally.core.invest.TradeMath
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerName
import app.tally.core.ledger.LedgerNameResult
import app.tally.core.ledger.LedgerType

/** 投资账本里的哪张表。 */
enum class InvestTable { PORTFOLIO, MARKET, SECURITY, TRADE, PRICE, EXCHANGE, CASH }

/** 整机备份哪里前后对不上。 */
sealed interface AppBackupIssue {
    data object NoLedgers : AppBackupIssue
    data class DuplicateLedgerId(val ledgerId: Long) : AppBackupIssue
    data class BadLedgerName(val ledgerId: Long) : AppBackupIssue
    data class DuplicateLedgerName(val ledgerId: Long) : AppBackupIssue

    /** 账本类型和内容对不上（或嵌的收支内容不是第 5 版）。 */
    data class ContentMismatch(val ledgerId: Long) : AppBackupIssue
    data class BadTarget(val targetId: Long?) : AppBackupIssue
    data class BadLastUsed(val lastUsedId: Long) : AppBackupIssue
    data class Cashbook(val ledgerId: Long, val issue: BackupIssue) : AppBackupIssue
    data class InvalidId(val ledgerId: Long, val table: InvestTable, val rowId: Long) : AppBackupIssue
    data class DuplicateId(val ledgerId: Long, val table: InvestTable, val rowId: Long) : AppBackupIssue

    /** [table]、[rowId] 是指向不存在的东西的那一行。 */
    data class Dangling(val ledgerId: Long, val table: InvestTable, val rowId: Long) : AppBackupIssue

    /** [rowId] 是第一笔卖超的交易。 */
    data class Oversell(val ledgerId: Long, val rowId: Long) : AppBackupIssue
    data class OutOfRange(val ledgerId: Long, val table: InvestTable, val rowId: Long) : AppBackupIssue
    data class GrossMismatch(val ledgerId: Long, val rowId: Long) : AppBackupIssue
    data class UnknownCurrency(val ledgerId: Long, val table: InvestTable, val rowId: Long) : AppBackupIssue
    data class SameCurrencyExchange(val ledgerId: Long, val rowId: Long) : AppBackupIssue
}

sealed interface AppBackupValidation {
    data object Ok : AppBackupValidation
    data class Invalid(val issue: AppBackupIssue) : AppBackupValidation
}

/**
 * 恢复前（和写备份文件前）检查整机备份：通过的能原样写进各账本的库而不违反任何约束，App 读得动。
 * 只查这些；App 自己能存出来的状态一律放过（名字重复的标的、超过 100% 的目标占比、认不出的颜色等都不查）。
 * 从不抛异常，只报第一个问题。
 */
object AppBackupValidator {
    fun validate(backup: AppBackup): AppBackupValidation {
        val issue = ledgerList(backup) ?: contents(backup) ?: backup.ledgers.firstNotNullOfOrNull(::ledger) ?: pointers(backup)
        return if (issue == null) AppBackupValidation.Ok else AppBackupValidation.Invalid(issue)
    }

    private fun ledgerList(b: AppBackup): AppBackupIssue? {
        if (b.ledgers.isEmpty()) return AppBackupIssue.NoLedgers
        firstRepeated(b.ledgers) { it.id }?.let { return AppBackupIssue.DuplicateLedgerId(it.id) }
        val names = HashMap<Long, String>()
        for (l in b.ledgers) {
            when (LedgerName.validate(l.name, names)) {
                is LedgerNameResult.Ok -> names[l.id] = l.name
                LedgerNameResult.Duplicate -> return AppBackupIssue.DuplicateLedgerName(l.id)
                else -> return AppBackupIssue.BadLedgerName(l.id)
            }
        }
        return null
    }

    private fun contents(b: AppBackup): AppBackupIssue? =
        b.ledgers.firstOrNull { !matchesType(it) }?.let { AppBackupIssue.ContentMismatch(it.id) }

    private fun matchesType(l: BackupLedger): Boolean = when (l.type) {
        LedgerType.CASHBOOK -> l.invest == null && l.cashbook != null &&
            l.cashbook.magic == BackupSnapshot.MAGIC && l.cashbook.formatVersion == BackupSnapshot.FORMAT_VERSION
        LedgerType.INVESTMENT -> l.cashbook == null && l.invest != null
    }

    /** 目标账本：有收支账本时必须是其中一本，没有时必须是空。 */
    private fun pointers(b: AppBackup): AppBackupIssue? {
        val cashbooks = b.ledgers.filter { it.type == LedgerType.CASHBOOK }.map { it.id }
        val targetOk = if (cashbooks.isEmpty()) b.targetLedgerId == null else b.targetLedgerId in cashbooks
        return when {
            !targetOk -> AppBackupIssue.BadTarget(b.targetLedgerId)
            b.ledgers.none { it.id == b.lastUsedLedgerId } -> AppBackupIssue.BadLastUsed(b.lastUsedLedgerId)
            else -> null
        }
    }

    private fun ledger(l: BackupLedger): AppBackupIssue? {
        l.cashbook?.let { snapshot ->
            val v = BackupValidator.validate(snapshot)
            return if (v is BackupValidation.Invalid) AppBackupIssue.Cashbook(l.id, v.issue) else null
        }
        return InvestCheck(l.id, requireNotNull(l.invest)).issue()
    }

    /** 一本投资账本。 */
    private class InvestCheck(private val ledgerId: Long, private val data: InvestBackup) {
        private val portfolioIds = data.portfolios.mapTo(HashSet()) { it.id }
        private val marketIds = data.markets.mapTo(HashSet()) { it.id }
        private val securityIds = data.securities.mapTo(HashSet()) { it.id }

        fun issue(): AppBackupIssue? = ids()
            ?: data.portfolios.firstNotNullOfOrNull(::portfolio)
            ?: data.securities.firstNotNullOfOrNull(::security)
            ?: data.trades.firstNotNullOfOrNull(::trade)
            ?: data.prices.firstNotNullOfOrNull(::price)
            ?: data.exchanges.firstNotNullOfOrNull(::exchange)
            ?: data.cash.firstNotNullOfOrNull(::cash)
            ?: cashBook()
            ?: holdings()

        private fun ids(): AppBackupIssue? {
            val tables = listOf(
                InvestTable.PORTFOLIO to data.portfolios.map { it.id },
                InvestTable.MARKET to data.markets.map { it.id },
                InvestTable.SECURITY to data.securities.map { it.id },
                InvestTable.TRADE to data.trades.map { it.id },
                InvestTable.PRICE to data.prices.map { it.id },
                InvestTable.EXCHANGE to data.exchanges.map { it.id },
                InvestTable.CASH to data.cash.map { it.id },
            )
            for ((table, ids) in tables) {
                ids.firstOrNull { it <= 0 }?.let { return AppBackupIssue.InvalidId(ledgerId, table, it) }
                firstRepeated(ids) { it }?.let { return AppBackupIssue.DuplicateId(ledgerId, table, it) }
            }
            return null
        }

        private fun portfolio(p: BackupPortfolio): AppBackupIssue? =
            if (InvestCurrency.fromCode(p.currency) == null) {
                AppBackupIssue.UnknownCurrency(ledgerId, InvestTable.PORTFOLIO, p.id)
            } else {
                null
            }

        private fun security(s: BackupSecurity): AppBackupIssue? {
            val resolves = s.portfolioId in portfolioIds && (s.marketId == null || s.marketId in marketIds)
            return if (resolves) null else AppBackupIssue.Dangling(ledgerId, InvestTable.SECURITY, s.id)
        }

        private fun trade(t: BackupTrade): AppBackupIssue? {
            if (t.securityId !in securityIds) return AppBackupIssue.Dangling(ledgerId, InvestTable.TRADE, t.id)
            val outOfRange = AppBackupIssue.OutOfRange(ledgerId, InvestTable.TRADE, t.id)
            // 现金分红只有到账金额（下面交给 TradeMath 查范围），其他类型都要有数量。
            val inRange = if (t.type == TradeType.CASH_DIVIDEND) {
                t.qtyE8 == 0L && t.priceE8 == 0L && t.fee == 0L
            } else {
                t.qtyE8 in 1..QuantityParser.MAX_E8 && t.fee in 0..FeeParser.MAX_MINOR && t.priceE8 in 0..PriceParser.MAX_E8
            }
            if (!inRange) return outOfRange
            // 期初持仓的成本总额是输入（存的就是 gross），不从 数量 × 价格 算：只要 TradeMath 认它合法就行。
            // 买卖的价格必须大于 0：价格是 0 时成交额算不出来。分红不看价格和手续费，成交额是 0。
            val gross = when (val r = TradeMath.amounts(t.type, t.qtyE8, t.priceE8, t.fee, t.gross)) {
                is TradeAmountsResult.Ok -> r.amounts.gross
                is TradeAmountsResult.Err -> return outOfRange
            }
            return if (t.gross == gross) null else AppBackupIssue.GrossMismatch(ledgerId, t.id)
        }

        private fun price(p: BackupPrice): AppBackupIssue? = when {
            p.securityId !in securityIds -> AppBackupIssue.Dangling(ledgerId, InvestTable.PRICE, p.id)
            p.priceE8 !in 1..PriceParser.MAX_E8 -> AppBackupIssue.OutOfRange(ledgerId, InvestTable.PRICE, p.id)
            else -> null
        }

        private fun exchange(e: BackupExchange): AppBackupIssue? {
            val from = InvestCurrency.fromCode(e.fromCurrency)
            val to = InvestCurrency.fromCode(e.toCurrency)
            if (from == null || to == null) return AppBackupIssue.UnknownCurrency(ledgerId, InvestTable.EXCHANGE, e.id)
            if (from == to) return AppBackupIssue.SameCurrencyExchange(ledgerId, e.id)
            val outOfRange = AppBackupIssue.OutOfRange(ledgerId, InvestTable.EXCHANGE, e.id)
            if (e.fromMinor !in 1..ExchangeRate.FROM_MAX_MINOR || e.toE8 !in 1..ExchangeRate.TO_MAX_E8) return outOfRange
            // 汇率不入库，读的时候现算：算出 0 或放不进整数的记录读不出来。
            val rate = ExchangeRate.compute(from, e.fromMinor, to, e.toE8)
            return if (rate == null || rate == 0L) outOfRange else null
        }

        /** 每一行都合格，但合起来放不进整数时，恢复后总览会算不出来，所以这里就拒绝。 */
        private fun cashBook(): AppBackupIssue? {
            val entries = data.cash.map { CashEntry(it.id, it.occurredAt, it.kind, requireNotNull(InvestCurrency.fromCode(it.currency)), it.amountE8, it.channel, it.note) }
            val exchanges = data.exchanges.map {
                Exchange(
                    it.id, it.occurredAt, requireNotNull(InvestCurrency.fromCode(it.fromCurrency)), it.fromMinor,
                    requireNotNull(InvestCurrency.fromCode(it.toCurrency)), it.toE8, it.channel, it.note, it.fromExternal, it.toExternal,
                )
            }
            return try {
                CashLedger.build(entries, exchanges, emptyList())
                null
            } catch (e: ArithmeticException) {
                // 只算资金记录就放不下，错在资金记录；否则错在兑换
                val cashAlone = try {
                    CashLedger.build(entries, emptyList(), emptyList())
                    true
                } catch (e2: ArithmeticException) {
                    false
                }
                if (cashAlone) AppBackupIssue.OutOfRange(ledgerId, InvestTable.EXCHANGE, data.exchanges.first().id)
                else AppBackupIssue.OutOfRange(ledgerId, InvestTable.CASH, data.cash.first().id)
            }
        }

        private fun cash(c: BackupCash): AppBackupIssue? = when {
            InvestCurrency.fromCode(c.currency) == null -> AppBackupIssue.UnknownCurrency(ledgerId, InvestTable.CASH, c.id)
            c.amountE8 !in 1..ExchangeRate.TO_MAX_E8 -> AppBackupIssue.OutOfRange(ledgerId, InvestTable.CASH, c.id)
            else -> null
        }

        /** 按 (时间, id) 重放每个标的：任何时刻都不能卖超。前面已经保证每笔交易本身合格。 */
        private fun holdings(): AppBackupIssue? {
            for (rows in data.trades.groupBy { it.securityId }.values) {
                val trades = rows.map { Trade(it.id, it.securityId, it.type, it.occurredAt, it.qtyE8, it.priceE8, it.fee, it.gross) }
                val result = try {
                    PositionReplay.of(trades)
                } catch (e: ArithmeticException) {
                    // 持仓累计超出整数范围
                    return AppBackupIssue.OutOfRange(ledgerId, InvestTable.TRADE, rows.last().id)
                }
                if (result is SellExceedsHolding) return AppBackupIssue.Oversell(ledgerId, result.tradeId)
            }
            return null
        }
    }

    /** 第一个键和前面某项重复的项。 */
    private fun <T, K> firstRepeated(items: List<T>, key: (T) -> K): T? {
        val seen = HashSet<K>()
        return items.firstOrNull { !seen.add(key(it)) }
    }
}
