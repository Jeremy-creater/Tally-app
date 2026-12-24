package app.tally.recurring

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** 通知权限。Android 13 起要向用户申请，之前的版本默认就有。 */
object NotificationPermission {
    fun granted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * 界面保存周期账时调用：返回要申请的权限名，不需要申请时返回 null。
     * 只在保存第一条周期账（[firstRule]）时申请，打开 App 时不问。
     */
    fun toRequest(context: Context, firstRule: Boolean): String? =
        if (firstRule && !granted(context)) Manifest.permission.POST_NOTIFICATIONS else null
}
