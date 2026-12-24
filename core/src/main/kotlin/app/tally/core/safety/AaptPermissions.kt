package app.tally.core.safety

/**
 * 读 `aapt2 dump permissions <apk>` 的输出：取出安装包真正申请的权限，再用 [ManifestPolicy] 的同一套禁用名单检查。
 * 输出里没有 `package:` 行（命令失败、不是 aapt2 输出）时抛 [ManifestParseException]，失败即拒绝。
 */
object AaptPermissions {
    private val USES = Regex("""^uses-permission(?:-sdk-23)?:\s*name='([^']+)'""")

    fun parse(dump: String): List<String> {
        val lines = dump.lines().map { it.trim() }
        if (lines.none { it.startsWith("package:") }) {
            throw ManifestParseException("权限清单输出无法识别（没有 package: 行）：${dump.take(200)}")
        }
        return lines.mapNotNull { USES.find(it)?.groupValues?.get(1) }.distinct()
    }

    fun check(dump: String): List<ManifestViolation> =
        parse(dump).filter(ManifestPolicy::isForbidden).map { ManifestViolation.ForbiddenPermission(it) }
}
