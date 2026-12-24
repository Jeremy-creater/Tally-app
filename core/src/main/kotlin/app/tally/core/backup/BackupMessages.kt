package app.tally.core.backup

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 备份文件不能恢复时给用户看的话。 */
object BackupMessages {
    private val CREATED_AT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")

    /** 恢复确认框里的备份时间，按 [zone] 换成当地时间。 */
    fun createdAt(millis: Long, zone: ZoneId): String = "备份时间：" + CREATED_AT.format(Instant.ofEpochMilli(millis).atZone(zone))

    /** 读文件的结果对应的提示；读成功（[BackupDecodeResult.Ok]）时为 null。 */
    fun decode(result: BackupDecodeResult): String? = when (result) {
        is BackupDecodeResult.Ok -> null
        BackupDecodeResult.Corrupt -> "文件已损坏，没法恢复"
        BackupDecodeResult.NotTallyBackup -> "这不是 Tally 备份文件"
        is BackupDecodeResult.NewerVersion -> "这个备份来自更新版本的 Tally，请先升级"
        is BackupDecodeResult.UnsupportedVersion -> "不支持这个备份格式（版本 ${result.version}）"
    }

    /** 文件能读，但内容前后对不上。 */
    const val INCONSISTENT = "文件已损坏：里面的数据前后对不上，没有恢复，现有数据没有改动"

    /** 第 1～5 版备份内容前后对不上时的话。 */
    @Suppress("UNUSED_PARAMETER")
    fun invalid(issue: BackupIssue): String = INCONSISTENT
}
