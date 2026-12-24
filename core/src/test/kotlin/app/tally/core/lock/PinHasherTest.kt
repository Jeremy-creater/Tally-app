package app.tally.core.lock

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.byte
import io.kotest.property.arbitrary.byteArray
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用锁密码的存储形式：`pbkdf2-sha256$迭代次数$盐(Base64)$哈希(Base64)`，不存明文。
 * Law：verify(p, hash(p, s)) 为真，q ≠ p 时 verify(q, hash(p, s)) 为假；存储串由 (密码, 盐, 迭代次数) 决定，
 * 改任何一个结果都变；格式不对的存储串一律 false，不抛异常。
 *
 * 已知答案（KAT）由独立的 Python hashlib 算出后抄进来，不用被测代码计算。
 */
class PinHasherTest {
    private val salt0to15 = ByteArray(16) { it.toByte() }
    private val fixed = PinHasher(iterations = 1000, saltSource = { salt0to15.copyOf() })

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun fields(stored: String) = stored.split('$')
    private val b64 = Base64.getDecoder()
    private val b64e = Base64.getEncoder()

    @Test
    fun `W11-03 PBKDF2-HMAC-SHA256 known answer (RFC 7914 section 11)`() {
        val out = PinHasher.derive("passwd", "salt".toByteArray(), iterations = 1, keyBytes = 32)
        assertEquals("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc", hex(out))
    }

    @Test
    fun `W11-04 stored format carries scheme, iterations, salt and a 32-byte hash, never the PIN`() {
        val s = fixed.hash("123456")
        assertTrue(s, Regex("^pbkdf2-sha256\\$1000\\$[A-Za-z0-9+/]+=*\\$[A-Za-z0-9+/]+=*$").matches(s))
        val f = fields(s)
        assertArrayEquals(salt0to15, b64.decode(f[2]))
        assertEquals(32, b64.decode(f[3]).size)
        assertFalse(s.contains("123456"))
    }

    @Test
    fun `W11-04b hash field equals the independent known answer, and tampering iterations or salt fails verify`() {
        val s = fixed.hash("123456")
        val f = fields(s)
        assertEquals("6e3849111be8d3070634220666e93c55dbfd75e923f34d35716805464c0a7eaf", hex(b64.decode(f[3])))
        assertTrue(fixed.verify("123456", s))

        val tamperedIter = listOf(f[0], "1001", f[2], f[3]).joinToString("$")
        assertFalse(fixed.verify("123456", tamperedIter))

        val salt = b64.decode(f[2]).also { it[0] = 0x01 }
        val tamperedSalt = listOf(f[0], f[1], b64e.encodeToString(salt), f[3]).joinToString("$")
        assertFalse(fixed.verify("123456", tamperedSalt))
    }

    private val pinArb = Arb.string(6..6, Arb.element("0123456789".map { Codepoint(it.code) }))
    private val saltArb = Arb.byteArray(Arb.constant(16), Arb.byte())

    @Test
    fun `W11-05 property - right PIN verifies, any other PIN does not, salt changes the stored string`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 25), pinArb, pinArb, saltArb, saltArb) { p, q, s, t ->
            val h = PinHasher(1000, saltSource = { s.copyOf() })
            val stored = h.hash(p)
            assertTrue(h.verify(p, stored))
            if (q != p) assertFalse("q=$q p=$p", h.verify(q, stored))
            // 同样的输入得到同样的存储串（是函数）；换盐则不同
            assertEquals(stored, PinHasher(1000, saltSource = { s.copyOf() }).hash(p))
            if (!s.contentEquals(t)) assertNotEquals(stored, PinHasher(1000, saltSource = { t.copyOf() }).hash(p))
            // 换迭代次数则不同
            assertNotEquals(stored, PinHasher(1001, saltSource = { s.copyOf() }).hash(p))
        }
    }

    @Test
    fun `W11-06 real SecureRandom salt - two hashes of the same PIN differ and both verify`() {
        val h = PinHasher(iterations = 1000)
        val a = h.hash("123456")
        val b = h.hash("123456")
        assertNotEquals(a, b)
        assertNotEquals(fields(a)[2], fields(b)[2])
        assertEquals(16, b64.decode(fields(a)[2]).size)
        assertTrue(h.verify("123456", a))
        assertTrue(h.verify("123456", b))
    }

    @Test
    fun `W11-07 malformed stored strings verify false without throwing`() {
        val valid = fixed.hash("123456")
        val f = fields(valid)
        val short = b64e.encodeToString(b64.decode(f[3]).copyOf(31))
        val cases = listOf(
            "",
            "pbkdf2-sha256",
            "pbkdf2-sha256\$abc\$AA==\$AA==",
            "md5\$1000\$AA==\$AA==",
            "pbkdf2-sha256\$0\$AA==\$AA==",
            "pbkdf2-sha256\$1000\$!!!\$AA==",
            "pbkdf2-sha256\$1000\$AA==\$AA==\$AA==",
            listOf(f[0], f[1], f[2], short).joinToString("$"),
            // 追加：负数、超大迭代次数（防止被改坏的存储串卡死界面）、空盐
            "pbkdf2-sha256\$-1\$AA==\$AA==",
            listOf(f[0], "2147483647", f[2], f[3]).joinToString("$"),
            listOf(f[0], f[1], "", f[3]).joinToString("$"),
        )
        for (x in cases) {
            assertFalse("<$x>", fixed.verify("123456", x))
        }
    }

    @Test
    fun `W11-08 production hasher uses at least 100_000 iterations`() {
        val s = PinHasher.default().hash("123456")
        assertTrue(s, fields(s)[1].toInt() >= 100_000)
        assertTrue(PinHasher.default().verify("123456", s))
    }

    @Test
    fun `hasher rejects iteration counts outside 1 to 1_000_000 and salts that are not 16 bytes`() {
        for (bad in listOf(0, -1, PinHasher.MAX_ITERATIONS + 1)) {
            val e = runCatching { PinHasher(bad) }.exceptionOrNull()
            assertTrue("iterations=$bad", e is IllegalArgumentException)
        }
        assertEquals(1, fields(PinHasher(1, { salt0to15.copyOf() }).hash("123456"))[1].toInt())
        assertTrue(PinHasher(PinHasher.MAX_ITERATIONS) is PinHasher)
        for (size in listOf(0, 15, 17)) {
            val h = PinHasher(1000, { ByteArray(size) })
            val e = runCatching { h.hash("123456") }.exceptionOrNull()
            assertTrue("salt size=$size", e is IllegalArgumentException)
        }
    }
}
