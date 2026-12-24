package app.tally.core.invest

/** 资金记录的三种：转入（钱进账本）、转出（钱取走）、期初资金（把某天的现金余额定为起点，算作本金）。 */
enum class CashKind { IN, OUT, OPENING }

/**
 * 一条资金记录（纯数据）。[occurredAt] 是毫秒时间戳（精确到分钟）；[amountE8] 是金额放大 1e8 的整数（8 位小数，和兑换换入金额一致）。
 */
data class CashEntry(
    val id: Long,
    val occurredAt: Long,
    val kind: CashKind,
    val currency: InvestCurrency,
    val amountE8: Long,
    val channel: String,
    val note: String,
)
