package app.tally.ui.invest

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.Tone
import app.tally.core.invest.TradeType.BUY
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.at
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.savedId
import app.tally.data.invest.setBase
import java.time.Duration
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** PRD F18-2：总览卡片上“汇兑盈亏”的文字和颜色。内存库，假数据，经真的仓库写入。 */
@RunWith(AndroidJUnit4::class)
class InvestOverviewFxViewModelTest {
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

    /** 场景 F：人民币 700 换 100 USDT。 */
    private fun sceneF() = runBlocking {
        setBase(db, "CNY")
        repo.saveExchange(ExchangeDraft(CNY, USDT, "700", "100", at("2026-12-05 09:00"), "", ""))
    }

    private fun rate(e6: Long) = runBlocking { repo.setRate(USDT, e6) }

    /** 重读，等总资产变成 [total]（说明读到的是新汇率）。 */
    private fun InvestOverviewViewModel.reload(total: String): InvestOverviewUi {
        refresh()
        until("total $total") { state.value.total == total }
        return state.value
    }

    private fun viewModel() = InvestOverviewViewModel(repo, { now }, zone)

    @Test
    fun `exchange gain is signed and coloured for a rise, a fall and no change`() {
        sceneF()
        val vm = viewModel()
        for ((e6, total, expected) in listOf(
            Triple(7_200_000L, "¥720.00", SignedText("+20.00", Tone.UP)),
            Triple(6_800_000L, "¥680.00", SignedText("−20.00", Tone.DOWN)),
            Triple(7_000_000L, "¥700.00", SignedText("0.00", Tone.FLAT)),
        )) {
            rate(e6)
            assertEquals(expected, vm.reload(total).cash!!.fx)
        }
    }

    @Test
    fun `changing the reference rate recomputes it, changing back restores it, and nothing new is stored`() {
        sceneF()
        val vm = viewModel()
        rate(7_000_000)
        assertEquals("0.00", vm.reload("¥700.00").cash!!.fx.text)
        rate(7_200_000)
        assertEquals("+20.00", vm.reload("¥720.00").cash!!.fx.text)
        rate(7_000_000)
        assertEquals("0.00", vm.reload("¥700.00").cash!!.fx.text)
        assertEquals(1, runBlocking { repo.snapshot() }.exchanges.size)
    }

    @Test
    fun `without any funds there is no cash content at all`() {
        runBlocking {
            setBase(db, "CNY")
            repo.setRate(USDT, 7_200_000)
            val s = okId(repo.createSecurity(okId(repo.createPortfolio("组合C", USDT)), "测试币"))
            savedId(repo.saveTrade(draft(BUY, s, "1", "50", time = "2026-12-06 09:00")))
        }
        val vm = viewModel()
        vm.refresh()
        until("loaded") { vm.state.value.loaded }
        assertFalse(vm.state.value.failed)
        assertNull(vm.state.value.cash)
    }

    @Test
    fun `the exchange gain is only the currency part of the total gain`() {
        sceneF()
        runBlocking {
            val s = okId(repo.createSecurity(okId(repo.createPortfolio("组合C", USDT)), "测试币"))
            savedId(repo.saveTrade(draft(BUY, s, "1", "50", time = "2026-12-06 09:00")))
            priceId(repo.enterPrice(s, 6_000_000_000))
        }
        rate(7_200_000)
        val vm = viewModel()
        vm.refresh()
        until("loaded") { vm.state.value.loaded }
        assertEquals(SignedText("+20.00", Tone.UP), vm.state.value.cash!!.fx)
        assertEquals(SignedText("+92.00", Tone.UP), vm.state.value.heroStats.single { it.label == "总盈亏" }.value)
    }
}
