package app.tally.core.export

import app.tally.core.invest.CashEntry
import app.tally.core.invest.CashKind
import app.tally.core.invest.CurrencyPair
import app.tally.core.invest.Exchange
import app.tally.core.invest.ExchangeRate
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestDecimal
import app.tally.core.invest.PriceParser
import app.tally.core.invest.QuantityParser
import app.tally.core.invest.TradeType
import app.tally.core.money.AmountFormatter
import java.time.ZoneId

/**
 * 导出的一笔交易。组合、标的、代码、市场的名字已经查好。[qtyE8] = 数量 × 1e8，[priceE8] = 价格 × 1e8，
 * [grossMinor]（成交额）和 [feeMinor] 是组合币种的分。[id] 只用来在同一时刻的记录之间定先后，不导出。
 */
data class TradeCsvRow(
    val id: Long,
    val occurredAt: Long,
    val type: TradeType,
    val portfolio: String,
    val security: String,
    val code: String?,
    val market: String?,
    val currency: InvestCurrency,
    val qtyE8: Long,
    val priceE8: Long,
    val grossMinor: Long,
    val feeMinor: Long,
    val note: String,
)

/**
 * 投资账本的三种 CSV（交易记录、兑换记录、资金记录），写法和 [CsvExporter] 一样。
 * 行按时间从早到晚，同一时刻按 id 从小到大。金额、数量、价格都不带千分位。
 */
object InvestCsvExporter {
    private val TRADE_COLUMNS = listOf("日期", "时间", "类型", "组合", "标的", "代码", "市场", "币种", "数量", "成交价", "成交额", "手续费", "花费或拿回", "备注")
    private val EXCHANGE_COLUMNS = listOf("日期", "时间", "换出币种", "换出金额", "换入币种", "换入金额", "汇率", "汇率说明", "渠道", "备注")
    private val CASH_COLUMNS = listOf("日期", "时间", "类型", "币种", "金额", "渠道", "备注")

    fun trades(rows: List<TradeCsvRow>, zone: ZoneId): ByteArray =
        CsvText.document(
            TRADE_COLUMNS,
            rows.sortedWith(compareBy<TradeCsvRow> { it.occurredAt }.thenBy { it.id }).map { tradeFields(it, zone) },
        )

    fun exchanges(list: List<Exchange>, zone: ZoneId): ByteArray =
        CsvText.document(
            EXCHANGE_COLUMNS,
            list.sortedWith(compareBy<Exchange> { it.occurredAt }.thenBy { it.id }).map { exchangeFields(it, zone) },
        )

    fun cash(list: List<CashEntry>, zone: ZoneId): ByteArray =
        CsvText.document(
            CASH_COLUMNS,
            list.sortedWith(compareBy<CashEntry> { it.occurredAt }.thenBy { it.id }).map { cashFields(it, zone) },
        )

    private fun cashFields(c: CashEntry, zone: ZoneId): List<String> = CsvText.dateAndTime(c.occurredAt, zone) + listOf(
        when (c.kind) {
            CashKind.IN -> "转入"
            CashKind.OUT -> "转出"
            CashKind.OPENING -> "期初资金"
        },
        c.currency.nameZh,
        ExchangeRate.plainTo(c.amountE8),
        CsvText.userText(c.channel),
        CsvText.userText(c.note),
    )

    private fun tradeFields(r: TradeCsvRow, zone: ZoneId): List<String> {
        val label: String
        // 成交价、成交额、手续费、花费或拿回。份额分红只加数量，这四列留空；现金分红只有拿回的钱，数量也留空。
        val money: List<String>
        when (r.type) {
            TradeType.BUY -> {
                label = "买入"
                money = moneyFields(r, r.grossMinor + r.feeMinor)
            }
            TradeType.SELL -> {
                label = "卖出"
                money = moneyFields(r, r.grossMinor - r.feeMinor)
            }
            TradeType.OPENING -> {
                label = "期初持仓"
                money = moneyFields(r, r.grossMinor + r.feeMinor)
            }
            TradeType.CASH_DIVIDEND -> {
                label = "现金分红"
                money = listOf("", "", "", AmountFormatter.formatCents(r.grossMinor))
            }
            TradeType.DIVIDEND -> {
                label = "分红"
                money = listOf("", "", "", "")
            }
        }
        return CsvText.dateAndTime(r.occurredAt, zone) + listOf(
            label,
            CsvText.userText(r.portfolio),
            CsvText.userText(r.security),
            CsvText.userText(r.code.orEmpty()),
            CsvText.userText(r.market.orEmpty()),
            r.currency.nameZh,
            if (r.type == TradeType.CASH_DIVIDEND) "" else InvestDecimal.plainTrimmed(r.qtyE8, QuantityParser.SCALE),
        ) + money + CsvText.userText(r.note)
    }

    private fun moneyFields(r: TradeCsvRow, total: Long): List<String> = listOf(
        InvestDecimal.plainTrimmed(r.priceE8, PriceParser.SCALE),
        AmountFormatter.formatCents(r.grossMinor),
        AmountFormatter.formatCents(r.feeMinor),
        AmountFormatter.formatCents(total),
    )

    private fun exchangeFields(e: Exchange, zone: ZoneId): List<String> {
        val pair = CurrencyPair.of(e.from, e.to)
        val rate = ExchangeRate.full(ExchangeRate.of(e))
        return CsvText.dateAndTime(e.occurredAt, zone) + listOf(
            e.from.nameZh,
            AmountFormatter.formatCents(e.fromMinor),
            e.to.nameZh,
            ExchangeRate.plainTo(e.toE8),
            rate,
            "1 ${pair.base.code} = $rate ${pair.quote.code}",
            CsvText.userText(e.channel),
            CsvText.userText(e.note),
        )
    }
}
