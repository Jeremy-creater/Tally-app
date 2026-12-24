package app.tally.core.safety

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * 命令行入口，给 Gradle 任务 `:app:verifyReleaseApk` 用：检查签好名的发布包。
 * 1. 包里每个条目解压后不含构建机痕迹（[ApkScanner]）；
 * 2. 包里清单申请的权限不在禁用名单里（[AaptPermissions]）；
 * 3. apksigner 验签通过，且证书 SHA-256 等于本机配置的 `tally.cert.sha256`（[CertCheck]）。
 * 退出码：0 合格；1 有问题（逐条打印）；2 包读不了或权限输出无法识别（失败即拒绝）。
 */
object ReleaseApkCheckCli {
    data class Inputs(
        val apk: File,
        val permissionDump: String,
        val signerOutput: String,
        val signerExitCode: Int,
        val expectedCert: String?,
        val needles: List<String>,
    )

    fun run(inputs: Inputs, out: Appendable): Int {
        val apk = inputs.apk
        if (!apk.isFile) {
            out.appendLine("找不到发布包：${apk.path}")
            return 2
        }
        val entries = try {
            ApkZipReader.read(apk)
        } catch (e: IOException) {
            out.appendLine("发布包读不了（不是有效的 zip）：${apk.path}：${e.message}")
            return 2
        }
        val permissionViolations = try {
            AaptPermissions.check(inputs.permissionDump)
        } catch (e: ManifestParseException) {
            out.appendLine("${apk.path}：${e.message}")
            return 2
        }

        val problems = mutableListOf<String>()
        ApkScanner.scan(entries, inputs.needles).forEach { hit ->
            val ctx = ApkScanner.context(entries.getValue(hit.entry), hit.needle)
            problems += "条目 ${hit.entry} 含有 \"${hit.needle}\"：…$ctx…"
        }
        permissionViolations.mapTo(problems) { it.message }

        var cert: String? = null
        if (inputs.signerExitCode != 0) {
            problems += "apksigner 验签失败（退出码 ${inputs.signerExitCode}）：${inputs.signerOutput.trim().take(500)}"
        } else {
            val digests = CertCheck.parseApksigner(inputs.signerOutput)
            if (digests.size != 1) {
                problems += "发布包应当只有一个签名证书，实际找到 ${digests.size} 个：$digests"
            } else {
                cert = digests.single()
                val result = CertCheck.compare(inputs.expectedCert, cert)
                if (result is CertResult.Failed) problems += result.message
            }
        }

        if (problems.isEmpty()) {
            out.appendLine("发布包检查通过：${apk.path}（${apk.length()} 字节，${entries.size} 个条目，查了 ${inputs.needles.size} 个检查字符串）")
            out.appendLine("签名证书 SHA-256 = $cert")
            return 0
        }
        out.appendLine("发布包检查失败（${problems.size} 条）：${apk.path}")
        problems.forEach { out.appendLine("  - $it") }
        return 1
    }

    private class Result(val exitCode: Int, val output: String)

    private fun exec(command: List<String>, env: Map<String, String> = emptyMap()): Result {
        val process = ProcessBuilder(command).redirectErrorStream(true).apply { environment().putAll(env) }.start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (!process.waitFor(5, TimeUnit.MINUTES)) {
            process.destroyForcibly()
            return Result(-1, "超时：$command")
        }
        return Result(process.exitValue(), output)
    }

    private fun gitEmail(): String? = try {
        exec(listOf("git", "config", "user.email")).takeIf { it.exitCode == 0 }?.output?.trim()
    } catch (e: IOException) {
        null
    }

    /** 用法：--apk <路径> --aapt2 <路径> --apksigner <路径> [--expected-cert <SHA-256>] */
    @JvmStatic
    fun main(args: Array<String>) {
        val opts = args.toList().chunked(2).filter { it.size == 2 }.associate { it[0] to it[1] }
        val apk = opts["--apk"]
        val aapt2 = opts["--aapt2"]
        val apksigner = opts["--apksigner"]
        if (apk == null || aapt2 == null || apksigner == null) {
            System.err.println("用法：ReleaseApkCheckCli --apk <路径> --aapt2 <路径> --apksigner <路径> [--expected-cert <SHA-256>]")
            exitProcess(2)
        }
        val dump = exec(listOf(aapt2, "dump", "permissions", apk)).let { if (it.exitCode == 0) it.output else "" }
        // apksigner 是个 shell 脚本，要靠 JAVA_HOME 找 java；用跑本程序的同一个 JDK。
        val signer = exec(
            listOf(apksigner, "verify", "--print-certs", apk),
            mapOf("JAVA_HOME" to System.getProperty("java.home")),
        )
        val needles = ApkScanner.needles(System.getProperty("user.home"), System.getProperty("user.name"), gitEmail())
        val inputs = Inputs(File(apk), dump, signer.output, signer.exitCode, opts["--expected-cert"], needles)
        exitProcess(run(inputs, System.err))
    }
}
