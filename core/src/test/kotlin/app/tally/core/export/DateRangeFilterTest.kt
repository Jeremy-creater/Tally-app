package app.tally.core.export

import app.tally.core.stats.FDec
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** 导出的日期范围：起止日期都算在内（按所给时区的整天），相邻范围不重不漏。 */
class DateRangeFilterTest {
    private val zone = FDec.SHANGHAI

    // W8-10
    @Test
    fun `month range includes both end days and nothing outside`() {
        val dec = DateRangeFilter(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), zone)
        assertTrue(1_796_054_400_000 in dec)
        assertTrue(1_798_732_799_999 in dec)
        assertFalse(1_796_054_399_999 in dec)
        assertFalse(1_798_732_800_000 in dec)
        assertEquals(1_796_054_400_000, dec.startMillis)
        assertEquals(1_798_732_800_000, dec.endExclusiveMillis)
    }

    // W8-10
    @Test
    fun `single day range covers exactly that day`() {
        val day = DateRangeFilter(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1), zone)
        assertTrue(1_796_140_799_999 in day)
        assertFalse(1_796_140_800_000 in day)
        assertTrue(1_796_054_400_000 in day)
        assertFalse(1_796_054_399_999 in day)
    }

    // W8-10
    @Test
    fun `from after to is rejected`() {
        try {
            DateRangeFilter(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 1), zone)
            fail("expected InvalidRange")
        } catch (e: InvalidRange) {
            assertEquals(LocalDate.of(2026, 12, 2), e.from)
            assertEquals(LocalDate.of(2026, 12, 1), e.to)
        }
    }

    @Test
    fun `filter keeps items in range in their original order`() {
        val dec = DateRangeFilter(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), zone)
        val items = listOf(1_798_732_799_999, 1_796_054_399_999, 1_796_054_400_000, 1_798_732_800_000)
        assertEquals(listOf(1_798_732_799_999, 1_796_054_400_000), dec.filter(items) { it })
    }

    // W8-11
    @Test
    fun `adjacent inclusive ranges partition the combined range`(): Unit = runBlocking {
        val base = LocalDate.of(2026, 1, 1)
        val zones = Arb.element(ZoneId.of("Asia/Shanghai"), ZoneId.of("UTC"), ZoneId.of("America/New_York"))
        val days = Arb.bind(Arb.int(0..400), Arb.int(0..40), Arb.int(1..40)) { a, ab, bc -> Triple(a, a + ab, a + ab + bc) }
        checkAll(days, zones, Arb.list(Arb.long(1_760_000_000_000L..1_810_000_000_000L), 0..50)) { (a, b, c), z, instants ->
            val ab = DateRangeFilter(base.plusDays(a.toLong()), base.plusDays(b.toLong()), z)
            val bc = DateRangeFilter(base.plusDays(b + 1L), base.plusDays(c.toLong()), z)
            val ac = DateRangeFilter(base.plusDays(a.toLong()), base.plusDays(c.toLong()), z)
            // also probe the exact edges, which random instants rarely hit
            val probes = instants + listOf(ab.startMillis, ab.endExclusiveMillis - 1, ab.endExclusiveMillis, bc.endExclusiveMillis - 1, bc.endExclusiveMillis, ab.startMillis - 1)
            val left = ab.filter(probes) { it }.toSet()
            val right = bc.filter(probes) { it }.toSet()
            assertTrue("overlap", left.intersect(right).isEmpty())
            assertEquals(ac.filter(probes) { it }.toSet(), left + right)
            assertEquals(ab.endExclusiveMillis, bc.startMillis)
        }
    }
}
