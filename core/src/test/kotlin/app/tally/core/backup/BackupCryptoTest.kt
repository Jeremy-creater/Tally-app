package app.tally.core.backup

import app.tally.core.backup.AppBackupSamples.golden
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 备份文件加密（PRD F17）：AES-256-GCM，密钥由密码经 PBKDF2 算出。测试里迭代次数调小，只为跑得快。 */
class BackupCryptoTest {
    private val fast = 1_000
    private fun enc(text: String, pw: String) = BackupCrypto.encrypt(text, pw, fast)
    private fun tree(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun `加密后再用同一个密码解开，内容一字不差`() {
        val text = "{\"a\":\"账目 ¥123.45 😀\"}"
        assertEquals(BackupDecrypt.Ok(text), BackupCrypto.decrypt(enc(text, "密码abc123"), "密码abc123"))
    }

    @Test fun `密文里看不到原文`() {
        val text = "星星便利店 98.76 机密"
        val out = enc(text, "pw-123456")
        for (s in listOf("星星便利店", "98.76", "机密")) assertFalse(s, out.contains(s))
    }

    @Test fun `密码不对解不开`() {
        assertEquals(BackupDecrypt.WrongPasswordOrDamaged, BackupCrypto.decrypt(enc("x", "right-pw"), "wrong-pw"))
        assertEquals(BackupDecrypt.WrongPasswordOrDamaged, BackupCrypto.decrypt(enc("x", "right-pw"), ""))
    }

    @Test fun `密文被改一个字节就解不开`() {
        val o = tree(enc("{\"k\":1}", "pw-123456"))
        val ct = (o["ciphertext"] as JsonPrimitive).content
        val flipped = (if (ct[0] == 'A') 'B' else 'A') + ct.substring(1)
        val bad = JsonObject(o + ("ciphertext" to JsonPrimitive(flipped))).toString()
        assertEquals(BackupDecrypt.WrongPasswordOrDamaged, BackupCrypto.decrypt(bad, "pw-123456"))
    }

    @Test fun `头部的迭代次数被改了也解不开`() {
        val o = tree(enc("x", "pw-123456"))
        val bad = JsonObject(o + ("iterations" to JsonPrimitive(fast + 1))).toString()
        assertEquals(BackupDecrypt.WrongPasswordOrDamaged, BackupCrypto.decrypt(bad, "pw-123456"))
    }

    @Test fun `同样的内容同样的密码每次加密结果都不同`() {
        assertNotEquals(enc("x", "pw-123456"), enc("x", "pw-123456"))
    }

    @Test fun `认得出加密文件，认不出普通备份和乱文件`() {
        assertTrue(BackupCrypto.isEncrypted(enc("x", "pw-123456")))
        assertFalse(BackupCrypto.isEncrypted(AppBackupSamples.goldenText()))
        assertFalse(BackupCrypto.isEncrypted("not json"))
        assertFalse(BackupCrypto.isEncrypted("[]"))
    }

    @Test fun `不是加密文件时说不是`() {
        assertEquals(BackupDecrypt.NotEncrypted, BackupCrypto.decrypt(AppBackupSamples.goldenText(), "pw-123456"))
    }

    @Test fun `头部缺字段、格式不对、迭代次数离谱都说损坏，不抛异常`() {
        val good = tree(enc("x", "pw-123456"))
        for (key in listOf("salt", "iv", "ciphertext", "iterations", "encVersion")) {
            assertEquals(key, BackupDecrypt.Damaged, BackupCrypto.decrypt(JsonObject(good - key).toString(), "pw-123456"))
        }
        assertEquals(BackupDecrypt.Damaged, BackupCrypto.decrypt(JsonObject(good + ("salt" to JsonPrimitive("***"))).toString(), "pw-123456"))
        assertEquals(BackupDecrypt.Damaged, BackupCrypto.decrypt(JsonObject(good + ("iv" to JsonPrimitive("AAAA"))).toString(), "pw-123456"))
        assertEquals(BackupDecrypt.Damaged, BackupCrypto.decrypt(JsonObject(good + ("iterations" to JsonPrimitive(0))).toString(), "pw-123456"))
        assertEquals(BackupDecrypt.Damaged, BackupCrypto.decrypt(JsonObject(good + ("iterations" to JsonPrimitive(BackupCrypto.MAX_ITERATIONS + 1))).toString(), "pw-123456"))
        assertEquals(BackupDecrypt.Damaged, BackupCrypto.decrypt(JsonObject(good + ("ciphertext" to JsonPrimitive(""))).toString(), "pw-123456"))
    }

    @Test fun `更新版本的加密格式提示升级`() {
        val good = tree(enc("x", "pw-123456"))
        assertEquals(BackupDecrypt.NewerVersion(2), BackupCrypto.decrypt(JsonObject(good + ("encVersion" to JsonPrimitive(2))).toString(), "pw-123456"))
    }

    @Test fun `正式迭代次数不低于 30 万`() {
        assertTrue(BackupCrypto.DEFAULT_ITERATIONS >= 300_000)
        assertEquals(BackupCrypto.DEFAULT_ITERATIONS, (tree(BackupCrypto.encrypt("x", "pw-123456")))["iterations"].let { (it as JsonPrimitive).content.toInt() })
    }

    @Test fun `任意内容和密码加密再解密都还原`() = runBlocking {
        val rnd = Random(7)
        repeat(30) {
            val text = buildString { repeat(rnd.nextInt(0, 400)) { append(rnd.nextInt(32, 0x2FFF).toChar()) } }
            val pw = buildString { repeat(rnd.nextInt(6, 30)) { append(rnd.nextInt(33, 0x2FFF).toChar()) } }
            assertEquals(BackupDecrypt.Ok(text), BackupCrypto.decrypt(enc(text, pw), pw))
        }
    }

    @Test fun `密码规则：至少 6 位、两次一致`() {
        assertNull(BackupCrypto.passwordProblem("abc123", "abc123"))
        assertTrue(BackupCrypto.passwordProblem("abc12", "abc12")!!.contains("6"))
        assertTrue(BackupCrypto.passwordProblem("abc123", "abc124")!!.contains("一致"))
        assertNull(BackupCrypto.passwordProblem("密码六个字符吧", "密码六个字符吧"))
    }

    // ---- 和整机备份编解码接起来 ----

    @Test fun `整机备份加密写出，输入密码读回，和原来完全一样`() {
        val text = AppBackupCodec.encodeEncrypted(golden, "pw-123456", fast)
        assertEquals(AppBackupDecodeResult.Full(golden), AppBackupCodec.decode(text, "pw-123456"))
    }

    @Test fun `读加密备份没给密码时说要密码，给错了说密码不对`() {
        val text = AppBackupCodec.encodeEncrypted(golden, "pw-123456", fast)
        assertEquals(AppBackupDecodeResult.NeedsPassword, AppBackupCodec.decode(text))
        assertEquals(AppBackupDecodeResult.WrongPassword, AppBackupCodec.decode(text, "nope-nope"))
    }

    @Test fun `明文备份给了密码也照常读`() {
        assertEquals(AppBackupDecodeResult.Full(golden), AppBackupCodec.decode(AppBackupCodec.encode(golden), "whatever"))
    }

    @Test fun `解开后里面不是备份时按里面的结果说，不当成密码不对`() {
        assertEquals(AppBackupDecodeResult.Corrupt, AppBackupCodec.decode(enc("not json", "pw-123456"), "pw-123456"))
        assertEquals(AppBackupDecodeResult.NotTallyBackup, AppBackupCodec.decode(enc("{\"a\":1}", "pw-123456"), "pw-123456"))
    }

    @Test fun `加密头损坏时读备份说损坏`() {
        val good = tree(enc("x", "pw-123456"))
        assertEquals(AppBackupDecodeResult.Corrupt, AppBackupCodec.decode(JsonObject(good - "salt").toString(), "pw-123456"))
    }

    @Test fun `加密文件里套加密文件不递归解开`() {
        val inner = enc(AppBackupSamples.goldenText(), "pw-123456")
        assertEquals(AppBackupDecodeResult.Corrupt, AppBackupCodec.decode(enc(inner, "pw-123456"), "pw-123456"))
    }
}
