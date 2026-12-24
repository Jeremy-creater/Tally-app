package app.tally.core.money

import app.tally.core.money.KeypadAction.Backspace
import app.tally.core.money.KeypadAction.Digit
import app.tally.core.money.KeypadAction.Dot
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmountKeypadTest {

    private fun press(start: String, vararg actions: KeypadAction): String =
        actions.fold(start) { s, a -> AmountKeypad.reduce(s, a) }

    private val shape = Regex("""^((0|[1-9]\d*)(\.\d{0,2})?)?$""")
    private val typing: List<KeypadAction> = (0..9).map { Digit(it) } + Dot
    private val anyAction = Arb.element(typing + Backspace)

    private fun reachable(actions: List<KeypadAction>): List<String> =
        actions.runningFold("") { s, a -> AmountKeypad.reduce(s, a) }

    // W2-22
    @Test
    fun `typing rules`() {
        assertEquals("12.3", press("", Digit(1), Digit(2), Dot, Digit(3)))
        assertEquals("12.34", press("12.34", Digit(5)))
        assertEquals("12.3", press("12.3", Dot))
        assertEquals("0.", press("", Dot))
        assertEquals("0", press("0.", Backspace))
        assertEquals("5", press("0", Digit(5)))
        assertEquals("0", press("0", Digit(0)))
        assertEquals("", press("", Backspace))
    }

    // W2-23
    @Test
    fun `cap is checked on value, not digit count`() {
        assertEquals("10000000", press("10000000", Digit(0)))
        assertEquals("10000000.0", press("10000000.", Digit(0)))
        assertEquals("10000000.0", press("10000000.", Digit(0), Digit(1)))
        assertEquals("9999999", press("9999999", Digit(9)))
        assertEquals("9999999.99", press("9999999", Dot, Digit(9), Digit(9)))
    }

    // W2-24
    @Test
    fun `no key sequence reaches an invalid text`(): Unit = runBlocking {
        checkAll(Arb.list(anyAction, 0..40)) { actions ->
            for (s in reachable(actions)) {
                assertTrue("\"$s\" after $actions", shape.matches(s))
                val trimmed = s.trimEnd('.')
                if (trimmed.isEmpty()) continue
                when (val parsed = AmountParser.parseYuanToCents(trimmed)) {
                    is MoneyResult.Ok -> assertTrue("\"$s\" over cap", parsed.value <= AmountParser.MAX_CENTS)
                    is MoneyResult.Err -> assertEquals("\"$s\"", AmountError.NotPositive, parsed.error)
                }
            }
        }
    }

    // M8b 13-1：清空把任何文字变成空（不是 "0"）
    @Test
    fun `clear empties any text`() {
        for (t in listOf("", "0", "0.", "12.30", "10000000", "9999999.99")) {
            assertEquals("清空 \"$t\"", "", press(t, KeypadAction.Clear))
        }
    }

    // M8b 13-2：清空之前按过什么，都影响不到之后
    @Test
    fun `nothing typed before clear affects what follows`(): Unit = runBlocking {
        val keys = Arb.list(Arb.element(typing + Backspace + KeypadAction.Clear), 0..40)
        checkAll(keys, keys) { a, b ->
            assertEquals(
                "$a + Clear + $b",
                press("", *b.toTypedArray()),
                press("", *(a + KeypadAction.Clear + b).toTypedArray()),
            )
        }
    }

    // W2-25 — exceptions to the undo law: ""+Dot → "0." (Backspace gives "0", see W2-22),
    // and "0"+nonzero digit, which replaces the lone zero ("0"+5 → "5", W2-22) so
    // Backspace gives "" — asserted explicitly below rather than skipped.
    @Test
    fun `backspace undoes every accepted key`(): Unit = runBlocking {
        checkAll(Arb.list(anyAction, 0..40)) { actions ->
            for (s in reachable(actions).toSet()) {
                for (a in typing) {
                    val next = AmountKeypad.reduce(s, a)
                    if (next == s) continue
                    val back = AmountKeypad.reduce(next, Backspace)
                    when {
                        s == "" && a == Dot -> assertEquals("0", back)
                        s == "0" && a is Digit && a.digit != 0 -> assertEquals("", back)
                        else -> assertEquals("\"$s\" + $a", s, back)
                    }
                }
            }
        }
    }
}
