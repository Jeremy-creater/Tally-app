package app.tally.core.stats

import io.kotest.property.Arb
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BarScaleTest {
    // M210-03
    @Test
    fun `heights are per mille of the largest value`() {
        assertEquals(listOf(0, 1, 500, 1000), BarScale.heights(listOf(0, 1, 500, 1000)))
    }

    @Test
    fun `a tiny value stays visible`() {
        assertEquals(listOf(1, 1000), BarScale.heights(listOf(100, 514049)))
    }

    @Test
    fun `all zero gives all zero and no values gives none`() {
        assertEquals(List(24) { 0 }, BarScale.heights(List(24) { 0L }))
        assertEquals(emptyList<Int>(), BarScale.heights(emptyList()))
    }

    @Test
    fun `huge values do not overflow`() {
        assertEquals(listOf(500, 1000), BarScale.heights(listOf(500_000_000_000_000, 1_000_000_000_000_000)))
        assertEquals(listOf(1, 1000), BarScale.heights(listOf(1, Long.MAX_VALUE)))
        assertEquals(listOf(1000, 1000), BarScale.heights(listOf(Long.MAX_VALUE, Long.MAX_VALUE)))
    }

    // M210-04
    @Test
    fun `heights are monotone on one shared scale`(): Unit = runBlocking {
        val value = Arb.choice(Arb.long(0L..5L), Arb.long(0L..1_000_000_000_000L))
        checkAll(Arb.list(value, 24..24)) { values ->
            val h = BarScale.heights(values)
            assertEquals(values.size, h.size)
            val max = values.max()
            for (i in values.indices) {
                assertTrue(h[i] in 0..1000)
                assertEquals(values[i] == 0L, h[i] == 0)
                if (max > 0 && values[i] == max) assertEquals(1000, h[i])
                for (j in values.indices) if (values[i] <= values[j]) assertTrue("$values -> $h", h[i] <= h[j])
            }
        }
    }
}
