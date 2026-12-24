package app.tally.recurring

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.tally.MainActivity
import app.tally.R
import app.tally.core.recurring.RecurringNotice

/**
 * 发周期账通知。点通知打开 App 首页，开着应用锁时照常先解锁。没有通知权限时什么都不做。
 * “记了几笔”和“缺汇率”各占一个固定位置，新的覆盖旧的，不会堆一排。
 */
class Notifier(private val context: Context) {
    fun recorded(count: Int) = post(ID_RECORDED, RecurringNotice.recorded(count))

    fun missingRate() = post(ID_MISSING_RATE, RecurringNotice.MISSING_RATE)

    private fun post(id: Int, text: String) {
        if (!NotificationPermission.granted(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, RecurringNotice.TITLE, NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            id,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_widget_add)
                .setContentTitle(RecurringNotice.TITLE)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    private companion object {
        const val CHANNEL = "recurring"
        const val ID_RECORDED = 1
        const val ID_MISSING_RATE = 2
    }
}
