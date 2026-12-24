package app.tally.core.money

import app.tally.core.money.AmountFormatter.formatCents
import app.tally.core.money.AmountFormatter.formatGrouped
import app.tally.core.money.AmountFormatter.formatWholeYuan
import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs

/** F3-14：显示用的千分位金额，和报表柱子上的整元数字。 */
class GroupedAmountTest {
    private fun check(vararg cases: Pair<Long, String>) {
        for ((cents, text) in cases) assertEquals("formatGrouped($cents)", text, formatGrouped(cents))
    }

    // M1-01
    @Test
    fun `grouping starts at four integer digits and keeps the sign`() = check(
        0L to "0.00",
        5L to "0.05",
        -1L to "-0.01",
        99_999L to "999.99",
        100_000L to "1,000.00",
        -99_999L to "-999.99",
        -100_000L to "-1,000.00",
    )

    // M1-02
    @Test
    fun `every group of three gets its own comma`() = check(
        231_640L to "2,316.40",
        -123_456L to "-1,234.56",
        100_000_000L to "1,000,000.00",
        1_000_000_000L to "10,000,000.00",
        12_345_678_901L to "123,456,789.01",
    )

    // M1-03
    @Test
    fun `the whole Long range formats without overflow`() = check(
        Long.MAX_VALUE to "92,233,720,368,547,758.07",
        Long.MIN_VALUE to "-92,233,720,368,547,758.08",
    )

    // M1-04
    @Test
    fun `the system locale does not change the separators`() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("2,316.40", formatGrouped(231_640))
            assertEquals("2,316", formatWholeYuan(231_640))
        } finally {
            Locale.setDefault(old)
        }
    }

    private val shape = Regex("""-?\d{1,3}(,\d{3})*\.\d{2}""")

    private fun lawHolds(cents: Long) {
        val out = formatGrouped(cents)
        assertEquals(formatCents(cents), out.replace(",", ""))
        assertTrue("bad grouping for $cents: $out", shape.matches(out))
    }

    // M1-05
    @Test
    fun `removing the commas gives formatCents and groups are three digits`(): Unit = runBlocking {
        checkAll(1000, Arb.long()) { lawHolds(it) }
        checkAll(1000, Arb.long(-2_000_000L..2_000_000L)) { lawHolds(it) }
    }

    // M1-06
    @Test
    fun `whole yuan rounds half up and then groups`() {
        val cases = listOf(
            0L to "0", 49L to "0", 50L to "1", 100L to "1", 99_949L to "999", 99_950L to "1,000",
            231_640L to "2,316", 231_650L to "2,317", 514_049L to "5,140",
        )
        for ((cents, text) in cases) assertEquals("formatWholeYuan($cents)", text, formatWholeYuan(cents))
    }

    @Test
    fun `whole yuan of negative amounts mirrors the positive ones`() {
        val cases = listOf(
            -49L to "0", -50L to "-1", -99_950L to "-1,000",
            Long.MAX_VALUE to "92,233,720,368,547,758", Long.MIN_VALUE to "-92,233,720,368,547,758",
        )
        for ((cents, text) in cases) assertEquals("formatWholeYuan($cents)", text, formatWholeYuan(cents))
    }

    // M1-07
    @Test
    fun `whole yuan stays within half a yuan and never goes down as the amount goes up`(): Unit = runBlocking {
        val range = 0L..1_000_000_000_000_000L
        checkAll(1000, Arb.long(range), Arb.long(range)) { x, y ->
            val a = minOf(x, y)
            val b = maxOf(x, y)
            val la = formatWholeYuan(a)
            val ya = la.replace(",", "").toLong()
            val yb = formatWholeYuan(b).replace(",", "").toLong()
            assertTrue("$a -> $la", abs(ya * 100 - a) <= 50)
            assertTrue("$a -> $ya but $b -> $yb", ya <= yb)
            assertTrue("bad grouping for $a: $la", Regex("""\d{1,3}(,\d{3})*""").matches(la))
        }
    }
}
