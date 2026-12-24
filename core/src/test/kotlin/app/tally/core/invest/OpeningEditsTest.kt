package app.tally.core.invest

import app.tally.core.invest.InvestTradeGen.NOW
import app.tally.core.invest.InvestTradeGen.ONE
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import org.junit.Assert.assertEquals
import org.junit.Test

/** WI-3 E01-E04: TradeEdits and TradePreview with OPENING. */
class OpeningEditsTest {
    private val secs = mapOf(1L to InvestCurrency.CNY)
    private val o1 = Trade(1, 1, OPENING, at("2026-01-01 00:00"), 100 * ONE, 0, 500, 100_000)
    private val s2 = Trade(2, 1, SELL, at("2026-03-01 10:00"), 40 * ONE, 1_200_000_000, 0)

    private fun check(cur: List<Trade>, c: TradeChange) = TradeEdits.check(cur, c, NOW, secs)

    @Test
    fun `WI-3-E01 deleting an opening that sells depend on is refused`() {
        assertEquals(
            TradeEditResult.Oversell(SellExceedsHolding(2, 0, 40 * ONE), s2.occurredAt),
            check(listOf(o1, s2), TradeChange.Delete(1)),
        )
    }

    @Test
    fun `WI-3-E02 shrinking an opening below the sold quantity is refused`() {
        assertEquals(
            TradeEditResult.Oversell(SellExceedsHolding(2, 3_999_999_999, 40 * ONE), s2.occurredAt),
            check(listOf(o1, s2), TradeChange.Update(o1.copy(qtyE8 = 3_999_999_999))),
        )
        assertEquals(TradeEditResult.Ok, check(listOf(o1, s2), TradeChange.Update(o1.copy(qtyE8 = 40 * ONE))))
    }

    @Test
    fun `WI-3-E03 an earlier opening makes later sells legal`() {
        val buy = Trade(1, 1, BUY, at("2026-06-01 10:00"), 100 * ONE, 100_000_000, 0)
        val op = Trade(2, 1, OPENING, at("2026-01-01 00:00"), 60 * ONE, 0, 0, 6_000)
        assertEquals(TradeEditResult.Ok, check(listOf(buy), TradeChange.Insert(op)))
        assertEquals(TradeEditResult.FutureTime, check(listOf(buy), TradeChange.Insert(op.copy(occurredAt = NOW + 60_000))))
    }

    @Test
    fun `WI-3-E04 preview with an opening`() {
        assertEquals(
            PreviewResult.Ok(DraftPreview(60 * ONE, 52_500, 875_000_000, 7_800, 1_005_000_000)),
            TradePreview.after(listOf(o1), s2.copy(id = TradePreview.NEW_ID)),
        )
        assertEquals(
            PreviewResult.Ok(DraftPreview(100 * ONE, 100_500, 1_005_000_000, null, null)),
            TradePreview.after(emptyList(), o1.copy(id = TradePreview.NEW_ID)),
        )
    }
}
