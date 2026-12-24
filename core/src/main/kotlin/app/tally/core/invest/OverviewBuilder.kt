package app.tally.core.invest

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 一笔卖出的已实现盈亏或一笔现金分红（组合币种的分）和它的时间（毫秒）。 */
data class DatedRealized(val occurredAt: Long, val realizedMinor: Long)

/**
 * 总览里的一个组合：[summary] 是它的汇总（组合币种），[sells] 是它所有标的的每笔卖出和现金分红（算“今年已实现”用）。
 * [targetBp] 是目标占比（万分之一为单位，0–10000），没设是 null。
 */
data class OverviewPortfolio(
    val portfolioId: Long,
    val sortOrder: Int,
    val currency: InvestCurrency,
    val targetBp: Int?,
    val summary: PortfolioSummary,
    val sells: List<DatedRealized>,
) {
    companion object {
        /**
         * 从一个组合的全部标的历史算出总览需要的数据：汇总用 [PortfolioSummary.of]，
         * 卖出逐笔取重放得到的已实现盈亏，配上那笔交易的时间。历史不合法时的异常同 [PortfolioSummary.of]。
         */
        fun of(
            portfolioId: Long,
            sortOrder: Int,
            currency: InvestCurrency,
            targetBp: Int?,
            securities: List<SecurityHistory>,
        ): OverviewPortfolio {
            val summary = PortfolioSummary.of(securities)
            val sells = securities.flatMap { s ->
                val position = (PositionReplay.of(s.trades) as ReplayResult.Ok).position
                val at = s.trades.associate { it.id to it.occurredAt }
                position.sells.map { DatedRealized(at.getValue(it.tradeId), it.realizedMinor) } +
                    position.dividends.map { DatedRealized(at.getValue(it.tradeId), it.amountMinor) }
            }
            return OverviewPortfolio(portfolioId, sortOrder, currency, targetBp, summary, sells)
        }
    }
}

/**
 * 分布里的一个组合（按 (sortOrder, id) 排）：[marketValueMinor] 是组合币种的市值，
 * [marketValueBaseMinor] 是折合本位币后的市值；缺参考汇率时它和 [shareMille] 都是 null（界面显示“—”）。
 */
data class PortfolioRow(
    val portfolioId: Long,
    val currency: InvestCurrency,
    val targetBp: Int?,
    val marketValueMinor: Long,
    val marketValueBaseMinor: Long?,
    val shareMille: Int?,
)

/**
 * 各币种合计（按 [InvestCurrency] 顺序，只列有组合的币种）：[marketValueMinor] 是这个币种所有组合的市值之和，
 * 缺汇率也照常算；[rateE6] 是显示用的汇率（本位币 1,000,000，没填 null）；折合值和占比在缺汇率时是 null。
 */
data class CurrencyRow(
    val currency: InvestCurrency,
    val marketValueMinor: Long,
    val rateE6: Long?,
    val marketValueBaseMinor: Long?,
    val shareMille: Int?,
)

/**
 * 投资总览（F12-7，M7 取舍 D8/D13/D14），金额都是本位币的分：
 * - [totalMinor]：计入的组合（本位币或填了汇率的）各自折合后的市值之和；[netInvestedMinor] 同样折合 N 之和；
 *   [plMinor] = 总资产 − 净投入；[returnBp] = round(盈亏 × 10000 / 净投入)，净投入 ≤ 0 时 null。
 * - [realizedThisYearMinor]：卖出时间在 `now` 所在自然年（按账本时区，1 月 1 日 0:00 起算）里的已实现盈亏，
 *   每个组合先合计再折合一次。
 * - [portfolios]/[currencies]：占比以 0.1% 为单位，最大余数法，合计正好 1000；余数相同时排在前面的多得。
 *   计入的市值合计为 0 时占比都是 0；缺汇率的是 null。
 * - [missing]：缺参考汇率的币种（按 [InvestCurrency] 顺序）。
 * - [targetSumBp]：所有组合目标之和；超过 100% 时 [targetOver100]（只提示，不影响计算）。
 * - [priceUpdatedAt]：所有组合（包括缺汇率的）当前持仓里，最近一次填现价的时间中最早的那个；
 *   [pricePartial]：有持仓没填过现价（用成交价或没有价格）。
 */
