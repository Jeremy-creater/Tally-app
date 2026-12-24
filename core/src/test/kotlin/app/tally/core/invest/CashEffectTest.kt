package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestTradeGen.at
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F16-2：记一笔资金时“保存后”现金和净转入怎么变，要把已有记录算进去（同币种只认最新一条期初）。假数据。 */
class CashEffectTest {
    private fun e(id: Long, kind: CashKind, cur: InvestCurrency, yuan: Long, time: String) =
        CashEntry(id, at(time), kind, cur, yuan * 100_000_000L, "", "")

    private fun yuan(x: Long) = x * 100_000_000L

    @Test
    fun `a new transfer in or out moves cash and principal by the amount`() {
        val inn = CashEffects.of(emptyList(), null, e(0, CashKind.IN, CNY, 100, "2026-12-02 10:00"))
        assertEquals(CashEffect(yuan(100), yuan(100), counts = true, supersedesOlder = false), inn)
        val out = CashEffects.of(emptyList(), null, e(0, CashKind.OUT, CNY, 30, "2026-12-02 10:00"))
        assertEquals(CashEffect(-yuan(30), -yuan(30), counts = true, supersedesOlder = false), out)
    }

    @Test
    fun `a first opening counts in full`() {
        val r = CashEffects.of(listOf(e(1, CashKind.OPENING, USDT, 5, "2026-12-01 10:00")), null, e(0, CashKind.OPENING, CNY, 50_000, "2026-12-01 10:00"))
        assertEquals(CashEffect(yuan(50_000), yuan(50_000), counts = true, supersedesOlder = false), r)
    }

    @Test
    fun `a newer opening replaces the old one, so the change is only the difference`() {
        val existing = listOf(e(1, CashKind.OPENING, CNY, 1_000, "2026-12-01 10:00"), e(2, CashKind.IN, CNY, 50, "2026-12-02 10:00"))
        val r = CashEffects.of(existing, null, e(0, CashKind.OPENING, CNY, 400, "2026-12-05 10:00"))
        assertEquals(CashEffect(-yuan(600), -yuan(600), counts = true, supersedesOlder = true), r)
    }

    @Test
    fun `an opening older than the current newest one does not count at all`() {
        val existing = listOf(e(1, CashKind.OPENING, CNY, 1_000, "2026-12-05 10:00"))
        val r = CashEffects.of(existing, null, e(0, CashKind.OPENING, CNY, 400, "2026-12-01 10:00"))
        assertEquals(CashEffect(0, 0, counts = false, supersedesOlder = false), r)
        assertFalse(r.counts)
    }

    @Test
    fun `editing a record shows the change against its old value, not the full amount`() {
        val existing = listOf(e(7, CashKind.IN, CNY, 100, "2026-12-02 10:00"))
        val r = CashEffects.of(existing, 7, e(7, CashKind.IN, CNY, 150, "2026-12-02 10:00"))
        assertEquals(CashEffect(yuan(50), yuan(50), counts = true, supersedesOlder = false), r)
        val shrink = CashEffects.of(existing, 7, e(7, CashKind.OUT, CNY, 100, "2026-12-02 10:00"))
        assertEquals(-yuan(200), shrink.cashDeltaE8)
    }

    @Test
    fun `editing the newest opening keeps the older one out`() {
        val existing = listOf(e(1, CashKind.OPENING, CNY, 200, "2026-12-01 10:00"), e(2, CashKind.OPENING, CNY, 1_000, "2026-12-03 10:00"))
        val r = CashEffects.of(existing, 2, e(2, CashKind.OPENING, CNY, 700, "2026-12-03 10:00"))
        assertEquals(-yuan(300), r.cashDeltaE8)
        assertTrue(r.counts)
        assertTrue(r.supersedesOlder)
    }

    @Test
    fun `a record in another currency does not move this currency`() {
        val existing = listOf(e(1, CashKind.OPENING, USDT, 1_000, "2026-12-01 10:00"))
        val r = CashEffects.of(existing, null, e(0, CashKind.OPENING, CNY, 10, "2026-12-01 10:00"))
        assertEquals(yuan(10), r.cashDeltaE8)
        assertFalse(r.supersedesOlder)
    }
}
