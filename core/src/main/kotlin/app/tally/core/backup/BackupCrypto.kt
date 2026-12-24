package app.tally.core.backup

import app.tally.core.lock.PinHasher
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** 解密的结果。 */
sealed interface BackupDecrypt {
    data class Ok(val text: String) : BackupDecrypt

    /** 认证没通过：密码不对，或者密文被改过。两者密码学上分不开，如实说“不对或损坏”。 */
    data object WrongPasswordOrDamaged : BackupDecrypt

    /** 加密头缺字段、格式不对、迭代次数离谱。 */
    data object Damaged : BackupDecrypt

    /** 不是加密文件。 */
    data object NotEncrypted : BackupDecrypt
    data class NewerVersion(val version: Int) : BackupDecrypt
}

/**
 * 备份文件加密（PRD F17）。外层是一个 JSON 头，里面放：盐、IV、迭代次数、密文（都是标准 Base64）。
 * 密钥 = PBKDF2-HMAC-SHA256(密码, 盐, 迭代次数)，32 字节；加密用 AES-256-GCM，头部（魔数、版本、迭代次数）作为附加认证数据，
 * 所以改头部或改密文都会解不开。不存密码，不存密钥。解密从不抛异常。
 */
object BackupCrypto {
    const val MAGIC = "TALLY-BACKUP-ENCRYPTED"
    const val ENC_VERSION = 1
    const val DEFAULT_ITERATIONS = 600_000
    /** 头里的迭代次数超过这个值视为损坏，避免被改坏的值让手机卡很久。 */
    const val MAX_ITERATIONS = 2_000_000
    const val MIN_PASSWORD_LENGTH = 6
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val TAG_BYTES = 16

    private val json = Json { prettyPrint = false }
    private val b64e = Base64.getEncoder()
    private val b64d = Base64.getDecoder()
    private val random by lazy { SecureRandom() }

    /** 设的密码不合规时返回要告诉用户的话；合规返回 null。 */
    fun passwordProblem(password: String, confirm: String): String? = when {
        password.length < MIN_PASSWORD_LENGTH -> "密码至少 $MIN_PASSWORD_LENGTH 位"
        password != confirm -> "两次输入的密码不一致"
        else -> null
    }

    fun encrypt(text: String, password: String, iterations: Int = DEFAULT_ITERATIONS): String {
        require(iterations in 1..MAX_ITERATIONS) { "iterations out of range: $iterations" }
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = cipher(Cipher.ENCRYPT_MODE, key(password, salt, iterations), iv, aad(ENC_VERSION, iterations))
        val sealed = cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        return JsonObject(
            mapOf(
                "magic" to JsonPrimitive(MAGIC),
                "encVersion" to JsonPrimitive(ENC_VERSION),
                "kdf" to JsonPrimitive("pbkdf2-sha256"),
                "cipher" to JsonPrimitive("aes-256-gcm"),
                "iterations" to JsonPrimitive(iterations),
                "salt" to JsonPrimitive(b64e.encodeToString(salt)),
                "iv" to JsonPrimitive(b64e.encodeToString(iv)),
                "ciphertext" to JsonPrimitive(b64e.encodeToString(sealed)),
            ),
        ).toString()
    }

    /** 是不是加密文件（只看魔数，不解密）。 */
    fun isEncrypted(text: String): Boolean = header(text) != null

    fun decrypt(text: String, password: String): BackupDecrypt {
        val h = header(text) ?: return BackupDecrypt.NotEncrypted
        val version = (h["encVersion"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return BackupDecrypt.Damaged
        if (version > ENC_VERSION) return BackupDecrypt.NewerVersion(version)
        if (version != ENC_VERSION) return BackupDecrypt.Damaged
        val iterations = (h["iterations"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?.takeIf { it in 1..MAX_ITERATIONS } ?: return BackupDecrypt.Damaged
        val salt = bytes(h["salt"])?.takeIf { it.isNotEmpty() } ?: return BackupDecrypt.Damaged
        val iv = bytes(h["iv"])?.takeIf { it.size == IV_BYTES } ?: return BackupDecrypt.Damaged
        val sealed = bytes(h["ciphertext"])?.takeIf { it.size >= TAG_BYTES } ?: return BackupDecrypt.Damaged
        return try {
            val plain = cipher(Cipher.DECRYPT_MODE, key(password, salt, iterations), iv, aad(version, iterations)).doFinal(sealed)
            BackupDecrypt.Ok(String(plain, Charsets.UTF_8))
        } catch (e: GeneralSecurityException) {
            BackupDecrypt.WrongPasswordOrDamaged
        }
    }

    private fun header(text: String): JsonObject? {
        // 加密文件头很短，先用开头判断，避免把很大的明文备份整个当 JSON 解析一遍
        if (!text.trimStart().startsWith("{") || !text.contains(MAGIC)) return null
        val o = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return null
        return o.takeIf { (it["magic"] as? JsonPrimitive)?.contentOrNull == MAGIC && (it["magic"] as JsonPrimitive).isString }
    }

    private fun bytes(e: Any?): ByteArray? {
        val s = (e as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        return try {
            b64d.decode(s)
        } catch (ex: IllegalArgumentException) {
            null
        }
    }

    private fun key(password: String, salt: ByteArray, iterations: Int) =
        SecretKeySpec(PinHasher.derive(password, salt, iterations, 32), "AES")

    private fun aad(version: Int, iterations: Int) = "$MAGIC|$version|$iterations".toByteArray(Charsets.UTF_8)

    private fun cipher(mode: Int, key: SecretKeySpec, iv: ByteArray, aad: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(TAG_BITS, iv))
            updateAAD(aad)
        }
}
