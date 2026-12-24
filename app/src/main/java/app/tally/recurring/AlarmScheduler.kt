package app.tally.recurring

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.tally.core.recurring.AlarmPlanner
import app.tally.core.recurring.RecurrenceState
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 按现在的周期账（[rules]：全部收支账本合在一起）定下一次闹钟（只有一个，重定会覆盖），没有要记的就取消。
 * 用不精确闹钟（setAndAllowWhileIdle），不需要精确闹钟权限，系统可能让它晚到。
 * 手机重启后闹钟会丢，由 [RecurringReceiver] 收到开机广播后重定。
 */
class AlarmScheduler(
    private val context: Context,
    private val rules: suspend () -> List<RecurrenceState>,
    private val clock: () -> Long,
    private val zone: () -> ZoneId,
) {
    /** 读和定要连在一起，否则同时重定两次时，旧的结果可能盖掉新的。 */
    private val mutex = Mutex()

    suspend fun reschedule() = mutex.withLock {
        val next = AlarmPlanner.next(rules(), Instant.ofEpochMilli(clock()), zone())
        val alarms = context.getSystemService(AlarmManager::class.java)
        val ring = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, RecurringReceiver::class.java).setAction(RecurringReceiver.ACTION_ALARM),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (next == null) {
            alarms.cancel(ring)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), ring)
        }
    }
}
