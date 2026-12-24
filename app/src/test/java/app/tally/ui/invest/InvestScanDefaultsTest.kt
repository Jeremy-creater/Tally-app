package app.tally.ui.invest

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.scan.ScanDefaults
import app.tally.data.invest.at
import app.tally.ui.theme.TallyTheme
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** F20-23：组合的默认值从账本一路传到核对页、修改页和保存结果。识别引擎是假的，其余是真的。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2000dp")
class InvestScanDefaultsTest {
    @get:Rule
    val rule = createComposeRule()

    private val ledger = ScanLedger()
    private lateinit var vm: InvestScanViewModel

    @After
    fun close() = ledger.close()

    /** 图上没有手续费，时间看不清。 */
    private val bare = FakePages.buyEtf.copy(name = "示例股票600001", time = "看不清")

    private fun portfolio(defaults: ScanDefaults? = null): Long = ledger.portfolio("个股组合").also { id ->
        if (defaults != null) runBlocking { ledger.repo.setScanDefaults(id, defaults) }
    }

    private fun stock(portfolioId: Long) = ledger.security(portfolioId, "示例股票", "600001")

    private val usual = ScanDefaults(37, LocalTime.of(9, 45))

    private fun show() {
        val scan = FakeScan(FakePages.fills(bare))
        vm = InvestScanViewModel(ledger.repo, { ledger.now }, ledger.zone, scan.engine)
        vm.start(1, scan.images)
        rule.setContent { TallyTheme { InvestScanScreen(vm, onClose = {}, onManual = {}) } }
        until("recognised") { vm.state.value.phase == ScanPhase.REVIEW }
    }

    private fun until(what: String, condition: () -> Boolean) {
        rule.waitUntil(what, 10_000) { rule.waitForIdle(); condition() }
    }

    private fun count(text: String) = rule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun see(text: String) = assertEquals("应有“$text”", 1, count(text))
    private fun dontSee(text: String) = assertEquals("不应有“$text”", 0, count(text))

    private fun click(text: String) {
        rule.onNode(hasText(text)).performClick()
        rule.waitForIdle()
    }

    private fun save() {
        vm.save()
        until("saved") { vm.state.value.phase == ScanPhase.DONE }
    }

    private val row get() = vm.state.value.rows.single()

    private fun acceptTimePicker() {
        rule.onNode(hasTestTag(investScanRowTag(0))).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNode(hasTestTag(INVEST_SCAN_TIME_TAG)).performScrollTo().performClick()
        rule.waitForIdle()
        click("确定") // 日期
        click("确定") // 钟点
    }

    @Test
    fun `F1 without defaults nothing is filled in and noon is saved`() {
        val s = stock(portfolio())
        show()
        see("¥750.00")
        see("4月7日 12:00")
        see("图上没时间")
        dontSee("手续费按默认")

        save()

        assertEquals(listOf("$s|BUY|${at("2026-04-07 12:00")}|30000000000|250000000|0|75000"), ledger.trades())
    }

    @Test
    fun `F2 the portfolio defaults are shown and saved`() {
        val s = stock(portfolio(usual))
        show()
        see("¥750.37")
        see("300 × 2.50 · 含手续费 0.37")
        see("4月7日 09:45")
        see("手续费按默认")

        save()

        assertEquals(listOf("$s|BUY|${at("2026-04-07 09:45")}|30000000000|250000000|37|75000"), ledger.trades())
    }

    @Test
    fun `F3 a new security gets the defaults once its portfolio is picked`() {
        val p = portfolio(usual)
        show()
        assertEquals(listOf("", "2026-04-07 12:00"), listOf(row.result.fee, row.fullTime))

        rule.runOnIdle { vm.pickPortfolio(row.id, p) }
        rule.waitForIdle()
        assertEquals(listOf("0.37", "2026-04-07 09:45"), listOf(row.result.fee, row.fullTime))

        save()

        val trade = ledger.trades().single().substringAfter('|')
        assertEquals("BUY|${at("2026-04-07 09:45")}|30000000000|250000000|37|75000", trade)
    }

    @Test
    fun `F4 the time picker starts from the default time`() {
        stock(portfolio(usual))
        show()
        acceptTimePicker()
        assertEquals("2026-04-07 09:45", row.fullTime)
    }

    @Test
    fun `F4 the time picker starts from noon without a default time`() {
        stock(portfolio())
        show()
        acceptTimePicker()
        assertEquals("2026-04-07 12:00", row.fullTime)
    }
}
