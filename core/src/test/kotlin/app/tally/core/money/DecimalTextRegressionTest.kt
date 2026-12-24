package app.tally.core.money

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * M7-1.14 / M7-1.15: the WI-1 change to DecimalText must not move any existing amount or rate output,
 * and parse must never throw at scales 0..8.
 */
class DecimalTextRegressionTest {

    /** Verbatim copy of DecimalText.parse as it was before M7 WI-1 (commit 76d8ac7). Do not edit. */
    private object LegacyDecimalText {
        private val SHAPE = Regex("""^(\d*)(?:\.(\d*))?$""")

        private fun normalize(text: String): String = buildString(text.length) {
            for (ch in text) {
                append(
                    when (ch) {
                        in '０'..'９' -> '0' + (ch - '０')
                        '．' -> '.'
                        else -> ch
                    },
                )
            }
        }

        fun parse(text: String, scale: Int, cap: Long): Scaled {
            val s = normalize(text).trim()
            if (s.isEmpty()) return Scaled.Empty
            val negative = s.startsWith('-')
            val body = if (negative) s.substring(1) else s
            val m = SHAPE.matchEntire(body) ?: return Scaled.NotANumber
            val intPart = m.groupValues[1]
            val fracPart = m.groupValues[2]
            if (intPart.isEmpty() && fracPart.isEmpty()) return Scaled.NotANumber
            if (fracPart.length > scale) return Scaled.TooManyDecimals
            if (negative) return Scaled.NotPositive

            val intDigits = intPart.trimStart('0')
            // cap ≤ 10^12, so more than 12 integer digits is over any cap and would risk overflow
            if (intDigits.length > 12) return Scaled.OverCap
            var unit = 1L
            repeat(scale) { unit *= 10 }
            val whole = if (intDigits.isEmpty()) 0L else intDigits.toLong()
            val frac = fracPart.padEnd(scale, '0').ifEmpty { "0" }.toLong()
            val value = Math.addExact(Math.multiplyExact(whole, unit), frac)
            return when {
                value == 0L -> Scaled.NotPositive
                value > cap -> Scaled.OverCap
                else -> Scaled.Value(value)
            }
        }
    }

    private fun toAmount(s: Scaled): MoneyResult<AmountError> = when (s) {
        is Scaled.Value -> MoneyResult.Ok(s.scaled)
        Scaled.Empty -> MoneyResult.Err(AmountError.Empty)
        Scaled.NotPositive -> MoneyResult.Err(AmountError.NotPositive)
        Scaled.TooManyDecimals -> MoneyResult.Err(AmountError.TooManyDecimals)
        Scaled.NotANumber -> MoneyResult.Err(AmountError.NotANumber)
        Scaled.OverCap -> MoneyResult.Err(AmountError.OverCap)
    }

    private fun toRate(s: Scaled): MoneyResult<RateError> = when (s) {
        is Scaled.Value -> MoneyResult.Ok(s.scaled)
        Scaled.Empty -> MoneyResult.Err(RateError.Empty)
        Scaled.NotPositive -> MoneyResult.Err(RateError.NotPositive)
        Scaled.TooManyDecimals -> MoneyResult.Err(RateError.TooManyDecimals)
        Scaled.NotANumber -> MoneyResult.Err(RateError.NotANumber)
        Scaled.OverCap -> MoneyResult.Err(RateError.OverCap)
    }

    private fun cps(chars: String) = chars.map { Codepoint(it.code) }

    /** Random strings over the alphabet `0123456789.-０９．  ,e` (ASCII space and ideographic space). */
    private val randomText = Arb.string(0..24, Arb.element(cps("0123456789.-０９． 　,e")))

    /** Structured numbers: optional sign, 0..20 integer digits, optional point, 0..8 fraction digits. */
    private val structured = Arb.bind(
        Arb.boolean(),
        Arb.string(0..20, Arb.element(cps("0123456789"))),
        Arb.boolean(),
        Arb.string(0..8, Arb.element(cps("0123456789"))),
    ) { neg, int, dot, frac -> (if (neg) "-" else "") + int + (if (dot) "." else "") + (if (dot) frac else "") }

    private val generators = listOf("random" to randomText, "structured" to structured)

    @Test
    fun `M7-1_14 existing AmountParser and RateParser outputs are unchanged on a generated corpus`(): Unit = runBlocking {
        for ((name, gen) in generators) {
            checkAll(PropTestConfig(iterations = 2000), gen) { s ->
                assertEquals("$name amount \"$s\"", toAmount(LegacyDecimalText.parse(s, 2, 1_000_000_000)), AmountParser.parseYuanToCents(s))
                assertEquals("$name rate \"$s\"", toRate(LegacyDecimalText.parse(s, 6, 1_000_000_000)), RateParser.parseRate(s))
            }
        }
    }

    @Test
    fun `M7-1_15 parse never throws at any scale 0 to 8`(): Unit = runBlocking {
        val caps = listOf(1L, 1_000_000_000L, 100_000_000_000_000L, 100_000_000_000_000_000L)
        for ((name, gen) in generators) {
            checkAll(PropTestConfig(iterations = 2000), gen, Arb.int(0..8), Arb.element(caps)) { s, scale, cap ->
                val r = try {
                    DecimalText.parse(s, scale, cap)
                } catch (e: Exception) {
                    fail("$name \"$s\" scale=$scale cap=$cap threw $e")
                    return@checkAll
                }
                if (r is Scaled.Value) {
                    assertTrue("$name \"$s\" scale=$scale cap=$cap gave ${r.scaled}", r.scaled in 1..cap)
                }
            }
        }
    }

    @Test
    fun `M7-1_15 the scale-8 overflow inputs return OverCap`() {
        for (s in listOf("999999999999", "92233720368.54775808", "9".repeat(40))) {
            val r = runCatching { DecimalText.parse(s, 8, 100_000_000_000_000_000L) }.getOrNull()
            assertEquals("\"$s\"", Scaled.OverCap, r)
        }
    }
}
