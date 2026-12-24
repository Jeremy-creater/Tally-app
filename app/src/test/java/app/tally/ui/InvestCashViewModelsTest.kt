package app.tally.ui.invest

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.SELL
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.at
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import app.tally.data.invest.setBase
import java.math.BigDecimal
import java.time.Duration
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** F16：现金构成页每一行的名字和正负号、流水页的资金筛选。内存库，假数据，经真的仓库写入。 */
@RunWith(AndroidJUnit4::class)
class InvestCashViewModelsTest {
    private val now = at("2026-12-16 12:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)
    private val zone = ZoneId.of("Asia/Shanghai")

    @After
    fun close() = db.close()

    private fun until(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out: $what" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    private fun number(text: String): BigDecimal = BigDecimal(text.replace(Regex("[^0-9.]"), "")).let { if ("−" in text) it.negate() else it }

    private suspend fun cash(kind: CashKind, amount: String, currency: InvestCurrency, time: String) =
        repo.saveCash(CashDraft(kind, currency, amount, at(time), "", ""))

    /** USDT 现金七项都不为 0：转入 1000、期初 500、转出 200、买 300、卖 160、换出 100（换成港币）、换入 7（港币换回）。人民币那一侧不动现金，所以七项放在 USDT 上。 */
    private suspend fun sevenComponents() {
        setBase(db, "CNY")
        repo.setRate(USDT, 7_000_000)
        val p = okId(repo.createPortfolio("组合C", USDT))
        val s = okId(repo.createSecurity(p, "比特币"))
        cash(CashKind.IN, "1000", USDT, "2026-12-01 09:00")
        cash(CashKind.OPENING, "500", USDT, "2026-12-01 09:01")
        cash(CashKind.OUT, "200", USDT, "2026-12-02 09:00")
        savedId(repo.saveTrade(draft(BUY, s, "10", "30", time = "2026-12-03 09:00")))
        savedId(repo.saveTrade(draft(SELL, s, "4", "40", time = "2026-12-04 09:00")))
        repo.saveExchange(ExchangeDraft(USDT, HKD, "100", "780", at("2026-12-05 09:00"), "", ""))
        repo.saveExchange(ExchangeDraft(HKD, USDT, "54.6", "7", at("2026-12-06 09:00"), "", ""))
    }

    @Test
    fun `the breakdown shows every component with its own sign, and the signed lines add up to the balance`() {
        runBlocking { sevenComponents() }
        val vm = InvestCashBreakdownViewModel(repo)
        vm.refresh()
        until("breakdown loaded") { vm.state.value.loaded }
        val cny = vm.state.value.currencies.first { it.title == USDT.nameZh }
        assertEquals(
            listOf("转入", "期初资金", "兑换换入", "卖出拿回", "现金分红", "买入花费", "兑换换出", "转出"),
            cny.lines.map { it.label },
        )
        val signs = cny.lines.associate { it.label to it.amount.first() }
        for (plus in listOf("转入", "期初资金", "兑换换入", "卖出拿回")) assertEquals(plus, '+', signs[plus])
        for (minus in listOf("买入花费", "兑换换出", "转出")) assertEquals(minus, '−', signs[minus])
        assertEquals(
            listOf("1000", "500", "7", "160", "0", "300", "100", "200").map { BigDecimal(it) },
            cny.lines.map { number(it.amount).abs().stripTrailingZeros().let { n -> if (n.scale() < 0) n.setScale(0) else n } },
        )
        assertEquals(BigDecimal("1067.00"), number(cny.balance).setScale(2))
        assertEquals(number(cny.balance), cny.lines.map { number(it.amount) }.fold(BigDecimal.ZERO, BigDecimal::add))
        assertFalse(cny.negative)
    }

    @Test
    fun `the flow lists an opening row as a plus, and leaves a stale cash filter once the last cash row is gone`() {
        runBlocking {
            setBase(db, "CNY")
            val p = okId(repo.createPortfolio("组合A", CNY))
            val s = okId(repo.createSecurity(p, "沪深300ETF"))
            savedId(repo.saveTrade(draft(BUY, s, "10", "30", time = "2026-12-03 09:00")))
            cash(CashKind.OPENING, "50.00000001", USDT, "2026-12-01 09:00")
        }
        val vm = InvestFlowViewModel(repo, { now }, zone)
        vm.refresh()
        until("flow loaded") { vm.state.value.loaded }
        val opening = vm.state.value.months.flatMap { it.items }.filterIsInstance<FlowItemUi.OfCash>().single().row
        assertTrue(opening.amount, opening.amount.contains("+") && opening.amount.contains("50.00000001"))
        assertTrue(vm.state.value.hasCash)

        vm.setFilter(FlowFilter.CASH)
        assertEquals(1, vm.state.value.months.sumOf { it.items.size })
        runBlocking { repo.deleteCash(repo.cashEntries().single().id) }
        vm.refresh()
        until("cash gone") { !vm.state.value.hasCash }
        assertEquals(FlowFilter.ALL, vm.state.value.filter)
        assertEquals(1, vm.state.value.months.sumOf { it.items.size }) // 剩下那笔买入，不是空白页
    }

    @Test
    fun `with two openings in one currency the breakdown counts only the newest, and the flow marks the older one`() {
        runBlocking {
            setBase(db, "CNY")
            cash(CashKind.OPENING, "1000", CNY, "2026-12-01 09:00")
            cash(CashKind.OPENING, "400", CNY, "2026-12-05 09:00")
            cash(CashKind.IN, "100", CNY, "2026-12-06 09:00")
        }
        assertEquals(1, runBlocking { repo.snapshot() }.cashBook().lines.size)
        assertEquals(500L * 100_000_000, runBlocking { repo.snapshot() }.cashBook().lines.single().balanceE8)

        val breakdown = InvestCashBreakdownViewModel(repo)
        breakdown.refresh()
        until("breakdown loaded") { breakdown.state.value.loaded }
        val cny = breakdown.state.value.currencies.single()
        assertEquals("400", number(cny.lines.first { it.label == "期初资金" }.amount).stripTrailingZeros().toPlainString())
        assertEquals(BigDecimal("500.00"), number(cny.balance))

        val flow = InvestFlowViewModel(repo, { now }, zone)
        flow.refresh()
        until("flow loaded") { flow.state.value.loaded }
        val rows = flow.state.value.months.flatMap { it.items }.filterIsInstance<FlowItemUi.OfCash>().map { it.row }
        val old = rows.first { it.kind == CashKind.OPENING && it.amount.contains("1,000") }
        val newest = rows.first { it.kind == CashKind.OPENING && it.amount.contains("400") }
        assertTrue(old.superseded)
        assertTrue(old.sub, old.sub.contains("已被更新的期初覆盖，不计入"))
        assertFalse(newest.superseded)
        assertFalse(newest.sub, newest.sub.contains("不计入"))
    }

    @Test
    fun `the breakdown says where the net inflow comes from`() {
        runBlocking {
            sevenComponents()
            // 再来一笔：700 元换 100 USDT。人民币是银行卡，花掉的 700 元算本金
            repo.saveExchange(ExchangeDraft(CNY, USDT, "700", "100", at("2026-12-07 09:00"), "", ""))
        }
        val vm = InvestCashBreakdownViewModel(repo)
        vm.refresh()
        until("breakdown loaded") { vm.state.value.loaded }
        val s = vm.state.value
        assertTrue(s.principalTitle, s.principalTitle.contains("净转入") && s.principalTitle.contains("来源"))
        // 资金记录：（转入 1000 + 期初 500 − 转出 200）USDT = 1300 USDT × 7 = 9,100 元；兑换：花掉 700 元
        assertEquals(2, s.principal.size)
        assertEquals(BigDecimal("9100.00"), number(s.principal[0].amount))
        assertEquals(BigDecimal("700.00"), number(s.principal[1].amount))
        assertTrue(s.principalTitle, s.principalTitle.contains("9,800.00"))
    }

    // ---- F14-7 WI-4：期初持仓的成本从现金里扣 ----

    private var holdingSeq = 0

    private suspend fun openingHolding(currency: InvestCurrency, gross: String, fee: String, time: String = "2026-12-02 09:00") {
        val p = okId(repo.createPortfolio("期初测试${++holdingSeq}", currency))
        val s = okId(repo.createSecurity(p, "假标的"))
        savedId(repo.saveTrade(TradeDraft(TradeType.OPENING, s, "100", "", fee, at(time), gross = gross)))
    }

    private fun loadBreakdown(): CashBreakdownUi {
        val vm = InvestCashBreakdownViewModel(repo)
        vm.refresh()
        until("breakdown loaded") { vm.state.value.loaded }
        return vm.state.value
    }

    @Test
    fun `WI4-01 funds 10000 plus an opening holding of 3000 and fee 5 leaves cash 6995 with buy spend 3005`() {
        runBlocking {
            setBase(db, "CNY")
            cash(CashKind.OPENING, "10000", CNY, "2026-12-01 09:00")
            openingHolding(CNY, "3000", "5")
        }
        assertEquals(699_500_000_000L, runBlocking { repo.snapshot() }.cashBook().lines.single { it.currency == CNY }.balanceE8)
        val cny = loadBreakdown().currencies.single()
        assertEquals(BigDecimal("6995.00"), number(cny.balance).setScale(2))
        assertEquals(BigDecimal("-3005.00"), number(cny.lines.single { it.label == "买入花费" }.amount).setScale(2))
        assertFalse(cny.negative)
    }

    @Test
    fun `WI4-02 an opening holding bought in USDT moves only USDT cash`() {
        runBlocking {
            setBase(db, "CNY")
            repo.setRate(USDT, 7_000_000)
            cash(CashKind.OPENING, "10000", CNY, "2026-12-01 09:00")
            cash(CashKind.OPENING, "5000", USDT, "2026-12-01 09:01")
            openingHolding(USDT, "3000", "5")
        }
        val lines = runBlocking { repo.snapshot() }.cashBook().lines
        assertEquals(10_000L * 100_000_000, lines.single { it.currency == CNY }.balanceE8)
        assertEquals(199_500L * 1_000_000, lines.single { it.currency == USDT }.balanceE8)
        val ui = loadBreakdown().currencies
        val cny = ui.first { it.title == CNY.nameZh }
        assertTrue(cny.lines.none { it.label == "买入花费" && number(it.amount).signum() != 0 })
        assertEquals(BigDecimal("1995.00"), number(ui.first { it.title == USDT.nameZh }.balance).setScale(2))
    }

    @Test
    fun `WI4-03 an opening holding bigger than the funds shows a negative balance in red`() {
        runBlocking {
            setBase(db, "CNY")
            cash(CashKind.OPENING, "1000", CNY, "2026-12-01 09:00")
            openingHolding(CNY, "3000", "5")
        }
        val cny = loadBreakdown().currencies.single()
        assertTrue(cny.negative)
        assertEquals(BigDecimal("-2005.00"), number(cny.balance).setScale(2))
    }

    @Test
    fun `WI4-04 with random opening holdings the signed lines still add up to the balance`() {
        val rnd = java.util.Random(20261218)
        repeat(8) { round ->
            runBlocking {
                kotlinx.coroutines.withContext(Dispatchers.IO) { db.clearAllTables() }
                setBase(db, "CNY")
                cash(CashKind.OPENING, (1 + rnd.nextInt(900_000)).toString(), CNY, "2026-12-01 09:00")
                repeat(1 + rnd.nextInt(3)) { i ->
                    openingHolding(CNY, "${1 + rnd.nextInt(90_000)}.${"%02d".format(rnd.nextInt(100))}", "${rnd.nextInt(100)}", "2026-12-0${2 + i} 09:00")
                }
            }
            val cny = loadBreakdown().currencies.single()
            assertEquals("round $round", number(cny.balance), cny.lines.map { number(it.amount) }.fold(BigDecimal.ZERO, BigDecimal::add))
        }
    }

    @Test
    fun `WI4-05 an opening holding alone leaves the cash view inactive`() {
        runBlocking {
            setBase(db, "CNY")
            openingHolding(CNY, "3000", "5")
        }
        assertFalse(runBlocking { repo.snapshot() }.cashBook().active)
        assertFalse(loadBreakdown().hasCash)
    }
}