data class CashRow(
    val currency: InvestCurrency,
    val balanceE8: Long,
    val rateE6: Long?,
    /** 折合本位币的分；缺汇率时 null。 */
    val baseMinor: Long?,
    val line: CashLine,
)

/** 一个币种的持仓和现金各占多少（0.01% 为单位，加起来正好 10000）；合计为 0 或现金为负时占比是 null。 */
data class PositionVsCash(
    val currency: InvestCurrency,
    val holdingsMinor: Long,
    val cashE8: Long,
    val holdingsBp: Int?,
    val cashBp: Int?,
)

/**
 * 资金相关的总览数据（F16-4、F16-5），金额是本位币的分，缺汇率的币种不计入（出现在 [Overview.missing]）：
 * - [assetsMinor] = 持仓市值 + 现金；[principalMinor] = 净转入（[principalRecordsMinor] 资金记录 + [principalExchangeMinor] 兑换里人民币换进换出的差）；
 *   [plMinor] = 总资产 − 净转入；[returnBp] = round(总盈亏 × 10000 / 净转入)，净转入 ≤ 0 时 null。
 * - 分布占比（0.1% 为单位，最大余数法）：[portfolioShares] 对应 [Overview.portfolios]，[cashShares] 对应 [cash]，
 *   [currencyShares] 是按币种的（持仓和现金合在一起）。负数现金按 0 算。
 * - [fxPlMinor]：汇兑盈亏（F18-2），总盈亏里由换汇和参考汇率带来的部分；其余（[plMinor] − [fxPlMinor]）是投资盈亏。
 */
data class CashOverview(
    val cash: List<CashRow>,
    val cashBaseMinor: Long,
    val assetsMinor: Long,
    val principalMinor: Long,
    val principalRecordsMinor: Long,
    val principalExchangeMinor: Long,
    val plMinor: Long,
    val returnBp: Long?,
    val positions: List<PositionVsCash>,
    val portfolioShares: List<Int?>,
    val cashShares: List<Int?>,
    val currencyShares: List<Pair<InvestCurrency, Int?>>,
    val fxPlMinor: Long,
)

data class Overview(
    val base: InvestCurrency,
    val totalMinor: Long,
    val netInvestedMinor: Long,
    val plMinor: Long,
    val returnBp: Long?,
    val realizedThisYearMinor: Long,
    val portfolios: List<PortfolioRow>,
    val currencies: List<CurrencyRow>,
    val missing: List<InvestCurrency>,
    val targetSumBp: Int,
    val targetOver100: Boolean,
    val priceUpdatedAt: Long?,
    val pricePartial: Boolean,
    /** 没有资金记录时为 null，总览和 0.9.5 一样。 */
    val cash: CashOverview? = null,
) {
    /** 组合占总资产（0.1% 为单位，总览和组合页同一口径）：有资金时分母含现金，否则只算持仓；缺汇率 null。 */
    fun assetShareMille(portfolioId: Long): Int? {
        val i = portfolios.indexOfFirst { it.portfolioId == portfolioId }
        return if (cash != null) cash.portfolioShares[i] else portfolios[i].shareMille
    }
}

