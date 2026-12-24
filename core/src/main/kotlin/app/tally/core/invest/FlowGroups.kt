package app.tally.core.invest

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** 流水里的一个月：[trades] 是这个月的交易，新的在上。 */
data class FlowGroup(val month: YearMonth, val trades: List<Trade>)

/**
 * 把交易排成流水（PRD F12，效果图 ⑩）：按 (时间倒序, id 倒序)，再按账本时区 [zone] 的自然月切开。
 * 月份从新到旧，没有空月份；跟传入顺序无关。
 */
object FlowGroups {
    private val newestFirst = compareByDescending<Trade> { it.occurredAt }.thenByDescending { it.id }

    fun of(trades: List<Trade>, zone: ZoneId): List<FlowGroup> =
        trades.sortedWith(newestFirst)
            .groupBy { YearMonth.from(Instant.ofEpochMilli(it.occurredAt).atZone(zone)) }
            .map { (month, inMonth) -> FlowGroup(month, inMonth) }
}

/** 流水里的一条：交易、资金记录或兑换。 */
sealed interface FlowEntry {
    val occurredAt: Long
    val id: Long

    data class OfTrade(val trade: Trade) : FlowEntry {
        override val occurredAt: Long get() = trade.occurredAt
        override val id: Long get() = trade.id
    }

    data class OfCash(val cash: CashEntry) : FlowEntry {
        override val occurredAt: Long get() = cash.occurredAt
        override val id: Long get() = cash.id
    }

    data class OfExchange(val exchange: Exchange) : FlowEntry {
        override val occurredAt: Long get() = exchange.occurredAt
        override val id: Long get() = exchange.id
    }
}

/** 混排的流水里的一个月。 */
data class FlowEntryGroup(val month: YearMonth, val entries: List<FlowEntry>)

/** 交易、资金记录和兑换按 (时间倒序，同一时刻先交易、再资金、后兑换，再按 id 倒序) 排，按账本时区的自然月切开。 */
fun FlowGroups.mixed(trades: List<Trade>, cash: List<CashEntry>, zone: ZoneId, exchanges: List<Exchange> = emptyList()): List<FlowEntryGroup> {
    val all = trades.map<Trade, FlowEntry> { FlowEntry.OfTrade(it) } + cash.map { FlowEntry.OfCash(it) } +
        exchanges.map { FlowEntry.OfExchange(it) }
    val order = compareByDescending<FlowEntry> { it.occurredAt }
        .thenBy { when (it) { is FlowEntry.OfTrade -> 0; is FlowEntry.OfCash -> 1; is FlowEntry.OfExchange -> 2 } }
        .thenByDescending { it.id }
    return all.sortedWith(order)
        .groupBy { YearMonth.from(Instant.ofEpochMilli(it.occurredAt).atZone(zone)) }
        .map { (month, inMonth) -> FlowEntryGroup(month, inMonth) }
}
