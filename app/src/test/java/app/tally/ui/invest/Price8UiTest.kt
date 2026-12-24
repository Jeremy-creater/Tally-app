package app.tally.ui.invest

import android.os.Looper
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.TradeType
import app.tally.data.invest.at
import app.tally.ui.theme.TallyTheme
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** F12-12：记一笔、批量现价、识别核对页收 8 位小数。内存库、真仓库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2000dp")
class Price8UiTest {
    @get:Rule
    val rule = createComposeRule()

    private val ledger = ScanLedger()
    private val entry = InvestTradeEntryViewModel(ledger.repo, { ledger.now }, ledger.zone)
    private var session = 0

    @After
    fun close() = ledger.close()

    private fun security(): Long = ledger.security(ledger.portfolio(), "示例基金", "159002")

    private fun trades() = runBlocking { ledger.db.investDao().allTrades() }

    private fun until(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out: $what" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    private fun open(tradeId: Long? = null) {
        entry.open(++session, tradeId)
        until("loaded") { entry.state.value.loaded }
    }

    private fun type(field: TradeField, text: String) {
        entry.focus(field)
        text.forEach { entry.key(it.toString()) }
    }

    private fun save(): Boolean {
        var saved = false
        entry.save { saved = true }
        until("save finished") { saved || entry.state.value.run { !saving && (fieldErrors.isNotEmpty() || message != null) } }
        return saved
    }

    private fun buy(price: String): Boolean {
        val s = security()
        open()
        entry.pickSecurity(s)
        type(TradeField.QUANTITY, "1000000")
        type(TradeField.PRICE, price)
        return save()
    }

    // U1
    @Test
    fun `U1 a manual buy stores the 8 decimal price`() {
        assertTrue("${entry.state.value.fieldErrors}", buy("0.01234567"))
        val t = trades().single()
        assertEquals(1_234_567L, t.priceE8)
        assertEquals(1_234_567L, t.gross)
    }

    // U2
    @Test
    fun `U2 editing that trade and saving leaves it as it was`() {
        assertTrue("${entry.state.value.fieldErrors}", buy("0.01234567"))
        val before = trades().single()
        open(before.id)
        assertEquals("0.01234567", entry.state.value.price)
        assertTrue(save())
        assertEquals(before, trades().single())
    }

    // U3
    @Test
    fun `U3 a batch price of one hundred millionth is stored`() {
        val s = security()
        ledger.trade(s, TradeType.BUY, "100", "1", "2026-03-02 09:00")
        val vm = InvestPriceBatchViewModel(ledger.repo)
        vm.open(1)
        until("rows") { vm.state.value.rows.isNotEmpty() }
        vm.focus(s)
        "0.00000001".forEach { vm.key(it.toString()) }
        vm.save()
        until("save finished") { vm.state.value.done || vm.state.value.errors.isNotEmpty() || vm.state.value.message != null }
        assertEquals(listOf(1L), runBlocking { ledger.db.investDao().allPrices().map { it.priceE8 } })
    }

    // U4
    @Test
    fun `U4 the scan review shows and saves all 8 decimals`() {
        val p = ledger.withDefaults(ledger.portfolio("人民币组", CNY))
        ledger.security(p, "示例基金", "159002")
        val scan = FakeScan(
            FakePages.records("示例基金", FakePages.Record("2026-03-09", "0.01234567", "12,345.67", "1000000", "0")),
        )
        val vm = InvestScanViewModel(ledger.repo, { ledger.now }, ledger.zone, scan.engine)
        vm.start(1, scan.images)
        awaitMain("recognised") { vm.state.value.phase == ScanPhase.REVIEW }
        val row = vm.state.value.rows.single()
        assertTrue(row.detail, "× 0.01234567" in row.detail)
        vm.save()
        awaitMain("saved") { !vm.state.value.saving }
        val t = trades().single()
        assertEquals(1_234_567L, t.priceE8)
        assertEquals(at("2026-03-09 10:10"), t.occurredAt)
    }

    // U5
    @Test
    fun `U5 nine decimals are refused with the 8 decimal message`() {
        assertTrue(!buy("0.000000001"))
        assertEquals("价格最多 8 位小数", entry.state.value.fieldErrors[TradeField.PRICE])
        assertTrue(trades().isEmpty())
    }

    // U9
    @Test
    fun `U9 the opening unit price hint says 8 decimals`() {
        security()
        val s = 1
        rule.setContent { TallyTheme { InvestTradeEntryScreen(entry, session = s, onDone = {}) } }
        rule.waitUntil("loaded", 10_000) { rule.waitForIdle(); entry.state.value.loaded }
        entry.pickType(TradeType.OPENING)
        rule.waitForIdle()
        val found = rule.onAllNodes(hasText("每份的成本价，最多 8 位小数", substring = true), useUnmergedTree = true)
        assertEquals(1, found.fetchSemanticsNodes().size)
    }
}
