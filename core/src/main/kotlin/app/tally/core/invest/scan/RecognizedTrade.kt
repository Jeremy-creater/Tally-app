package app.tally.core.invest.scan

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import java.time.LocalDate
import java.time.LocalTime

/** 图上的时间认到哪一步。 */
enum class TimePrecision { MINUTE, DATE_ONLY, MISSING }

/** 这一笔在原图上占的范围。 */
data class ScanRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * 从一张图里认出的一笔交易。认不出的项一律是 null，绝不猜、不填 0。
 * [type] 页面上该有的买卖方向认不到时是 null；本来就没有买卖字样的页面（定投详情）是买入。
 * [priceComputed] = 图上没有成交价，是用金额 ÷ 数量算的；
 * [quantityDisagrees] = 两处数量对不上，需要用户核对。
 */
data class RecognizedTrade(
    val name: String?,
    val code: String?,
    val type: TradeType?,
    val qtyE8: Long?,
    val priceE8: Long?,
    val amountMinor: Long?,
    val feeMinor: Long?,
    val currency: InvestCurrency,
    val date: LocalDate?,
    val time: LocalTime?,
    val priceComputed: Boolean = false,
    val quantityDisagrees: Boolean = false,
    val source: ScanRect = ScanRect(0, 0, 0, 0),
) {
    val timePrecision: TimePrecision
        get() = when {
            date == null -> TimePrecision.MISSING
            time == null -> TimePrecision.DATE_ONLY
            else -> TimePrecision.MINUTE
        }
}
