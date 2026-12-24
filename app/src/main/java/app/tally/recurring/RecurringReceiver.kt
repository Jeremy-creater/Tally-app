package app.tally.recurring

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.tally.ui.AppContainer

/**
 * 闹钟到点、开机、App 更新、改时间、改时区：补记到期的周期账并重定闹钟。
 * 清单里不导出（exported=false）：系统广播和自己定的闹钟照样收得到，别的 App 发不进来。
 */
class RecurringReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED) return
        val automation = AppContainer.get(context).automation ?: return
        // 告诉系统还没做完，别马上回收进程。
        val pending: PendingResult? = goAsync()
        automation.catchUpInBackground(announceMissingRate = true).invokeOnCompletion { pending?.finish() }
    }

    companion object {
        const val ACTION_ALARM = "app.tally.action.RECURRING_ALARM"

        private val HANDLED = setOf(
            ACTION_ALARM,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}
