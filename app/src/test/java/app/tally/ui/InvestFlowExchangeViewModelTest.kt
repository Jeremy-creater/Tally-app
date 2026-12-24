package app.tally.ui.invest

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.at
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

/** 兑换自动出现在流水的“全部”和“资金”里，一笔兑换一张卡；人民币那一侧是银行卡不显示（PRD F16-7）。内存库，假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestFlowExchangeViewModelTest {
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

    private fun flow(): InvestFlowViewModel {
        val vm = InvestFlowViewModel(repo, { now }, zone)
        vm.refresh()
        until("flow loaded") { vm.state.value.loaded }
        return vm
    }

    private fun exchangeRows(vm: InvestFlowViewModel) =
        vm.state.value.months.flatMap { it.items }.filterIsInstance<FlowItemUi.OfExchange>().map { it.row }

    private fun saveNineThousand() = runBlocking {
        repo.saveExchange(ExchangeDraft(CNY, USDT, "9000", "1234.56781234", at("2026-09-24 10:00"), "TIGA-safe", ""))
        repo.exchanges().single().id
    }

    @Test
    fun `yuan into USDT shows up in the flow as one card with only a transfer-in line`() {
        val id = saveNineThousand()
        val vm = flow()
        assertTrue(vm.state.value.hasCash) // 有兑换就有资金筛选
        val row = exchangeRows(vm).single()
        assertEquals(id, row.exchangeId)
        assertEquals("换入 USDT", row.title)
        assertEquals(ExchangeFlowKind.IN, row.kind) // 人民币是银行卡，只显示转入 USDT
        assertEquals("+₮1,234.56781234", row.amount)
        assertTrue(row.sub, row.sub.contains("9月24日") && row.sub.contains("TIGA-safe"))
        assertEquals("汇率 7.290 · 花费 ¥9,000.00", row.detail)
        assertEquals("exchange-$id", FlowItemUi.OfExchange(row).key)
        assertEquals("2026年9月", vm.state.value.months.single().title)
    }

    @Test
    fun `USDT back into yuan is a transfer out with the yuan received, and two non-yuan currencies show the amount out in the detail`() {
        runBlocking {
            repo.saveExchange(ExchangeDraft(USDT, CNY, "100", "700", at("2026-09-24 10:00"), "", ""))
            repo.saveExchange(ExchangeDraft(USDT, app.tally.core.invest.InvestCurrency.USD, "100", "100", at("2026-09-23 10:00"), "", ""))
        }
        val rows = exchangeRows(flow())
        val back = rows.first { it.title == "换出 USDT" }
        assertEquals(ExchangeFlowKind.OUT, back.kind)
        assertEquals("−₮100.00", back.amount)
        assertEquals("汇率 7.000 · 拿回 ¥700.00", back.detail)
        val both = rows.first { it.title == "USDT → 美元" }
        assertEquals(ExchangeFlowKind.SWAP, both.kind)
        assertEquals("+$100.00", both.amount)
        assertEquals("转出 −₮100.00 · 汇率 1.0000", both.detail)
    }

    @Test
    fun `the cash filter lists exchanges with cash records, the trades filter does not`() {
        saveNineThousand()
        runBlocking { repo.saveCash(CashDraft(CashKind.IN, CNY, "130000", at("2026-09-01 09:00"), "", "")) }
        val vm = flow()
        assertEquals(2, vm.state.value.months.sumOf { it.items.size })

        vm.setFilter(FlowFilter.CASH)
        assertEquals(2, vm.state.value.months.sumOf { it.items.size })
        assertEquals(1, exchangeRows(vm).size)

        vm.setFilter(FlowFilter.TRADES)
        assertEquals(0, exchangeRows(vm).size)
        assertTrue(vm.state.value.months.isEmpty())
    }

    @Test
    fun `an exchange, a cash record and an exchange from another month are ordered newest first and counted`() {
        runBlocking {
            repo.saveExchange(ExchangeDraft(CNY, USDT, "100", "14", at("2026-08-10 10:00"), "", ""))
            repo.saveExchange(ExchangeDraft(CNY, USDT, "200", "28", at("2026-09-23 10:00"), "", ""))
            repo.saveCash(CashDraft(CashKind.IN, CNY, "1000", at("2026-09-24 10:00"), "", ""))
        }
        val vm = flow()
        val months = vm.state.value.months
        assertEquals(listOf("2026年9月", "2026年8月"), months.map { it.title })
        assertEquals(listOf("c", "exchange-"), months[0].items.map { it.key.take(if (it is FlowItemUi.OfCash) 1 else 9) })
        assertEquals("2 笔", months[0].count)
        assertEquals("1 笔", months[1].count)
    }

    @Test
    fun `deleting the exchange takes it out of the flow and the cash filter goes away with it`() {
        val id = saveNineThousand()
        val vm = flow()
        runBlocking { repo.deleteExchange(id) }
        vm.refresh()
        until("exchange gone") { !vm.state.value.hasCash }
        assertFalse(vm.state.value.hasCash)
        assertEquals(0, exchangeRows(vm).size)
    }
}
