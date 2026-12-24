package app.tally.notify

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import app.tally.core.notify.NotificationAccess

/** 本 App 有没有“通知使用权”，以及请系统重新连接监听服务。 */
object ListenerAccess {
    private const val ENABLED_LISTENERS = "enabled_notification_listeners"

    private fun component(context: Context) = ComponentName(context, PaymentNotificationListener::class.java)

    fun isGranted(context: Context): Boolean {
        val own = component(context)
        val setting = Settings.Secure.getString(context.contentResolver, ENABLED_LISTENERS)
        return NotificationAccess.isGranted(setting, own.packageName, own.className)
    }

    /** 回到前台时调用：有的手机系统会把监听服务断掉。返回有没有发出请求。 */
    fun rebindIfGranted(context: Context): Boolean {
        if (!isGranted(context)) return false
        return try {
            NotificationListenerService.requestRebind(component(context))
            true
        } catch (e: RuntimeException) {
            false
        }
    }
}
