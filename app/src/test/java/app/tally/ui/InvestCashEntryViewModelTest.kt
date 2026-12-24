package app.tally.ui.invest

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** F16-2：记一笔资金页的保存、改、删，连点只写一条，过期的读取不覆盖新页。内存库，假数据，经真的仓库。 */
@RunWith(AndroidJUnit4::class)
class InvestCashEntryViewModelTest {
    private val now = at("2026-12-16 12:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)
    private val vm = InvestCashEntryViewModel(repo, { now }, ZoneId.of("Asia/Shanghai"))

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

    private fun rows() = runBlocking { repo.cashEntries() }

    private fun seedIn(amount: String = "100") = runBlocking {
        repo.saveCash(CashDraft(CashKind.IN, CNY, amount, at("2026-12-10 09:00"), "银行", "假备注"))
        rows().single().id
    }

    @Test
    fun `a valid new record is saved once and the page reports done`() {
        vm.open(1, null)
        vm.pickKind(CashKind.OUT)
        vm.pickCurrency(USDT)
        vm.setAmount("12.5")
        vm.setChannel("交易所")
        vm.save()
        until("saved") { vm.form.value.done }
        val row = rows().single()
        assertEquals(CashKind.OUT, row.kind)
        assertEquals(USDT, row.currency)
        assertEquals(1_250_000_000L, row.amountE8)
        assertEquals("交易所", row.channel)
    }

    @Test
    fun `an invalid amount shows the message, writes nothing, and lets the user try again`() {
        vm.open(1, null)
        vm.save()
        until("rejected") { vm.form.value.message != null }
        assertEquals("请填金额", vm.form.value.message)
        assertFalse(vm.form.value.done)
        assertFalse(vm.form.value.saving)
        assertTrue(rows().isEmpty())
        vm.setAmount("0")
        vm.save()
        until("rejected again") { vm.form.value.message == "金额要大于 0" }
        assertTrue(rows().isEmpty())
    }

    @Test
    fun `tapping save twice while it is saving writes one record`() {
        vm.open(1, null)
        vm.setAmount("5")
        vm.save()
        vm.save()
        until("saved") { vm.form.value.done }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals(1, rows().size)
    }

    @Test
    fun `editing loads the old values, and saving replaces that record instead of adding one`() {
        val id = seedIn("100")
        vm.open(1, id)
        until("loaded") { vm.form.value.loaded }
        assertEquals("100.00", vm.form.value.amount)
        assertEquals("银行", vm.form.value.channel)
        vm.setAmount("250")
        vm.save()
        until("saved") { vm.form.value.done }
        val row = rows().single()
        assertEquals(id, row.id)
        assertEquals(25_000_000_000L, row.amountE8)
    }

    @Test
    fun `delete asks first, and only the confirmed delete removes the record`() {
        val id = seedIn()
        vm.open(1, id)
        until("loaded") { vm.form.value.loaded }
        vm.requestDelete()
        assertTrue(vm.form.value.confirmDelete)
        vm.cancelDelete()
        assertFalse(vm.form.value.confirmDelete)
        assertEquals(1, rows().size)
        vm.requestDelete()
        vm.confirmDelete()
        until("deleted") { vm.form.value.done }
        assertTrue(rows().isEmpty())
    }

    @Test
    fun `a new record has nothing to delete`() {
        vm.open(1, null)
        vm.requestDelete()
        assertFalse(vm.form.value.confirmDelete)
        vm.confirmDelete()
        assertFalse(vm.form.value.done)
    }

    @Test
    fun `opening a record that is gone says so and cannot be saved`() {
        vm.open(1, 999)
        until("message") { vm.form.value.message != null }
        assertEquals("这条资金记录已经不在了", vm.form.value.message)
        assertFalse(vm.form.value.canSave)
        vm.save()
        assertTrue(rows().isEmpty())
    }

    @Test
    fun `a late read for an old page does not overwrite the page that replaced it`() {
        val id = seedIn("100")
        vm.open(1, id)
        vm.open(2, null)
        until("session two settled") { vm.form.value.session == 2 }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertNull(vm.form.value.editingId)
        assertEquals("", vm.form.value.amount)
        assertEquals(2, vm.form.value.session)
    }

    @Test
    fun `the preview line uses the records already saved`() {
        runBlocking { repo.saveCash(CashDraft(CashKind.OPENING, CNY, "1000", at("2026-12-01 09:00"), "", "")) }
        vm.open(1, null)
        until("existing loaded") { vm.form.value.existing.isNotEmpty() }
        vm.pickKind(CashKind.OPENING)
        vm.setAmount("400")
        assertTrue(vm.form.value.effectLine, vm.form.value.effectLine!!.contains("−600.00") && vm.form.value.effectLine!!.contains("不再计入"))
    }
}
