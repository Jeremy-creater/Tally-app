package app.tally.core.notify

import java.security.MessageDigest

/**
 * 同一条通知的身份：系统重复送来、编号或送达时间变了、加了 `[N条]` 前缀，都还是同一个；
 * 只看来源应用、标题、去掉前缀的正文和通知自带的时间 `when`。
 */
object NotificationIdentity {
    /** 通知算哪个时间的：自带的 `when`，不大于 0 时用送达时间。 */
    fun effectiveTime(whenMillis: Long, postTime: Long): Long = if (whenMillis > 0) whenMillis else postTime

    /**
     * 返回 SHA-256 摘要（64 位十六进制），不含通知原文。[whenMillis] 不大于 0 时改用 [postTime]。
     * 算法存进了数据库，改了会让处理过的通知重新冒出来。
     */
    fun key(packageName: String, title: String, text: String, whenMillis: Long, postTime: Long): String {
        val at = effectiveTime(whenMillis, postTime).toString()
        val fields = listOf(packageName, title, PaymentRecognizer.stripPrefixes(title, text), at)
        // 每段前面带长度，避免 "ab"+"c" 和 "a"+"bc" 算成一样
        val encoded = fields.joinToString("") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256")
            .digest(encoded.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