/** 算投资总览。`now` 由调用方传入（账本的时钟），这里不读系统时间。合计放不进 Long 时抛 ArithmeticException。 */
object OverviewBuilder {
    fun build(
        portfolios: List<OverviewPortfolio>,
        rates: InvestRates,
        now: Long,
        zone: ZoneId,
        cash: CashBook? = null,
    ): Overview {
        val ordered = portfolios.sortedWith(compareBy({ it.sortOrder }, { it.portfolioId }))
        val year = Instant.ofEpochMilli(now).atZone(zone).year
        val yearStart = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val nextYearStart = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()

        var total = 0L
        var net = 0L
        var realized = 0L
        val mvBase = ordered.map { p ->
            if (rates.rateE6(p.currency) == null) return@map null
            val mv = ok(rates.convert(p.summary.marketValueMinor, p.currency))
            val n = ok(rates.convert(p.summary.netInvestedMinor, p.currency))
            var native = 0L
            for (s in p.sells) if (s.occurredAt in yearStart until nextYearStart) native = Math.addExact(native, s.realizedMinor)
            total = Math.addExact(total, mv)
            net = Math.addExact(net, n)
            realized = Math.addExact(realized, ok(rates.convert(native, p.currency)))
            mv
        }
        val pl = Math.subtractExact(total, net)

        val portfolioShares = shares(mvBase)
        val portfolioRows = ordered.mapIndexed { i, p ->
            PortfolioRow(p.portfolioId, p.currency, p.targetBp, p.summary.marketValueMinor, mvBase[i], portfolioShares[i])
        }

        val byCurrency = InvestCurrency.entries.mapNotNull { c ->
            val idx = ordered.indices.filter { ordered[it].currency == c }
            if (idx.isEmpty()) return@mapNotNull null
            var native = 0L
            for (i in idx) native = Math.addExact(native, ordered[i].summary.marketValueMinor)
            val rate = rates.rateE6(c)
            var inBase = 0L
            for (i in idx) mvBase[i]?.let { inBase = Math.addExact(inBase, it) }
            Triple(c, native, if (rate == null) null else inBase)
        }
        val currencyShares = shares(byCurrency.map { it.third })
        val currencyRows = byCurrency.mapIndexed { i, (c, native, inBase) ->
            CurrencyRow(c, native, rates.rateE6(c), inBase, currencyShares[i])
        }

        val holdings = ordered.flatMap { it.summary.holdings }
        val entered = holdings.mapNotNull { (it.metrics.price as? CurrentPrice.Entered)?.enteredAt }
        val targetSum = ordered.sumOf { it.targetBp ?: 0 }

        return Overview(
            base = rates.base,
            totalMinor = total,
            netInvestedMinor = net,
            plMinor = pl,
            returnBp = InvestRounding.returnBp(pl, net),
            realizedThisYearMinor = realized,
            portfolios = portfolioRows,
            currencies = currencyRows,
            missing = (byCurrency.filter { it.third == null }.map { it.first } + cashMissing(cash, rates)).distinct().sortedBy { it.ordinal },
            targetSumBp = targetSum,
            targetOver100 = targetSum > 10_000,
            priceUpdatedAt = entered.minOrNull(),
            pricePartial = entered.size < holdings.size,
            cash = cash?.takeIf { it.active }?.let { cashOverview(it, ordered, mvBase, rates, total) },
        )
    }

    private fun cashMissing(cash: CashBook?, rates: InvestRates): List<InvestCurrency> =
        if (cash == null || !cash.active) emptyList() else cash.lines.map { it.currency }.filter { rates.rateE6(it) == null }

