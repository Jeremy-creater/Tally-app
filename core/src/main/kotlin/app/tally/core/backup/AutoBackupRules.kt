package app.tally.core.backup

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/** 自动备份失败的原因（PRD F21-11），只有三种；[text] 是备份页上显示的原文。 */
sealed class AutoBackupFailure {
    abstract val text: String

    /** 文件夹被删、授权被收回。 */
    data object Folder : AutoBackupFailure() {
        override val text: String = "找不到这个文件夹或没有权限了，请换个文件夹"
    }

    /** 写不进去（空间不够等）；存的值读不懂时也当成这一种。 */
    data object Write : AutoBackupFailure() {
        override val text: String = "写不进这个文件夹（可能空间不够），下次打开 App 会再试"
    }

    /** 某本账本读不出来，没写出文件。 */
    data class Ledger(val name: String) : AutoBackupFailure() {
        override val text: String get() = "账本「$name」读不出来，没有写出备份"
    }
}

/**
 * 登记库里 `backup.autoError` 存的值：失败时间 [at]（毫秒）和原因。存成 `时间|folder`、`时间|write`、`时间|ledger:账本名`。
 * 读不懂的值一律当“写不进去”，时间能认出来就留着、认不出是 null；从不抛异常。
 */
data class AutoBackupError(val at: Long?, val reason: AutoBackupFailure) {
    companion object {
        private const val FOLDER = "folder"
        private const val WRITE = "write"
        private const val LEDGER = "ledger:"

        fun encode(at: Long, reason: AutoBackupFailure): String = "$at|" + when (reason) {
            AutoBackupFailure.Folder -> FOLDER
            AutoBackupFailure.Write -> WRITE
            is AutoBackupFailure.Ledger -> LEDGER + reason.name
        }

        /** null（没存过）→ null。 */
        fun decode(stored: String?): AutoBackupError? {
            if (stored == null) return null
            val bar = stored.indexOf('|')
            val atText = if (bar < 0) stored else stored.substring(0, bar)
            // 只认规范写法（encode 写出来的样子），"+5"、"05" 都不算
            val at = atText.toLongOrNull()?.takeIf { it.toString() == atText }
            if (at == null || bar < 0) return AutoBackupError(at, AutoBackupFailure.Write)
            val code = stored.substring(bar + 1)
            val reason = when {
                code == FOLDER -> AutoBackupFailure.Folder
                code == WRITE -> AutoBackupFailure.Write
                code.startsWith(LEDGER) -> AutoBackupFailure.Ledger(code.substring(LEDGER.length))
                else -> AutoBackupFailure.Write
            }
            return AutoBackupError(at, reason)
        }
    }
}

/** 自动备份的纯规则（PRD F21-8～F21-12），不碰安卓。时间都是毫秒，日期按 [ZoneId] 的本地日期算。 */
object AutoBackupRules {
    /** 文件夹里只留这么多份自动备份（F21-9）。 */
    const val KEEP = 7

    private val NAME = Regex("^tally-auto-([0-9]{4})-([0-9]{2})-([0-9]{2})\\.json$")

    /**
     * 今天该不该自动备份（F21-8）：从没自动备份过，或上次自动备份成功的本地日期不是今天，就该备份。
     * 记下的时间落在今天以后（手机时间往回调过）也算该备份，不会因此停住。
     */
    fun isDue(autoLastAt: Long?, nowMillis: Long, zone: ZoneId): Boolean {
        if (autoLastAt == null) return true
        return localDate(autoLastAt, zone) != localDate(nowMillis, zone)
    }

    /** 当天自动备份的文件名：`tally-auto-YYYY-MM-DD.json`（固定 ASCII 数字，不随手机语言变）。 */
    fun fileName(date: LocalDate): String =
        String.format(Locale.ROOT, "tally-auto-%04d-%02d-%02d.json", date.year, date.monthValue, date.dayOfMonth)

    /** 只认严格的 `tally-auto-YYYY-MM-DD.json`（大小写、多余字符都不认），且必须是真实日期、年份 1000～9999；否则 null。 */
    fun parseDate(name: String): LocalDate? {
        val m = NAME.matchEntire(name) ?: return null
        val (y, mo, d) = m.destructured
        val year = y.toInt()
        if (year < 1000) return null
        return try {
            LocalDate.of(year, mo.toInt(), d.toInt())
        } catch (_: DateTimeException) {
            null
        }
    }

    /**
     * 写成功后该删的旧自动备份（F21-9）。只看认得出的名字；[justWritten] 永远不删，且算在 [keep] 份里，
     * 其余按日期从新到旧留够，剩下的删。
     */
    fun toDelete(names: Collection<String>, justWritten: String, keep: Int = KEEP): Set<String> {
        val matching = names.toSet().mapNotNull { n -> parseDate(n)?.let { n to it } }
        val jwPresent = matching.any { it.first == justWritten }
        val slots = if (jwPresent) keep - 1 else keep
        return matching
            .filter { it.first != justWritten }
            .sortedByDescending { it.second }
            .drop(maxOf(slots, 0))
            .map { it.first }
            .toSet()
    }

    /**
     * 备份页“自动备份”一块里的那一行：成功时“上次自动备份：今天 / N 天前（M月D日）”；
     * 有比上次成功更新的失败时“上次自动备份失败（M月D日）：原因”。都没有时 null（不显示）。
     * 日期写法同 [BackupFreshness]：不是今年才写年份。
     */
    fun statusLine(autoLastAt: Long?, error: AutoBackupError?, nowMillis: Long, zone: ZoneId): String? {
        val today = localDate(nowMillis, zone)
        if (error != null && (autoLastAt == null || error.at == null || error.at > autoLastAt)) {
            val date = error.at?.let { "（${BackupFreshness.dateText(localDate(it, zone), today)}）" } ?: ""
            return "上次自动备份失败$date：${error.reason.text}"
        }
        if (autoLastAt == null) return null
        val last = localDate(autoLastAt, zone)
        val days = ChronoUnit.DAYS.between(last, today)
        if (days <= 0) return "上次自动备份：今天"
        return "上次自动备份：$days 天前（${BackupFreshness.dateText(last, today)}）"
    }

    private fun localDate(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
}
