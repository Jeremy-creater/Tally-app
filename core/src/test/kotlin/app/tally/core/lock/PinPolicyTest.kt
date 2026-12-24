package app.tally.core.lock

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用锁密码规则：正好 6 位 ASCII 数字（0–9）。全角数字、阿拉伯-印度数字、空格、字母都不算。
 * Law：valid ⇔ 匹配 `^[0-9]{6}$`。
 */
class PinPolicyTest {

    @Test
    fun `W11-01 six ASCII digits are valid, everything else is not`() {
        assertTrue(PinPolicy.isValid("123456"))
        assertTrue(PinPolicy.isValid("000000"))
        for (s in listOf("12345", "1234567", "12345a", "１２３４５６", "٣٣٣٣٣٣", " 123456", "123456 ", "")) {
            assertFalse("<$s> must be invalid", PinPolicy.isValid(s))
        }
    }

    private val ascii = "0123456789".map { Codepoint(it.code) }
    private val unicodeDigits = "０１２３٣٤۵७৮๙".map { Codepoint(it.code) }
    private val letters = "aZ 密码-".map { Codepoint(it.code) }
    private val mixed = Arb.string(0..10, Arb.element(ascii + unicodeDigits + letters))
    private val mostlyAscii = Arb.string(4..8, Arb.element(ascii + ascii + ascii + unicodeDigits))
    private val oracle = Regex("^[0-9]{6}$")

    @Test
    fun `W11-02 property - valid iff exactly six ASCII digits`(): Unit = runBlocking {
        var valid = 0
        checkAll(PropTestConfig(iterations = 2000), Arb.choice(mixed, mostlyAscii)) { s ->
            val expected = oracle.matches(s)
            if (expected) valid++
            assertEquals("<$s>", expected, PinPolicy.isValid(s))
        }
        assertTrue("generator must produce some valid PINs, got $valid", valid > 0)
    }
}