    private fun cashOverview(book: CashBook, ordered: List<OverviewPortfolio>, mvBase: List<Long?>, rates: InvestRates, total: Long): CashOverview {
        val rows = book.lines.map { l ->
            val balance = l.balanceE8
            val base = (rates.convertE8(balance, l.currency) as? Converted.Ok)?.minor
            CashRow(l.currency, balance, rates.rateE6(l.currency), base, l)
        }
        var cashBase = 0L
        var records = 0L
        var exchange = 0L
        var fxPl = 0L
        for (r in rows) {
            val b = r.baseMinor ?: continue // 缺汇率的币种整个不计入
            cashBase = Math.addExact(cashBase, b)
            records = Math.addExact(records, ok(rates.convertE8(r.line.recordsNetE8, r.currency)))
            exchange = Math.addExact(exchange, ok(rates.convertE8(r.line.exchangeNetE8, r.currency)))
            // 这个币种由兑换进出的净额（换入 − 换出 − 花掉的人民币 + 拿回的人民币），按参考汇率折合
            val swapped = Math.subtractExact(r.line.exchangeInE8, r.line.exchangeOutE8)
            fxPl = Math.addExact(fxPl, ok(rates.convertE8(Math.subtractExact(swapped, r.line.exchangeNetE8), r.currency)))
        }
        val principal = Math.addExact(records, exchange)
        val assets = Math.addExact(total, cashBase)
        val pl = Math.subtractExact(assets, principal)

        // 分布：负数现金按 0 算
        val cashShare = rows.map { it.baseMinor?.coerceAtLeast(0) }
        val joint = shares(mvBase + cashShare)
        val portfolioShares = joint.take(ordered.size)
        val cashShares = joint.drop(ordered.size)
        val currencies = (ordered.map { it.currency } + rows.map { it.currency }).distinct().sortedBy { it.ordinal }
        val currencyValues = currencies.map { c ->
            if (rates.rateE6(c) == null) return@map null
            var v = 0L
            ordered.forEachIndexed { i, p -> if (p.currency == c) v = Math.addExact(v, mvBase[i] ?: 0L) }
            rows.firstOrNull { it.currency == c }?.baseMinor?.let { v = Math.addExact(v, it.coerceAtLeast(0)) }
            v
        }
        val currencyShares = currencies.zip(shares(currencyValues))

        val positions = currencies.map { c ->
            val holdings = ordered.filter { it.currency == c }.fold(0L) { a, p -> Math.addExact(a, p.summary.marketValueMinor) }
            val cashE8 = rows.firstOrNull { it.currency == c }?.balanceE8 ?: 0L
            val holdE8 = Math.multiplyExact(holdings, 1_000_000L)
            // 分母用大整数：持仓和现金都很大时相加会超过 Long，但占比本身是算得出的
            val denom = BigInteger.valueOf(holdE8).add(BigInteger.valueOf(cashE8.coerceAtLeast(0)))
            val bp = if (cashE8 < 0 || denom.signum() <= 0) null else InvestRounding.divHalfAway(
                BigInteger.valueOf(holdE8).multiply(BigInteger.valueOf(10_000)), denom,
            )?.toInt()
            PositionVsCash(c, holdings, cashE8, bp, bp?.let { 10_000 - it })
        }
        return CashOverview(
            rows, cashBase, assets, principal, records, exchange, pl, InvestRounding.returnBp(pl, principal),
            positions, portfolioShares, cashShares, currencyShares, fxPlMinor = fxPl,
        )
    }

    /** 只在确认有汇率后调用。 */
    private fun ok(c: Converted): Long = (c as Converted.Ok).minor

    /**
     * 最大余数法分 1000 份：null（缺汇率）仍是 null；合计为 0 时都是 0。
     * 先给每份 ⌊1000·v/Σ⌋，剩下的按余数从大到小补 1，余数相同给排在前面的。
     */
    private fun shares(values: List<Long?>): List<Int?> {
        val known = values.mapIndexedNotNull { i, v -> v?.let { i to BigInteger.valueOf(it) } }
        val sum = known.fold(BigInteger.ZERO) { acc, (_, v) -> acc.add(v) }
        val result = arrayOfNulls<Int>(values.size)
        if (sum.signum() == 0) {
            for ((i, _) in known) result[i] = 0
            return result.toList()
        }
        val parts = known.map { (i, v) -> Triple(i, v.multiply(THOUSAND).divide(sum).toInt(), v.multiply(THOUSAND).mod(sum)) }
        for ((i, floor, _) in parts) result[i] = floor
        val left = 1000 - parts.sumOf { it.second }
        val byRemainder = parts.sortedWith(compareByDescending<Triple<Int, Int, BigInteger>> { it.third }.thenBy { it.first })
        for ((i, floor, _) in byRemainder.take(left)) result[i] = floor + 1
        return result.toList()
    }

    private val THOUSAND: BigInteger = BigInteger.valueOf(1000)
}
