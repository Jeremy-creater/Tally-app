package app.tally.core.safety

import java.io.File
import kotlin.system.exitProcess

/**
 * 命令行入口，给 Gradle 任务 `:app:verifyReleaseManifest` 用。
 * 退出码：0 合格；1 有违规（逐条打印）；2 参数错误、文件不存在或无法解析（失败即拒绝）。
 */
object ManifestCheckCli {
    fun run(args: List<String>, out: Appendable): Int {
        if (args.size != 1) {
            out.appendLine("用法：ManifestCheckCli <合并后的 AndroidManifest.xml 路径>")
            return 2
        }
        val file = File(args[0])
        if (!file.isFile) {
            out.appendLine("找不到清单文件：${file.path}")
            return 2
        }
        val violations = try {
            ManifestPolicy.check(file.readText())
        } catch (e: ManifestParseException) {
            out.appendLine("${file.path}：${e.message}")
            return 2
        }
        if (violations.isEmpty()) {
            out.appendLine("清单检查通过：${file.path}")
            return 0
        }
        out.appendLine("清单检查失败（${violations.size} 条）：${file.path}")
        violations.forEach { out.appendLine("  - ${it.message}") }
        return 1
    }

    @JvmStatic
    fun main(args: Array<String>) {
        exitProcess(run(args.toList(), System.err))
    }
}
