package app.tally.ui

import app.tally.core.invest.CashEntry
import app.tally.core.invest.CashKind
import app.tally.core.invest.InvestCurrency
import app.tally.data.invest.at
import app.tally.ui.invest.CashFormUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** F16-2：“保存后”提示按已有记录算：期初资金同币种只认最新一条；改记录显示变化量。数据是假的。 */
class CashFormEffectLineTest {
    private fun yuan(x: Long) = x * 100_000_000L
    private fun entry(id: Long, kind: CashKind, amount: Long, time: String) =
        CashEntry(id, at(time), kind, InvestCurrency.CNY, yuan(amount), "", "")

    private fun form(kind: CashKind, amount: String, time: String = "2026-12-10 10:00", existing: List<CashEntry> = emptyList(), editingId: Long? = null) =
        CashFormUi(kind = kind, currency = InvestCurrency.CNY, amount = amount, occurredAt = at(time), existing = existing, editingId = editingId)

    @Test
    fun `a first opening is shown as cash and principal both going up`() {
        assertEquals("人民币现金 +50,000.00，净转入 +50,000.00（期初资金算本金）", form(CashKind.OPENING, "50000").effectLine)
    }

    @Test
    fun `a newer opening shows only the difference and says the older one stops counting`() {
        val existing = listOf(entry(1, CashKind.OPENING, 1_000, "2026-12-01 10:00"))
        assertEquals(
            "人民币现金 −600.00，净转入 −600.00（期初资金算本金，同币种更早的期初资金不再计入）",
            form(CashKind.OPENING, "400", "2026-12-05 10:00", existing).effectLine,
        )
    }

    @Test
    fun `an opening older than the current one says it will not count`() {
        val existing = listOf(entry(1, CashKind.OPENING, 1_000, "2026-12-05 10:00"))
        assertEquals(
            "这条期初资金比同币种已有的期初资金更早，保存后不计入现金和净转入",
            form(CashKind.OPENING, "400", "2026-12-01 10:00", existing).effectLine,
        )
    }

    @Test
    fun `transfers in and out show their signed amount`() {
        assertEquals("人民币现金 +10.00，净转入 +10.00", form(CashKind.IN, "10").effectLine)
        assertEquals("人民币现金 −300.00，净转入 −300.00", form(CashKind.OUT, "300").effectLine)
    }

    @Test
    fun `editing shows the change against the old value`() {
        val existing = listOf(entry(7, CashKind.IN, 100, "2026-12-02 10:00"))
        assertEquals("人民币现金 +50.00，净转入 +50.00", form(CashKind.IN, "150", "2026-12-02 10:00", existing, editingId = 7).effectLine)
        assertEquals("人民币现金 −30.00，净转入 −30.00", form(CashKind.IN, "70", "2026-12-02 10:00", existing, editingId = 7).effectLine)
    }

    @Test
    fun `eight decimals are kept, and an unfinished amount shows no line`() {
        assertEquals("人民币现金 +0.00000001，净转入 +0.00000001", form(CashKind.IN, "0.00000001").effectLine)
        assertNull(form(CashKind.IN, "").effectLine)
        assertNull(form(CashKind.IN, "abc").effectLine)
    }
}
