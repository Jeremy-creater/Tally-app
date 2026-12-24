package app.tally.ui.invest

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** F16-3：兑换自动计入资金——面板里“保存后”说的是两边现金各变多少；改旧记录只改备注，金额和现金不变。内存库，假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestExchangeCashEffectViewModelTest {
    private val now = at("2026-12-16 12:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)
    private val vm = InvestExchangeViewModel(repo, { now }, ZoneId.of("Asia/Shanghai"))
    private var session = 0

    @After
    fun close() = db.close()

    /** 读写在别的线程上跑：一边放主线程的消息，一边等条件成立（最多 10 秒）。 */
    private fun until(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out: $what" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    private fun type(text: String, side: ExchangeSide) {
        vm.focus(side)
        for (c in text) vm.key(c.toString())
    }

    @Test
    fun `the preview for yuan into USDT says USDT cash goes up and the yuan spent counts as net inflow`() {
        vm.open(++session, null)
        type("9000", ExchangeSide.FROM)
        type("1234.56781234", ExchangeSide.TO)
        assertEquals(listOf("USDT现金 +1,234.56781234，净转入 +9,000.00（人民币）"), vm.form.value.effectLines)
    }

    @Test
    fun `the preview for USDT back into yuan and for two non-yuan currencies`() {
        vm.open(++session, null)
        vm.pickCurrency(ExchangeSide.FROM, USDT)
        vm.pickCurrency(ExchangeSide.TO, CNY)
        type("100", ExchangeSide.FROM)
        type("700", ExchangeSide.TO)
        assertEquals(listOf("USDT现金 −100.00，净转入 −700.00（人民币）"), vm.form.value.effectLines)
        vm.pickCurrency(ExchangeSide.TO, app.tally.core.invest.InvestCurrency.USD)
        assertEquals(listOf("USDT现金 −100.00", "美元现金 +700.00"), vm.form.value.effectLines)
    }

    @Test
    fun `the preview is empty until both amounts make a valid exchange`() {
        vm.open(++session, null)
        assertEquals(emptyList<String>(), vm.form.value.effectLines)
        type("9000", ExchangeSide.FROM)
        assertEquals(emptyList<String>(), vm.form.value.effectLines)
    }

    @Test
    fun `a saved exchange moves cash, and editing only the note leaves amounts and cash alone`() = runBlocking {
        val r = repo.saveExchange(ExchangeDraft(CNY, USDT, "700", "100", at("2026-12-01 09:00"), "", ""))
        val id = (r as app.tally.data.invest.ExchangeSaveResult.Saved).id
        val bookBefore = repo.snapshot().cashBook()
        assertEquals(100L * 100_000_000, bookBefore.lines.first { it.currency == USDT }.exchangeInE8)
        vm.open(++session, id)
        until("form loaded") { vm.form.value.loaded }
        vm.setNote("只改备注")
        vm.save()
        until("saved") { vm.form.value.done }
        assertEquals("只改备注", repo.exchanges().first { it.id == id }.note)
        assertEquals(bookBefore, repo.snapshot().cashBook())
    }

    @Test
    fun `swap exchanges the two currencies and the two amounts`() {
        vm.open(++session, null)
        type("700", ExchangeSide.FROM)
        type("100", ExchangeSide.TO)
        vm.swap()
        assertEquals(USDT to CNY, vm.form.value.from to vm.form.value.to)
        assertEquals("100" to "700", vm.form.value.fromAmount to vm.form.value.toAmount)
    }

    @Test
    fun `the list has no notice about old exchanges and every old-flag exchange already counts as cash`() {
        runBlocking {
            repo.saveExchange(ExchangeDraft(CNY, USDT, "80000", "11111.22223333", at("2026-11-01 10:00"), "", "", fromExternal = true, toExternal = true))
        }
        vm.refresh()
        until("loaded") { vm.list.value.loaded }
        val usdt = runBlocking { repo.snapshot() }.cashBook().lines.first { it.currency == USDT }
        assertEquals(1_111_122_223_333L, usdt.exchangeInE8)
    }
}
