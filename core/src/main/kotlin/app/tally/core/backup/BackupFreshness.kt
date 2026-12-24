package app.tally.core.backup

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 备份页上“上次备份”那一行：[text] 是正文，[warn] 为真时用警示色，[hint] 是警示时多写的一句；
 * [days] 是离上次备份的本地日期天数（首页提醒的标题用），从没备份过是 null。 */
data class BackupAge(val text: String, val warn: Boolean, val hint: String?, val days: Long? = null)

/** 上次备份离现在多久、该不该警示（PRD F21）。纯逻辑，不碰安卓。 */
object BackupFreshness {
    /** 满这么多天（含）没备份就警示（F21-3）。 */
    const val WARN_DAYS = 7L

    private const val LOSS_HINT = "手机丢了或卸载，账会跟着没"

    /**
     * [lastAtMillis] 是最近一次备份写成功的时间，null = 从没备份过。天数按 [zone] 的本地日期数，不按 24 小时数；
     * 记下的时间比 [nowMillis] 还晚（改过系统时间）时按“今天”算。
     */
    fun describe(lastAtMillis: Long?, nowMillis: Long, zone: ZoneId): BackupAge {
        if (lastAtMillis == null) return BackupAge("上次备份：还没备份过", warn = true, hint = LOSS_HINT)
        val last = Instant.ofEpochMilli(lastAtMillis).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(last, today)
        if (days <= 0) return BackupAge("上次备份：今天", warn = false, hint = null, days = 0)
        val warn = days >= WARN_DAYS
        return BackupAge("上次备份：$days 天前（${dateText(last, today)}）", warn, if (warn) LOSS_HINT else null, days)
    }

    internal fun dateText(date: LocalDate, today: LocalDate): String =
        if (date.year == today.year) "${date.monthValue}月${date.dayOfMonth}日" else "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
}
