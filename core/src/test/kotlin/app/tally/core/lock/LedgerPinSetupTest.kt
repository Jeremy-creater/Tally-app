package app.tally.core.lock

import app.tally.core.lock.LedgerPinSetupResult.AppLockOff
import app.tally.core.lock.LedgerPinSetupResult.Invalid
import app.tally.core.lock.LedgerPinSetupResult.Mismatch
import app.tally.core.lock.LedgerPinSetupResult.Ok
import app.tally.core.lock.LedgerPinSetupResult.SameAsAppPin
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 设投资账本密码时的检查。
 * Law：Ok 当且仅当 appLockOn && PinPolicy.isValid(pin) && confirm == pin && !matchesAppPin；
 * 否则按固定顺序返回第一个不满足的：AppLockOff → Invalid → Mismatch → SameAsAppPin。
 */
class LedgerPinSetupTest {

    private fun v(pin: String, confirm: String = pin, matches: Boolean = false, on: Boolean = true) =
        LedgerPinSetup.validate(pin, confirm, matchesAppPin = matches, appLockOn = on)

    @Test
    fun `V-01 valid matching PIN with the app lock on`() {
        assertEquals(Ok, v("246810", "246810", matches = false, on = true))
    }

    @Test
    fun `V-02 length and digit-range edges`() {
        val table = listOf("24681" to Invalid, "2468101" to Invalid, "" to Invalid, "000000" to Ok, "999999" to Ok)
        for ((pin, expected) in table) assertEquals("pin='$pin'", expected, v(pin))
    }

    @Test
    fun `V-03 non-ASCII and non-digit characters are Invalid`() {
        val pins = listOf("１２３４５６", "١٢٣٤٥٦", "12345a", "12 456", "+12345", "12345\n")
        for (pin in pins) assertEquals("pin='$pin'", Invalid, v(pin))
    }

    @Test
    fun `V-04 confirmation mismatch including an invalid confirmation`() {
        val confirms = listOf("246811", "", "24681", "２４６８１０")
        for (c in confirms) assertEquals("confirm='$c'", Mismatch, v("246810", c))
    }

    @Test
    fun `V-05 same as the app PIN`() {
        assertEquals(SameAsAppPin, v("123456", "123456", matches = true, on = true))
    }

    @Test
    fun `V-06 precedence when several checks fail`() {
        assertEquals(AppLockOff, v("12", "99", matches = true, on = false))
        assertEquals(Invalid, v("12", "99", matches = true, on = true))
        assertEquals(Mismatch, v("246810", "000000", matches = true, on = true))
    }

    private val sixDigits = Arb.list(Arb.int(0..9), 6..6).map { it.joinToString("") }
    private val pinArb = Arb.choice(sixDigits, Arb.string(0..8))
    private val input = pinArb.flatMap { pin ->
        Arb.bind(Arb.choice(Arb.constant(pin), Arb.string(0..8)), Arb.boolean(), Arb.boolean()) { c, m, on ->
            Input(pin, c, m, on)
        }
    }

    private data class Input(val pin: String, val confirm: String, val matches: Boolean, val on: Boolean)

    private fun expected(i: Input) = when {
        !i.on -> AppLockOff
        !PinPolicy.isValid(i.pin) -> Invalid
        i.confirm != i.pin -> Mismatch
        i.matches -> SameAsAppPin
        else -> Ok
    }

    @Test
    fun `V-07 property - Ok exactly when all four conditions hold, otherwise the first failing check`(): Unit = runBlocking {
        checkAll(PropTestConfig(seed = 20261222, iterations = 1000), input) { i ->
            assertEquals("$i", expected(i), v(i.pin, i.confirm, i.matches, i.on))
            // 变形关系：锁关着时永远 AppLockOff。
            assertEquals("$i off", AppLockOff, v(i.pin, i.confirm, i.matches, on = false))
            // 变形关系：合法且一致的密码、锁开着时，翻转 matches 正好在 Ok 和 SameAsAppPin 之间切换。
            if (PinPolicy.isValid(i.pin)) {
                assertEquals("$i matches=false", Ok, v(i.pin, i.pin, matches = false, on = true))
                assertEquals("$i matches=true", SameAsAppPin, v(i.pin, i.pin, matches = true, on = true))
            }
        }
    }
}
