package app.tally.core.invest

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/**
 * 一个币种对的合计（金额放大 1e8，换出的“分”已换成同一倍数）。买入 = 换到基准币，卖出 = 换出基准币。
 * [spentE8] 是买入付出的计价币，[receivedE8] 是卖出收到的计价币，[netBaseE8] 是买到减卖掉的基准币
 * （负数表示净换出）。平均价用合计算，没有那个方向时是 null。
 */
data class PairSummary(
    val pair: CurrencyPair,
    val spentE8: Long,
    val receivedE8: Long,
    val netBaseE8: Long,
    val avgBuyE6: Long?,
    val avgSellE6: Long?,
)

private val newestFirst = compareByDescending<Exchange> { it.occurredAt }.thenByDescending { it.id }

object ExchangeSummary {
    /** 最近用过的币种对排在前面；跟传入顺序无关。[list] 里的记录必须是通过了校验的。 */
    fun byPair(list: List<Exchange>): List<PairSummary> =
        list.sortedWith(newestFirst)
            .groupBy { CurrencyPair.of(it.from, it.to) }
            .map { (pair, records) -> summarize(pair, records) }

    private fun summarize(pair: CurrencyPair, records: List<Exchange>): PairSummary {
        val (buys, sells) = records.partition { it.to == pair.base }
        val spent = buys.sumOf { fromE8(it) }
        val bought = buys.sumOf { it.toE8 }
        val received = sells.sumOf { it.toE8 }
        val sold = sells.sumOf { fromE8(it) }
        return PairSummary(
            pair = pair,
            spentE8 = spent,
            receivedE8 = received,
            netBaseE8 = bought - sold,
            avgBuyE6 = average(spent, bought),
            avgSellE6 = average(received, sold),
        )
    }

    // 合计价落在各笔价格之间，每笔都放得进整数，所以这里也放得进。
    private fun average(quoteE8: Long, baseE8: Long): Long? =
        if (baseE8 == 0L) null else ExchangeRate.ratio(quoteE8, baseE8)

    // 换出的“分”换成放大 1e8：乘 1e6。单笔换出不超过 FROM_MAX_MINOR（1e11 分），乘完不超过 1e17，放得进 Long。
    private fun fromE8(e: Exchange): Long = e.fromMinor * 1_000_000L
}

/** 兑换列表里的一个月，新的在上。 */
data class MonthExchanges(val month: YearMonth, val items: List<Exchange>)

/** 按 (时间倒序, id 倒序) 排，再按账本时区 [zone] 的自然月切开；月份从新到旧。 */
object ExchangeGroups {
    fun byMonth(list: List<Exchange>, zone: ZoneId): List<MonthExchanges> =
        list.sortedWith(newestFirst)
            .groupBy { YearMonth.from(Instant.ofEpochMilli(it.occurredAt).atZone(zone)) }
            .map { (month, items) -> MonthExchanges(month, items) }
}

/** 用过的渠道：不重复、不含空白，最近用的在前。 */
object ExchangeChannels {
    fun used(list: List<Exchange>): List<String> =
        list.sortedWith(newestFirst).map { it.channel.trim() }.filter { it.isNotEmpty() }.distinct()
}
