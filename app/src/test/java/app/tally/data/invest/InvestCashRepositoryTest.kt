package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashError
import app.tally.core.invest.CashField
import app.tally.core.invest.CashKind
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.TradeType.BUY
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** F16 资金记录：存取改删、清空、快照里的现金簿、兑换的“账本外/内”标记在编辑后不丢。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestCashRepositoryTest {
    private val now = at("2026-12-16 12:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private fun cash(kind: CashKind, amount: String, time: String, currency: app.tally.core.invest.InvestCurrency? = CNY, channel: String = "", note: String = "") =
        CashDraft(kind, currency, amount, at(time), channel, note)

    private fun saved(result: CashSaveResult): Long {
        assertTrue("$result", result is CashSaveResult.Saved)
        return (result as CashSaveResult.Saved).id
    }

    @Test
    fun `a saved cash record reads back exactly, with 8 decimals and the time cut to the minute`() = runBlocking {
        val id = saved(repo.saveCash(cash(KIND_IN, "1003.12345678", "2026-12-15 09:30", USDT, "银行", "假备注")))
        val e = requireNotNull(repo.cashEntry(id))
        assertEquals(CashKind.IN, e.kind)
        assertEquals(USDT, e.currency)
        assertEquals(100_312_345_678L, e.amountE8)
        assertEquals(at("2026-12-15 09:30"), e.occurredAt)
        assertEquals("银行" to "假备注", e.channel to e.note)
    }

    @Test
    fun `an invalid cash record writes nothing and lists the wrong fields`() = runBlocking {
        val r = repo.saveCash(cash(KIND_IN, "0", "2026-12-17 09:30", currency = null))
        assertTrue("$r", r is CashSaveResult.Invalid)
        assertEquals(setOf(CashField.CURRENCY, CashField.AMOUNT, CashField.TIME), (r as CashSaveResult.Invalid).errors.keys)
        assertTrue(r.errors[CashField.AMOUNT] is CashError.Input)
        assertEquals(emptyList<Any>(), repo.cashEntries())
    }

    @Test
    fun `update replaces the whole record, delete removes it, and unknown ids are refused`() = runBlocking {
        val a = saved(repo.saveCash(cash(KIND_IN, "100", "2026-12-01 10:00")))
        val b = saved(repo.saveCash(cash(CashKind.OUT, "30", "2026-11-01 10:00")))
        assertEquals(listOf(b, a), repo.cashEntries().map { it.id }) // 按时间从早到晚
        saved(repo.updateCash(a, cash(CashKind.OPENING, "250.5", "2026-10-01 10:00", USDT, "新渠道", "新备注")))
        val u = requireNotNull(repo.cashEntry(a))
        assertEquals(listOf(CashKind.OPENING, USDT, 25_050_000_000L, "新渠道", "新备注"), listOf(u.kind, u.currency, u.amountE8, u.channel, u.note))
        assertEquals(listOf(a, b), repo.cashEntries().map { it.id })
        repo.deleteCash(a)
        assertEquals(listOf(b), repo.cashEntries().map { it.id })
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.deleteCash(a) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.updateCash(999, cash(KIND_IN, "1", "2026-12-01 10:00")) } }
        Unit
    }

    @Test
    fun `wipe deletes cash records too, keeps settings, and never reuses an id`() = runBlocking {
        setBase(db, "CNY")
        saved(repo.saveCash(cash(KIND_IN, "100", "2026-12-01 10:00")))
        val last = saved(repo.saveCash(cash(KIND_IN, "200", "2026-12-02 10:00")))
        repo.wipe()
        assertEquals(emptyList<Any>(), repo.cashEntries())
        assertEquals("CNY", repo.snapshot().base.name)
        assertTrue(saved(repo.saveCash(cash(KIND_IN, "1", "2026-12-03 10:00"))) > last)
    }

    /** 示例：手动转入 10 万人民币买 A 股；另有 8 万人民币（银行卡）换 11111.22223333 USDT，分批买入。 */
    private suspend fun scenario() {
        setBase(db, "CNY")
        repo.setRate(USDT, 7_000_000)
        val pc = okId(repo.createPortfolio("组合A", CNY))
        val pu = okId(repo.createPortfolio("组合C", USDT))
        val etf = okId(repo.createSecurity(pc, "沪深300ETF"))
        val btc = okId(repo.createSecurity(pu, "比特币"))
        saved(repo.saveCash(cash(KIND_IN, "100000", "2026-12-01 09:00")))
        repo.saveExchange(ExchangeDraft(CNY, USDT, "80000", "11111.22223333", at("2026-12-02 09:00"), "", ""))
        savedId(repo.saveTrade(draft(BUY, etf, "10000", "3", time = "2026-12-03 09:00")))
        savedId(repo.saveTrade(draft(BUY, btc, "90", "100", time = "2026-12-04 09:00")))
    }

    @Test
    fun `the snapshot cash book of the 80 thousand yuan example`() = runBlocking {
        scenario()
        val book = repo.snapshot().cashBook()
        assertTrue(book.active)
        assertEquals(7_000_000_000_000L, book.lines.single { it.currency == CNY }.balanceE8) // 70,000.00
        assertEquals(211_122_223_333L, book.lines.single { it.currency == USDT }.balanceE8) // 2,111.22223333
    }

    @Test
    fun `editing an exchange keeps its amounts, and the cash book does not move`() = runBlocking {
        scenario()
        val before = repo.snapshot().cashBook()
        val id = repo.exchanges().single().id
        repo.updateExchange(id, ExchangeDraft(CNY, USDT, "80000", "11111.22223333", at("2026-12-02 09:00"), "示例银行", "只改备注"))
        val e = repo.exchanges().single()
        assertEquals("只改备注", e.note)
        assertEquals(8_000_000L, e.fromMinor)
        assertEquals(before, repo.snapshot().cashBook())
    }

    @Test
    fun `an exchange saved with the old outside flags still moves cash, exactly like a new one`() = runBlocking {
        repo.saveExchange(ExchangeDraft(CNY, USDT, "80000", "11111.22223333", at("2026-12-02 09:00"), "", "", fromExternal = true, toExternal = true))
        val book = repo.snapshot().cashBook()
        assertTrue(book.active)
        assertEquals(0L, book.lines.single { it.currency == CNY }.balanceE8) // 人民币是银行卡，现金不动，也不会变负
        assertEquals(8_000_000_000_000L, book.lines.single { it.currency == CNY }.extInE8) // 本金 +8 万
        assertEquals(1_111_122_223_333L, book.lines.single { it.currency == USDT }.balanceE8)
    }

    private companion object {
        val KIND_IN = CashKind.IN
    }
}
