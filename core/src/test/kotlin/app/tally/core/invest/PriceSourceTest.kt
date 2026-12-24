package app.tally.core.invest

import app.tally.core.invest.InvestTradeGen.at
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PriceSourceTest {

    private fun position(lastTradePriceE8: Long?) =
        Position(30_000_00000000, 11_736_000, 11_736_000, 0, emptyList(), false, lastTradePriceE8)

    private fun latest(entries: List<PriceEntry>, p: Position): CurrentPrice? =
        runCatching { PriceSource.latest(entries, p) }.getOrNull()

    @Test
    fun `M7-4_07 an entered price beats the trade price, fallback, none`() {
        val e1 = PriceEntry(1, 4_000_000, at("2026-12-01 09:00"))
        val e2 = PriceEntry(2, 4_086_000, at("2026-12-10 20:00"))
        // (a)
        assertEquals(CurrentPrice.Entered(4_086_000, at("2026-12-10 20:00")), latest(listOf(e2, e1), position(3_912_000)))
        assertEquals(CurrentPrice.Entered(4_086_000, at("2026-12-10 20:00")), latest(listOf(e1, e2), position(3_912_000)))
        // (b)
        assertEquals(CurrentPrice.TradeFallback(3_912_000), latest(emptyList(), position(3_912_000)))
        // (c)
        assertEquals(CurrentPrice.None, latest(emptyList(), position(null)))
        // (d) same time: the larger id wins
        val t = at("2026-12-05 15:00")
        val e3 = PriceEntry(3, 4_100_000, t)
        val e4 = PriceEntry(4, 4_200_000, t)
        assertEquals(CurrentPrice.Entered(4_200_000, t), latest(listOf(e4, e3), position(null)))
        assertEquals(CurrentPrice.Entered(4_200_000, t), latest(listOf(e3, e4), position(null)))
    }

    @Test
    fun `M7-4_08 shuffling the entries never changes the result`(): Unit = runBlocking {
        val times = listOf(at("2026-12-01 09:00"), at("2026-12-01 09:01"), at("2026-12-05 20:00"), at("2026-12-10 08:00"))
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val n = rnd.nextInt(0, 21)
            val ids = (1L..40L).shuffled(rnd).take(n)
            val entries = ids.map { PriceEntry(it, rnd.nextLong(1, 100_000_000_000_001L), times[rnd.nextInt(times.size)]) }
            val pos = position(if (rnd.nextBoolean()) rnd.nextLong(1, 1_000_000_000L) else null)
            val sorted = entries.sortedWith(compareBy({ it.enteredAt }, { it.id }))
            val expected: CurrentPrice = sorted.lastOrNull()?.let { CurrentPrice.Entered(it.priceE8, it.enteredAt) }
                ?: pos.lastTradePriceE8?.let { CurrentPrice.TradeFallback(it) }
                ?: CurrentPrice.None
            assertEquals("max by (enteredAt, id)", expected, latest(entries.shuffled(rnd), pos))
            assertEquals("sorted input", expected, latest(sorted, pos))
            assertEquals("reversed input", expected, latest(sorted.reversed(), pos))
        }
    }
}
