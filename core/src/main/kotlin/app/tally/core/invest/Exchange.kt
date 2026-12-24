package app.tally.core.invest

/**
 * 一笔货币兑换（纯数据）。[occurredAt] 是毫秒时间戳（精确到分钟）。换出金额 [fromMinor] 是换出币种的“分”（2 位小数）；
 * 换入金额 [toE8] 是换入币种放大 1e8 的整数（8 位小数，按实际换入的填）。汇率不存，读的时候算。
 */
data class Exchange(
    val id: Long,
    val occurredAt: Long,
    val from: InvestCurrency,
    val fromMinor: Long,
    val to: InvestCurrency,
    val toE8: Long,
    val channel: String,
    val note: String,
    /** 换出的钱来自账本外（true）还是账本内现金（false）；旧记录升级后是 true（不动现金）。 */
    val fromExternal: Boolean = true,
    /** 换入的钱去了账本外（true）还是账本内现金（false）；旧记录升级后是 true（不动现金）。 */
    val toExternal: Boolean = true,
)
