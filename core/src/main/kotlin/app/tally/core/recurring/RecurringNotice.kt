package app.tally.core.recurring

/** 周期账通知的文字。锁屏上也看得到，所以只说几笔或缺汇率，不带金额、分类和备注。 */
object RecurringNotice {
    const val TITLE = "周期账"
    const val MISSING_RATE = "有周期账缺汇率"

    fun recorded(count: Int): String = "已自动记 $count 笔周期账"
}
