package app.tally.notify

import android.app.Notification
import android.os.Process
import android.service.notification.StatusBarNotification

const val WECHAT = "com.tencent.mm"
const val ALIPAY = "com.eg.android.AlipayGphone"

/** 假的系统通知：标题、正文和通知自带时间。 */
fun notification(title: CharSequence?, text: CharSequence?, at: Long, bigText: CharSequence? = null, flags: Int = 0): Notification =
    Notification().also { n ->
        n.`when` = at
        n.flags = flags
        if (title != null) n.extras.putCharSequence(Notification.EXTRA_TITLE, title)
        if (text != null) n.extras.putCharSequence(Notification.EXTRA_TEXT, text)
        if (bigText != null) n.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, bigText)
    }

@Suppress("DEPRECATION")
fun posted(pkg: String, n: Notification, id: Int = 1, postTime: Long = n.`when`): StatusBarNotification =
    StatusBarNotification(pkg, pkg, id, null, 0, 0, 0, n, Process.myUserHandle(), postTime)
