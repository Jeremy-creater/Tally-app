package app.tally.core.invest.scan

import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestInputError
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F20-23：组合默认值的存储文本和输入解析（D1～D7）。假数据。 */
class ScanDefaultsTest {
    private val codec = ScanDefaultsCodec

    @Test
    fun `D1 defaults are empty`() {
        assertNull(ScanDefaults().feeMinor)
        assertNull(ScanDefaults().time)
    }

    @Test
    fun `D2 typed fee, blank is empty and zero is zero`() {
        val cases = listOf(
            "" to null, "   " to null, "0" to 0L, "0.00" to 0L, "0.2" to 20L, "５" to 500L,
            "100000000000.00" to 10_000_000_000_000L,
        )
        for ((text, expected) in cases) assertEquals(text, FeeInput.Ok(expected), codec.parseFeeInput(text))
    }

    @Test
    fun `D3 typed fee that is refused`() {
        val cases = listOf(
            "-1" to InvestInputError.Negative,
            "-0" to InvestInputError.Negative,
            "0.001" to InvestInputError.TooManyDecimals,
            "abc" to InvestInputError.NotANumber,
            "." to InvestInputError.NotANumber,
            "1,5" to InvestInputError.NotANumber,
            "100000000000.01" to InvestInputError.OverCap,
        )
        for ((text, error) in cases) assertEquals(text, FeeInput.Rejected(error), codec.parseFeeInput(text))
    }

    @Test
    fun `D4 junk stored fee reads as empty`() {
        for (junk in listOf(null, "", "-1", "0.20", "abc", "10000000000001", "99999999999999999999")) {
            assertNull("$junk", codec.decodeFee(junk))
        }
        assertEquals(0L, codec.decodeFee("0"))
        assertEquals(FeeParser.MAX_MINOR, codec.decodeFee("10000000000000"))
    }

    @Test
    fun `D5 junk stored time reads as empty`() {
        for (junk in listOf(null, "", "9:05", "10:10:30", "24:00", "25:61", "1010")) {
            assertNull("$junk", codec.decodeTime(junk))
        }
        assertEquals(LocalTime.of(0, 0), codec.decodeTime("00:00"))
        assertEquals(LocalTime.of(23, 59), codec.decodeTime("23:59"))
    }

    @Test
    fun `D6 encode then decode gives the same value`() = runBlocking<Unit> {
        checkAll(Arb.long(0L..FeeParser.MAX_MINOR), Arb.int(0..1439)) { fee, minute ->
            val time = LocalTime.of(minute / 60, minute % 60)
            assertEquals(fee, codec.decodeFee(codec.encodeFee(fee)))
            assertEquals(time, codec.decodeTime(codec.encodeTime(time)))
            assertEquals(FeeInput.Ok(fee), codec.parseFeeInput(FeeParser.formatPlain(fee)))
        }
    }

    @Test
    fun `D7 decoding any text never throws and stays in range`() = runBlocking<Unit> {
        checkAll(Arb.string(0..24)) { text ->
            codec.decodeFee(text)?.let { assertTrue(text, it in 0..FeeParser.MAX_MINOR) }
            codec.decodeTime(text)?.let { assertEquals(text, 0, it.second) }
        }
    }
}
