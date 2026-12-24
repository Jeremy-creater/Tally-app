package app.tally.core.invest

/**
 * 一笔投资交易（纯数据）。[occurredAt] 是毫秒时间戳（精确到分钟），[qtyE8] = 数量 × 1e8，
 * [priceE8] = 价格 × 1e8，[feeMinor] = 手续费（组合币种的分）。分红只看数量，价格和手续费不算。
 */
data class Trade(
    val id: Long,
    val securityId: Long,
    val type: TradeType,
    val occurredAt: Long,
    val qtyE8: Long,
    val priceE8: Long,
    val feeMinor: Long,
    /** 期初持仓的成本总额（分，不含手续费），或现金分红的到账金额；其他类型不用它（重放也不读）。 */
    val gross: Long = 0,
)
