package app.tally.notify

import android.app.Notification
import android.os.Bundle
import android.service.notification.StatusBarNotification
import app.tally.core.notify.PaymentRecognizer
import app.tally.data.IncomingNotification

/**
 * 系统的通知对象 → 要处理的内容。别的应用的通知不打开就丢；分组摘要跳过（内容在子通知里）。
 * 有长正文用长正文。标题和正文去掉首尾空白和换行（识别规则要求整段一致，它自己不修剪）。
 */
object NotificationReader {
    fun read(notification: StatusBarNotification): IncomingNotification? =
        read(notification.packageName, notification.postTime) { notification.notification }

    /** [notification] 只有来源应用对得上时才会取。 */
    internal fun read(packageName: String, postTime: Long, notification: () -> Notification?): IncomingNotification? {
        if (!PaymentRecognizer.isPaymentSource(packageName)) return null
        val n = notification() ?: return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val extras: Bundle = n.extras ?: return null
        val title = extras.string(Notification.EXTRA_TITLE) ?: return null
        val text = extras.string(Notification.EXTRA_BIG_TEXT) ?: extras.string(Notification.EXTRA_TEXT) ?: return null
        return IncomingNotification(packageName, title, text, n.`when`, postTime)
    }

    /** 不是文字、或者只有空白时当作没有。 */
    private fun Bundle.string(key: String): String? = getCharSequence(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
}
