package app.tally.core.notify

/** “通知使用权”给没给：系统把有权限的监听服务记成一串用冒号隔开的“包名/类名”。 */
object NotificationAccess {
    /** [setting] 里有没有正好是这个包的这个类的一项；类名以点开头时是省略了包名的写法。 */
    fun isGranted(setting: String?, packageName: String, className: String): Boolean =
        setting.orEmpty().split(':').any { item ->
            val parts = item.split('/')
            if (parts.size != 2 || parts[0] != packageName) {
                false
            } else {
                val name = if (parts[1].startsWith(".")) parts[0] + parts[1] else parts[1]
                name == className
            }
        }
}
