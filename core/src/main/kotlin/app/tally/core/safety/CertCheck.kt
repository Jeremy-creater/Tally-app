package app.tally.core.safety

sealed interface CertResult {
    data object Match : CertResult
    data class Failed(val message: String) : CertResult
}

/**
 * 发布包签名证书核对：期望值来自本机 `~/.gradle/gradle.properties` 的 `tally.cert.sha256`（不进仓库），
 * 实际值来自 `apksigner verify --print-certs`。比较时忽略大小写、冒号和空白。没配期望值一律不合格，绝不跳过。
 */
object CertCheck {
    private val DIGEST = Regex("""certificate SHA-256 digest:\s*([0-9a-fA-F]+)""")

    fun normalise(fingerprint: String): String = fingerprint.filterNot { it == ':' || it.isWhitespace() }.lowercase()

    fun compare(expected: String?, actual: String): CertResult = when {
        expected.isNullOrBlank() -> CertResult.Failed(
            "发布证书指纹未配置：请在本机 ~/.gradle/gradle.properties 里设置 tally.cert.sha256（实际证书 SHA-256 = $actual）",
        )
        normalise(expected) == normalise(actual) -> CertResult.Match
        else -> CertResult.Failed("签名证书不符：期望 SHA-256 = $expected，实际 = $actual")
    }

    /** apksigner 输出里各签名方案报告的证书 SHA-256，去重、小写。 */
    fun parseApksigner(output: String): List<String> =
        DIGEST.findAll(output).map { it.groupValues[1].lowercase() }.distinct().toList()
}
