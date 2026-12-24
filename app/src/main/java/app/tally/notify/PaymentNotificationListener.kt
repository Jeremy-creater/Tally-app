package app.tally.notify

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.tally.ui.AppContainer

/**
 * 系统的通知监听服务（用户在系统里给了“通知使用权”才会连上）。只做转交，规则都在别处。
 */
class PaymentNotificationListener : NotificationListenerService() {
    private val intake get() = AppContainer.get(this).notificationIntake

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) intake.receive(listOf(sbn))
    }

    /** 系统把服务断开了：还有使用权就请它重新连接。 */
    override fun onListenerDisconnected() {
        ListenerAccess.rebindIfGranted(this)
    }

    /** 刚连上时把还挂在通知栏里的过一遍：断开期间的付款能补回来，处理过的和开启开关之前的不记。 */
    override fun onListenerConnected() {
        val active = try {
            activeNotifications
        } catch (e: RuntimeException) {
            // 连接又断了时系统会抛异常
            null
        }
        intake.replay(active?.filterNotNull().orEmpty())
    }
}
