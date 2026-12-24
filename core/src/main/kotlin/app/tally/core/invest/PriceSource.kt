package app.tally.core.invest

/** 手动填过的一条现价：[enteredAt] 是保存时的时钟时间（毫秒），不能改。 */
data class PriceEntry(val id: Long, val priceE8: Long, val enteredAt: Long)

/** 现价从哪来（M7 取舍 D8）。 */
sealed interface CurrentPrice {
    /** 最近一次手动填的现价。 */
    data class Entered(val priceE8: Long, val enteredAt: Long) : CurrentPrice

    /** 没填过现价，用最后一笔买入/卖出的成交价（界面标“用成交价”）。 */
    data class TradeFallback(val priceE8: Long) : CurrentPrice

    /** 既没填过现价，也没有买卖（只有分红）：市值未知。 */
    data object None : CurrentPrice
}

/**
 * 一个标的的现价（M7 取舍 D8）：填过现价就用最近填的一条——按 (填写时间, id) 取最大，跟传入顺序无关；
 * 没填过就用持仓里最后一笔买入/卖出的成交价；都没有就是 [CurrentPrice.None]。
 * [entries] 只能是这个标的的现价记录（调用方负责）。
 */
object PriceSource {
    private val order = compareBy<PriceEntry>({ it.enteredAt }, { it.id })

    fun latest(entries: List<PriceEntry>, position: Position): CurrentPrice {
        entries.maxWithOrNull(order)?.let { return CurrentPrice.Entered(it.priceE8, it.enteredAt) }
        return position.lastTradePriceE8?.let { CurrentPrice.TradeFallback(it) } ?: CurrentPrice.None
    }
}
