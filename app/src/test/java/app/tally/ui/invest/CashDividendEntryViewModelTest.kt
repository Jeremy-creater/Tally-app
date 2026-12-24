package app.tally.ui.invest

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.CASH_DIVIDEND
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.OPENING
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.data.invest.INVEST_ZONE
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.at
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import app.tally.data.invest.tradeRows
import java.time.Duration
import java.time.LocalDate
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** F12-13：记一笔页的现金分红（只填到账金额）。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class CashDividendEntryViewModelTest {
    private val now = at("2026-12-16 12:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)
    private var sessions = 0

    @After
    fun close() = db.close()

    private val security: Long by lazy {
        runBlocking { okId(repo.createSecurity(okId(repo.createPortfolio("组合A", app.tally.core.invest.InvestCurrency.CNY)), "测试ETF", "510999")) }
    }

    private fun until(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out: $what" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    private fun buy() = runBlocking { savedId(repo.saveTrade(draft(BUY, security, "100", "10", "5", "2026-12-01 10:00"))) }

    private fun dividend(gross: String, time: String = "2026-12-02 10:00") =
        runBlocking { savedId(repo.saveTrade(draft(CASH_DIVIDEND, security, "", "", "", time, gross = gross))) }

    private fun open(tradeId: Long? = null): InvestTradeEntryViewModel {
        security
        val vm = InvestTradeEntryViewModel(repo, { now }, INVEST_ZONE)
        vm.open(++sessions, tradeId)
        until("loaded") { vm.state.value.loaded && (tradeId == null || vm.state.value.securityId != null) }
        return vm
    }

    private fun InvestTradeEntryViewModel.press(text: String) = text.forEach { key(it.toString()) }

    /** 现金分红页唯一的那一项里填的字。 */
    private fun InvestTradeEntryViewModel.amount(): String {
        val ui = state.value
        assertEquals("现金分红只有一项", 1, ui.fields.size)
        return ui.value(ui.fields.single())
    }

    private fun InvestTradeEntryViewModel.amountError(): String? {
        amount()
        return state.value.fieldErrors[state.value.fields.single()]
    }

    private fun InvestTradeEntryViewModel.saveAndWait() {
        var saved = false
        save { saved = true }
        until("saved") { saved }
    }

    private fun InvestTradeEntryViewModel.saveRefused() {
        save { throw AssertionError("should not save, rows ${tradeRows(db)}") }
        until("refused") { !state.value.saving }
    }

    @Test
    fun `U1 cash dividend has exactly one field and no total or cash line`() {
        val vm = open()
        vm.pickType(DIVIDEND)
        assertEquals(DIVIDEND, vm.state.value.type)
        vm.pickSecurity(security)
        vm.pickType(CASH_DIVIDEND)
        vm.press("30")

        val ui = vm.state.value
        assertEquals("30", vm.amount())
        assertNull(ui.total)
        assertNull(ui.cashLine)
        vm.next()
        assertEquals(ui.fields.single(), vm.state.value.field)
    }

    @Test
    fun `U2 the amount and the opening cost never leak into each other`() {
        val vm = open()
        vm.pickSecurity(security)
        vm.pickType(OPENING)
        vm.pickOpeningMode(false)
        vm.focus(TradeField.COST)
        vm.press("888")

        vm.pickType(CASH_DIVIDEND)
        assertEquals("", vm.amount())
        vm.saveRefused()
        assertEquals("请填金额", vm.amountError())

        vm.press("30")
        assertEquals("30", vm.amount())
        vm.pickType(OPENING)
        assertEquals("888", vm.state.value.cost)
        vm.pickType(BUY)
        vm.state.value.let { assertEquals(listOf("", "", ""), listOf(it.quantity, it.price, it.fee)) }
        vm.pickType(CASH_DIVIDEND)
        assertEquals("30", vm.amount())
        assertEquals(emptyList<String>(), tradeRows(db))
    }

    @Test
    fun `U3 quantity, price and fee typed on buy are stored as zero for a cash dividend`() {
        val vm = open()
        vm.pickSecurity(security)
        vm.press("5")
        vm.focus(TradeField.PRICE)
        vm.press("2")
        vm.focus(TradeField.FEE)
        vm.press("1")
        vm.pickType(CASH_DIVIDEND)
        vm.press("30")
        assertEquals("30", vm.amount())
        vm.saveAndWait()

        assertEquals(listOf("1|$security|CASH_DIVIDEND|$now|0|0|0|3000|"), tradeRows(db))
    }

    @Test
    fun `U4 editing prefills only the amount and converting leaves no zero quantity`() {
        val id = dividend("123.45")
        val before = tradeRows(db)

        val vm = open(id)
        assertEquals("123.45", vm.amount())
        vm.state.value.let { assertEquals(listOf("", "", "", ""), listOf(it.quantity, it.price, it.fee, it.cost)) }
        vm.saveAndWait()
        assertEquals(before, tradeRows(db))

        val again = open(id)
        again.pickType(BUY)
        assertEquals("", again.state.value.quantity)
    }

    @Test
    fun `U5 amount errors sit on the amount field`() {
        val vm = open()
        vm.pickSecurity(security)
        vm.pickType(CASH_DIVIDEND)
        vm.press("0")
        vm.saveRefused()
        assertEquals("金额要大于 0", vm.amountError())

        vm.key("⌫")
        vm.press("1.234")
        vm.saveRefused()
        assertEquals("金额最多 2 位小数", vm.amountError())
        assertEquals(emptyList<String>(), tradeRows(db))
    }

    @Test
    fun `U6 the preview says cash dividend and shows the lower diluted cost`() {
        buy()
        val vm = open()
        vm.pickSecurity(security)
        vm.pickType(CASH_DIVIDEND)
        vm.press("30")

        // 净投入 1005.00 - 30.00 = 975.00，100 份 -> 9.750（原 10.050）；名字里带 ETF，价格显示 3 位小数
        assertEquals("现金分红后：持仓 100 份 · 摊薄成本 9.750（原 10.050）", vm.state.value.preview)
    }

    @Test
    fun `U6 with no holding the preview has no diluted cost, and a share dividend keeps its verb`() {
        val vm = open()
        vm.pickSecurity(security)
        vm.pickType(CASH_DIVIDEND)
        vm.press("30")
        assertEquals("现金分红后：持仓 0 份", vm.state.value.preview)

        vm.pickType(DIVIDEND)
        vm.press("5")
        assertTrue("${vm.state.value.preview}", vm.state.value.preview!!.startsWith("分红后：持仓 5 份"))
    }

    @Test
    fun `U7 a cash dividend dated before an opening holding warns with its own name`() {
        runBlocking { savedId(repo.saveTrade(draft(OPENING, security, "10", "", "", "2026-12-10 10:00", gross = "100"))) }
        val vm = open()
        vm.pickSecurity(security)
        vm.pickType(CASH_DIVIDEND)
        vm.setDate(LocalDate.of(2026, 12, 1))
        until("warning") { vm.state.value.laterOpeningWarning != null }
        assertTrue(vm.state.value.laterOpeningWarning, "现金分红" in vm.state.value.laterOpeningWarning!!)

        vm.pickType(DIVIDEND)
        until("share warning") { vm.state.value.laterOpeningWarning != null }
        val share = vm.state.value.laterOpeningWarning!!
        assertTrue(share, "分红" in share)
        assertFalse(share, "现金分红" in share)
    }

    @Test
    fun `U8 saving twice before the first finishes writes one row`() {
        val vm = open()
        vm.pickSecurity(security)
        vm.pickType(CASH_DIVIDEND)
        vm.press("30")
        var saved = 0
        vm.save { saved++ }
        vm.save { saved++ }
        until("saved") { saved > 0 }

        assertEquals(1, tradeRows(db).size)
        assertEquals(1, saved)
    }

    @Test
    fun `G1 picking a security after cash keeps typing into the amount`() {
        val vm = open()
        vm.pickType(CASH_DIVIDEND)
        vm.pickSecurity(security)
        vm.press("30")

        assertEquals("30", vm.amount())
        assertEquals("", vm.state.value.quantity)
    }

    @Test
    fun `G1 backspace on an edited dividend deletes from the amount`() {
        val vm = open(dividend("123.45"))
        vm.key("⌫")

        assertEquals("123.4", vm.amount())
    }

    @Test
    fun `U9 the amount only depends on keys pressed while cash was selected`() {
        val random = Random(20261220)
        var cashKeys = 0
        repeat(40) { run ->
            val vm = open()
            var model = ""
            repeat(40) { step ->
                when (random.nextInt(5)) {
                    0 -> vm.pickType(TradeType.entries[random.nextInt(TradeType.entries.size)])
                    1 -> vm.pickType(CASH_DIVIDEND)
                    2 -> vm.pickSecurity(security)
                    else -> {
                        val k = listOf("1", "2", "3", "⌫")[random.nextInt(4)]
                        if (vm.state.value.type == CASH_DIVIDEND) {
                            model = if (k == "⌫") model.dropLast(1) else model + k
                            cashKeys++
                        }
                        vm.key(k)
                    }
                }
                if (vm.state.value.type == CASH_DIVIDEND) {
                    assertEquals("run $run step $step", model, vm.state.value.draft().gross)
                }
            }
        }
        assertTrue("$cashKeys", cashKeys >= 160)
    }
}
