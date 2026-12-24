package app.tally.ui

import androidx.lifecycle.ViewModel
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** 记账页和报表“月”那一档看的是同一个月，选了哪个月记在这里。 */
class MonthSelection(private val clock: () -> Long, private val zone: ZoneId) : ViewModel() {
    /** 用户用箭头选定的别的月份；null 表示跟着日历走（显示当前月）。 */
    private var picked: YearMonth? = null

    fun current(): YearMonth = YearMonth.from(Instant.ofEpochMilli(clock()).atZone(zone))

    val month: YearMonth get() = picked ?: current()

    /** 手动换月；换回当前月就等于重新跟着日历走。 */
    fun pick(month: YearMonth) {
        picked = month.takeIf { it != current() }
    }
}
