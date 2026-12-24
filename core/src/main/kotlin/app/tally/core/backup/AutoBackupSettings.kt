package app.tally.core.backup

/**
 * 自动备份的设置（PRD F21-8～F21-12），存在登记库 meta.db 的 setting 表里，不进备份文件、整机恢复也不改。
 * [folder] 是选的文件夹（tree URI 字符串），null 就是没开；[lastAt] 是上次自动备份成功的时间（毫秒）；
 * [error] 是最近一次失败（成功一次就清掉）。
 */
data class AutoBackupSettings(
    val folder: String? = null,
    val lastAt: Long? = null,
    val error: AutoBackupError? = null,
) {
    val enabled: Boolean get() = folder != null
}
