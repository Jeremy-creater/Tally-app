package app.tally.core.lock

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * 应用锁密码的存储形式：`pbkdf2-sha256$迭代次数$盐$哈希`（盐、哈希为标准 Base64），不存明文。
 * 盐 16 字节，由 [saltSource] 提供（正式用 SecureRandom，测试可固定）；哈希 32 字节。
 * 校验时用存储串里记的迭代次数和盐重新计算，逐字节等时比较；格式不对的存储串一律返回 false，不抛异常。
 */
class PinHasher(
    private val iterations: Int,
    private val saltSource: () -> ByteArray = ::randomSalt,
) {
    init {
        require(iterations in 1..MAX_ITERATIONS) { "iterations out of range: $iterations" }
    }

    fun hash(pin: String): String {
        val salt = saltSource()
        require(salt.size == SALT_BYTES) { "salt must be $SALT_BYTES bytes" }
        val key = derive(pin, salt, iterations, KEY_BYTES)
        return listOf(SCHEME, iterations.toString(), b64e.encodeToString(salt), b64e.encodeToString(key)).joinToString("$")
    }

    fun verify(pin: String, stored: String): Boolean {
        val p = parse(stored) ?: return false
        val actual = derive(pin, p.salt, p.iterations, KEY_BYTES)
        return MessageDigest.isEqual(actual, p.key)
    }

    private class Parsed(val iterations: Int, val salt: ByteArray, val key: ByteArray)

    companion object {
        const val SCHEME = "pbkdf2-sha256"
        const val SALT_BYTES = 16
        const val KEY_BYTES = 32
        /** 正式使用的迭代次数（≥ 100_000）。 */
        const val DEFAULT_ITERATIONS = 120_000
        /** 存储串里的迭代次数超过这个值视为损坏，避免被改坏的值让解锁卡住很久。 */
        const val MAX_ITERATIONS = 1_000_000

        private val b64e = Base64.getEncoder()
        private val b64d = Base64.getDecoder()
        private val random by lazy { SecureRandom() }

        fun randomSalt(): ByteArray = ByteArray(SALT_BYTES).also { random.nextBytes(it) }

        fun default(): PinHasher = PinHasher(DEFAULT_ITERATIONS)

        /** PBKDF2-HMAC-SHA256 原始输出。 */
        fun derive(password: String, salt: ByteArray, iterations: Int, keyBytes: Int): ByteArray {
            val spec = PBEKeySpec(password.toCharArray(), salt, iterations, keyBytes * 8)
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }

        /** 是不是一个能用来校验的存储串（格式、迭代次数范围、盐非空、哈希 32 字节）。 */
        fun isWellFormed(stored: String): Boolean = parse(stored) != null

        private fun parse(stored: String): Parsed? {
            val f = stored.split('$')
            if (f.size != 4 || f[0] != SCHEME) return null
            val iter = f[1].toIntOrNull()?.takeIf { it in 1..MAX_ITERATIONS } ?: return null
            val salt = decode(f[2])?.takeIf { it.isNotEmpty() } ?: return null
            val key = decode(f[3])?.takeIf { it.size == KEY_BYTES } ?: return null
            return Parsed(iter, salt, key)
        }

        private fun decode(s: String): ByteArray? = try {
            b64d.decode(s)
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
