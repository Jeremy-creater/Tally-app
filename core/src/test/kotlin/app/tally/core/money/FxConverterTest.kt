package app.tally.core.money

import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FxConverterTest {

    private fun f(o: Long, r: Long) = FxConverter.toCnyCents(o, r)
    private val domain = 1L..1_000_000_000L

    // W2-13
    @Test
    fun `converts with the stored rate`() {
        assertEquals(7123L, f(1000, 7_123_400))
        assertEquals(7480L, f(1050, 7_123_400))
        assertEquals(7350L, f(1050, 7_000_000))
        assertEquals(1_000_000_000_000L, f(1_000_000_000, 1_000_000_000))
    }

    // W2-14
    @Test
    fun `exact halves round up, near halves go to the nearest`() {
        assertEquals(1L, f(1, 500_000))
        assertEquals(2L, f(3, 500_000))
        assertEquals(3L, f(5, 500_000))
        assertEquals(3L, f(1, 2_500_000))
        assertEquals(0L, f(1, 499_999))
        assertEquals(1L, f(1, 500_001))
    }

    // W2-15
    @Test
    fun `out-of-domain inputs are rejected`() {
        for (bad in listOf(0L, -1L, 1_000_000_001L)) {
            assertThrows("orig=$bad", IllegalArgumentException::class.java) { f(bad, 7_000_000) }
            assertThrows("rate=$bad", IllegalArgumentException::class.java) { f(1000, bad) }
        }
    }

    // W2-16
    @Test
    fun `result is the half-up rounding of the exact product`(): Unit = runBlocking {
        checkAll(Arb.long(domain), Arb.long(domain)) { o, r ->
            val c = f(o, r)
            val d = o * r - c * 1_000_000
            assertTrue("o=$o r=$r c=$c d=$d", d in -500_000 until 500_000)
        }
    }

    // W2-17
    @Test
    fun `rate one is the identity`(): Unit = runBlocking {
        checkAll(Arb.long(domain)) { o ->
            assertEquals(o, f(o, 1_000_000))
        }
    }

    // W2-18
    @Test
    fun `monotone in both arguments`(): Unit = runBlocking {
        checkAll(Arb.long(domain), Arb.long(domain), Arb.long(domain)) { a, b, r ->
            val (lo, hi) = if (a <= b) a to b else b to a
            assertTrue("orig $lo<=$hi at rate $r", f(lo, r) <= f(hi, r))
            assertTrue("rate $lo<=$hi at orig $r", f(r, lo) <= f(r, hi))
        }
    }
}
