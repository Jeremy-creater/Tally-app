package app.tally.core.invest

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PriceChartScaleTest {

    private val t0 = InvestTradeGen.at("2026-11-01 10:00")
    private val t1 = InvestTradeGen.at("2026-12-01 10:00")
    private val t2 = InvestTradeGen.at("2026-12-11 10:00")

    @Test
    fun `M7-6_10a no points gives no chart`() {
        assertNull(PriceChartScale.of(emptyList(), 3_912_000))
        assertNull(PriceChartScale.of(emptyList(), null))
    }

    @Test
    fun `M7-6_10b one point and no cost is centred`() {
        assertEquals(
            ChartScale(listOf(ChartXY(5_000, 5_000)), null),
            PriceChartScale.of(listOf(PricePoint(t0, 4_086_000)), null),
        )
    }

    @Test
    fun `M7-6_10c all values equal are centred vertically`() {
        val s = PriceChartScale.of(
            listOf(PricePoint(t0, 4_000_000), PricePoint(t1, 4_000_000), PricePoint(t2, 4_000_000)),
            4_000_000,
        )
        assertNotNull(s)
        assertEquals(listOf(5_000, 5_000, 5_000), s!!.points.map { it.y })
        assertEquals(5_000, s.costY)
        assertEquals(0, s.points.first().x)
        assertEquals(10_000, s.points.last().x)
    }

    private val two = listOf(PricePoint(t0, 4_000_000), PricePoint(t1, 4_200_000))

    @Test
    fun `M7-6_10d cost below the price range`() {
        assertEquals(
            ChartScale(listOf(ChartXY(0, 7_143), ChartXY(10_000, 10_000)), 0),
            PriceChartScale.of(two, 3_500_000),
        )
    }

    @Test
    fun `M7-6_10e cost above the price range`() {
        val s = PriceChartScale.of(two, 5_000_000)!!
        assertEquals(10_000, s.costY)
        assertEquals(listOf(ChartXY(0, 0), ChartXY(10_000, 2_000)), s.points)
    }

    @Test
    fun `M7-6_10f negative cost`() {
        assertEquals(
            ChartScale(listOf(ChartXY(0, 9_783), ChartXY(10_000, 10_000)), 0),
            PriceChartScale.of(two, -5_000_000),
        )
    }

    @Test
    fun `M7-6_11 chart scale invariants`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val narrow = rnd.nextBoolean()
            val n = rnd.nextInt(1, 51)
            val points = List(n) {
                val at = if (narrow) t0 + rnd.nextLong(0, 5) * 60_000 else rnd.nextLong(0, 4_000_000_000_000L)
                val price = if (narrow) rnd.nextLong(1, 6) * 1_000_000 else rnd.nextLong(1, PriceParser.MAX_E8 + 1)
                PricePoint(at, price)
            }
            val cost: Long? = when (rnd.nextInt(3)) {
                0 -> null
                1 -> rnd.nextLong(-PriceParser.MAX_E8, PriceParser.MAX_E8 + 1)
                else -> points[rnd.nextInt(n)].priceE8
            }
            val s = PriceChartScale.of(points, cost)!!
            val ctx = "seed=$seed points=$points cost=$cost scale=$s"
            assertEquals(ctx, n, s.points.size)
            val ys = s.points.map { it.y } + listOfNotNull(s.costY)
            val values = points.map { it.priceE8 } + listOfNotNull(cost)
            assertEquals(ctx, cost != null, s.costY != null)
            for (c in s.points) {
                assertTrue(ctx, c.x in 0..10_000)
                assertTrue(ctx, c.y in 0..10_000)
            }
            assertTrue(ctx, ys.all { it in 0..10_000 })
            val min = values.min()
            val max = values.max()
            if (max > min) {
                for (i in values.indices) {
                    if (values[i] == min) assertEquals(ctx, 0, ys[i])
                    if (values[i] == max) assertEquals(ctx, 10_000, ys[i])
                }
            }
            val range = (max - min).toBigInteger()
            for (i in values.indices) for (j in values.indices) {
                val a = values[i]
                val b = values[j]
                if (a == b) assertEquals(ctx, ys[i], ys[j])
                if (a < b) {
                    assertTrue(ctx, ys[i] <= ys[j])
                    // Integer coordinates cannot separate prices closer than range / 10000; any wider gap must show.
                    if ((b - a).toBigInteger().multiply(10_000.toBigInteger()) >= range) assertTrue(ctx, ys[i] < ys[j])
                }
            }
            for (i in points.indices) for (j in points.indices) {
                if (points[i].at == points[j].at) assertEquals(ctx, s.points[i].x, s.points[j].x)
                if (points[i].at < points[j].at) assertTrue(ctx, s.points[i].x <= s.points[j].x)
            }
        }
    }
}
