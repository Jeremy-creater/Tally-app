package app.tally.ui.invest

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.CASH_DIVIDEND
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.data.invest.INVEST_ZONE
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.at
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import app.tally.data.invest.setBase
import java.math.BigDecimal
import java.time.Duration
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** F12-13：现金分红在组合页、标的页、流水页和现金构成页上的样子。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class CashDividendViewModelsTest {
    private val now = at("2026-12-16 12:00")
    private var db: TallyDatabase = inMemoryDb()
    private var repo = InvestRepository(db, { now }, Dispatchers.Default)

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

    private suspend fun portfolio(): Long {
        setBase(db, "CNY")
        return okId(repo.createPortfolio("组合A", CNY))
    }

    private suspend fun security(p: Long, name: String = "测试ETF") = okId(repo.createSecurity(p, name))

    private suspend fun buy(s: Long, qty: String = "100", price: String = "10", fee: String = "5", time: String = "2026-12-01 10:00") =
        savedId(repo.saveTrade(draft(BUY, s, qty, price, fee, time)))

    private suspend fun sell(s: Long, qty: String, price: String, time: String) =
        savedId(repo.saveTrade(draft(SELL, s, qty, price, "0", time)))

    private suspend fun dividend(s: Long, gross: String, time: String = "2026-12-02 10:00") =
        savedId(repo.saveTrade(draft(CASH_DIVIDEND, s, "", "", "", time, gross = gross)))

    private suspend fun transferIn(amount: String) =
        repo.saveCash(CashDraft(CashKind.IN, CNY, amount, at("2026-11-01 09:00"), "", ""))

    private fun portfolioUi(p: Long): InvestPortfolioUi {
        val vm = InvestPortfolioViewModel(repo, { now }, INVEST_ZONE)
        vm.refresh(p)
        until("portfolio") { vm.state.value.loaded }
        return vm.state.value
    }

    private fun securityUi(s: Long): InvestSecurityUi {
        val vm = InvestSecurityViewModel(repo, { now }, INVEST_ZONE)
        vm.refresh(s)
        until("security") { vm.state.value.loaded }
        return vm.state.value
    }

    @Test
    fun `L1 a cash dividend row shows the plus amount and its name, not a quantity`() {
        val (p, cashId, shareId) = runBlocking {
            val p = portfolio()
            val s = security(p)
            buy(s)
            val cashId = dividend(s, "123.45")
            val shareId = savedId(repo.saveTrade(draft(DIVIDEND, s, "10", "", "", "2026-12-03 10:00")))
            Triple(p, cashId, shareId)
        }
        val rows = portfolioUi(p).trades.associateBy { it.tradeId }

        val cash = rows.getValue(cashId)
        assertEquals("+¥123.45", cash.amount)
        assertEquals("现金分红", cash.detail)
        val share = rows.getValue(shareId)
        assertEquals("+10 份", share.detail)
        assertEquals("不花钱", share.amount)
    }

    @Test
    fun `L2 the security page titles it cash dividend with a plus amount and no quantity`() {
        val (s, id) = runBlocking {
            val s = security(portfolio())
            buy(s)
            s to dividend(s, "30")
        }
        val ui = securityUi(s)
        val row = ui.trades.single { it.tradeId == id }

        assertEquals("现金分红", row.title)
        assertEquals("+¥30.00", row.amount.text)
        assertEquals("", row.detail)
        assertEquals("975.00", ui.netInvested)
        assertEquals("+30.00", ui.realized.text)
        assertEquals("100", ui.quantity)
    }

    @Test
    fun `L3 closed rows say last dividend only when the security was never sold`() {
        val ids = runBlocking {
            val p = portfolio()
            val only = security(p, "只有分红")
            dividend(only, "8", "2026-12-03 10:00")
            val sold = security(p, "卖光了")
            buy(sold)
            sell(sold, "100", "12", "2026-12-02 10:00")
            dividend(sold, "3", "2026-12-04 10:00")
            Triple(p, only, sold)
        }
        val (p, only, sold) = ids
        val closed = portfolioUi(p).closed.associateBy { it.securityId }

        assertEquals("最后分红 12月3日", closed.getValue(only).lastSell)
        assertEquals("最后卖出 12月2日", closed.getValue(sold).lastSell)
        val page = securityUi(only)
        assertFalse(page.failed)
        assertEquals(listOf("+¥8.00"), page.trades.map { it.amount.text })
    }

    @Test
    fun `L4 the flow lists a cash dividend under trades and not under cash, without a realized suffix`() {
        val id = runBlocking {
            val s = security(portfolio())
            buy(s)
            transferIn("2000")
            dividend(s, "30")
        }
        val vm = InvestFlowViewModel(repo, { now }, INVEST_ZONE)
        vm.refresh()
        until("flow") { vm.state.value.loaded }
        fun trades() = vm.state.value.months.flatMap { it.items }.filterIsInstance<FlowItemUi.OfTrade>().map { it.row }

        vm.setFilter(FlowFilter.TRADES)
        val row = trades().single { it.tradeId == id }
        assertEquals("现金分红 · 组合A", row.detail)
        assertEquals("+¥30.00", row.amount)
        vm.setFilter(FlowFilter.CASH)
        assertEquals(emptyList<TradeRowUi>(), trades())
    }

    private fun number(text: String): BigDecimal =
        BigDecimal(text.replace(Regex("[^0-9.]"), "")).let { if ("−" in text) it.negate() else it }

    private fun breakdown(): CashBreakdownUi {
        val vm = InvestCashBreakdownViewModel(repo)
        vm.refresh()
        until("breakdown") { vm.state.value.loaded }
        return vm.state.value
    }

    @Test
    fun `Q1 the breakdown has a cash dividend line, zero when there is none, and principal ignores it`() {
        val s = runBlocking {
            val s = security(portfolio())
            transferIn("100")
            s
        }
        val before = breakdown()
        assertEquals("0", before.currencies.single().lines.single { it.label == "现金分红" }.amount)

        runBlocking { dividend(s, "30") }
        val after = breakdown()
        assertEquals("+30.00", after.currencies.single().lines.single { it.label == "现金分红" }.amount)
        assertEquals(BigDecimal("130.00"), number(after.currencies.single().balance).setScale(2))
        assertEquals(before.principal, after.principal)
    }

    @Test
    fun `Q2 the listed lines add up to the balance over random databases`() {
        val random = Random(1220)
        var withDividend = 0
        repeat(20) { run ->
            db.close()
            db = inMemoryDb()
            repo = InvestRepository(db, { now }, Dispatchers.Default)
            var dividends = 0L
            runBlocking {
                val s = security(portfolio())
                transferIn("${1 + random.nextInt(5000)}.${10 + random.nextInt(90)}")
                if (random.nextBoolean()) {
                    buy(s, "${1 + random.nextInt(50)}", "${1 + random.nextInt(20)}", "1")
                    if (random.nextBoolean()) sell(s, "1", "${1 + random.nextInt(20)}.5", "2026-12-05 10:00")
                }
                repeat(random.nextInt(4)) {
                    val cents = 1L + random.nextInt(100_000)
                    dividend(s, BigDecimal.valueOf(cents, 2).toPlainString())
                    dividends += cents
                }
            }
            if (dividends > 0) withDividend++
            val line = breakdown().currencies.single()
            assertEquals("run $run", number(line.balance).setScale(2), line.lines.map { number(it.amount) }.fold(BigDecimal.ZERO, BigDecimal::add).setScale(2))
            assertEquals(
                "run $run",
                BigDecimal.valueOf(dividends, 2).setScale(2),
                line.lines.filter { it.label == "现金分红" }.fold(BigDecimal.ZERO) { a, l -> a + number(l.amount) }.setScale(2),
            )
        }
        assertTrue("$withDividend", withDividend >= 5)
    }
}
