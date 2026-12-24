package app.tally.ui.invest

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.TradeType
import app.tally.data.invest.at
import app.tally.ui.theme.TallyTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** F20-23：组合设的默认手续费和时间在核对页、修改页和账本里一致。识别引擎是假的，其余是真的。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2000dp")
class InvestScanEtfDefaultsTest {
    @get:Rule
    val rule = createComposeRule()

    private val ledger = ScanLedger()
    private lateinit var vm: InvestScanViewModel

    @After
    fun close() = ledger.close()

    /** 图上没有手续费，时间看不清。 */
    private val noTime = FakePages.buyEtf.copy(time = "看不清")

    private fun show(scan: FakeScan) {
        vm = InvestScanViewModel(ledger.repo, { ledger.now }, ledger.zone, scan.engine)
        vm.start(1, scan.images)
        rule.setContent { TallyTheme { InvestScanScreen(vm, onClose = {}, onManual = {}) } }
        until("recognised") { vm.state.value.phase == ScanPhase.REVIEW }
    }

    private fun until(what: String, condition: () -> Boolean) {
        rule.waitUntil(what, 10_000) { rule.waitForIdle(); condition() }
    }

    private fun see(text: String) =
        assertEquals("应有“$text”", 1, rule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size)

    private fun click(text: String) {
        rule.onNode(hasText(text)).performClick()
        rule.waitForIdle()
    }

    private fun save() {
        vm.save()
        until("saved") { vm.state.value.phase == ScanPhase.DONE }
    }

    private val row get() = vm.state.value.rows.single()

    @Test
    fun `E13 the list shows the defaults and saving writes exactly them`() {
        val s = ledger.security(ledger.withDefaults(ledger.portfolio()))
        show(FakeScan(FakePages.fills(noTime)))
        see("¥750.20")
        see("300 × 2.500 · 含手续费 0.20")
        see("4月7日 10:10")
        see("图上没时间")

        save()

        assertEquals(listOf("$s|BUY|${at("2026-04-07 10:10")}|30000000000|250000000|20|75000"), ledger.trades())
    }

    @Test
    fun `E9 the time picker starts from ten past ten`() {
        ledger.security(ledger.withDefaults(ledger.portfolio()))
        show(FakeScan(FakePages.fills(noTime)))
        rule.onNode(hasTestTag(investScanRowTag(0))).performScrollTo().performClick()
        rule.waitForIdle()
        see("0.20")

        rule.onNode(hasTestTag(INVEST_SCAN_TIME_TAG)).performScrollTo().performClick()
        rule.waitForIdle()
        click("确定") // 日期
        click("确定") // 钟点

        assertEquals("2026-04-07 10:10", row.fullTime)
    }

    @Test
    fun `E5 switching to dividend and back restores the default`() {
        ledger.security(ledger.withDefaults(ledger.portfolio()))
        show(FakeScan(FakePages.fills(noTime)))
        val id = row.id

        vm.setType(id, TradeType.DIVIDEND)
        assertEquals("", row.result.fee)
        vm.setType(id, TradeType.BUY)

        assertEquals("0.20", row.result.fee)
        assertEquals(75_020L, row.result.totalMinor)
    }

    @Test
    fun `E8 E4 matching another security moves the default, a cleared fee stays cleared`() {
        val etf = ledger.security(ledger.withDefaults(ledger.portfolio()))
        val stock = ledger.security(ledger.portfolio("股票组合"), "示例股票", "600001")
        show(FakeScan(FakePages.fills(noTime)))
        val id = row.id

        vm.pickSecurity(id, stock)
        assertEquals(listOf("", "2026-04-07 12:00"), listOf(row.result.fee, row.fullTime))
        vm.pickSecurity(id, etf)
        assertEquals(listOf("0.20", "2026-04-07 10:10"), listOf(row.result.fee, row.fullTime))
        vm.setFee(id, "")
        vm.pickSecurity(id, stock)
        vm.pickSecurity(id, etf)
        assertEquals(listOf("", 75_000L), listOf(row.result.fee, row.result.totalMinor))

        save()

        assertEquals(listOf("$etf|BUY|${at("2026-04-07 10:10")}|30000000000|250000000|0|75000"), ledger.trades())
    }

    @Test
    fun `R4 the list says the fee is the default one`() {
        ledger.security(ledger.withDefaults(ledger.portfolio()))
        show(FakeScan(FakePages.fills(noTime)))
        see("手续费按默认")
    }

    @Test
    fun `R5 trying dividend and going back keeps a typed fee`() {
        ledger.security(ledger.withDefaults(ledger.portfolio()))
        show(FakeScan(FakePages.fills(noTime)))
        rule.runOnIdle {
            vm.setFee(row.id, "5")
            vm.setType(row.id, TradeType.DIVIDEND)
            vm.setType(row.id, TradeType.BUY)
        }
        rule.waitForIdle()
        assertEquals("5", row.result.fee)
    }
}
