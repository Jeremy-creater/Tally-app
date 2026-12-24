package app.tally.core.notify

import app.tally.core.entry.EntryType

/** 判断重复时需要知道的一笔已有账目。[fromNotification] 表示它本身就是通知记进去的。 */
data class RecordedEntry(
    val type: EntryType,
    val cnyCents: Long,
    val occurredAt: Long,
    val fromNotification: Boolean,
)

/** “可能已经记过”（PRD F10-5）。 */
object PossibleDuplicate {
    /** 时间相差不超过 5 分钟（含）。查账时前后各取这么多就够了。 */
    const val WINDOW_MILLIS = 5L * 60 * 1000

    /**
     * 有没有一笔不是通知记进去的账（手动、周期账都算），类型相同、折合人民币金额相同、时间在窗口内。
     * 通知记的账不参与：两笔金额相同的付款就是两笔。
     */
    fun isRecorded(type: EntryType, cents: Long, occurredAt: Long, entries: List<RecordedEntry>): Boolean =
        entries.any {
            !it.fromNotification && it.type == type && it.cnyCents == cents &&
                it.occurredAt in occurredAt - WINDOW_MILLIS..occurredAt + WINDOW_MILLIS
        }
}
