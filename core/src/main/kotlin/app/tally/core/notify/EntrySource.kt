package app.tally.core.notify

/** 一笔账（或待确认的一笔）是从哪个应用的通知记下的。名字就是数据库和备份文件里存的值，不能改。 */
enum class EntrySource {
    WECHAT,
    ALIPAY,
    ;

    companion object {
        /** 通知来自哪个应用包名；不是微信、支付宝本身时是 null。 */
        fun fromPackage(packageName: String): EntrySource? = when (packageName) {
            NotificationRules.WECHAT -> WECHAT
            NotificationRules.ALIPAY -> ALIPAY
            else -> null
        }
    }
}
