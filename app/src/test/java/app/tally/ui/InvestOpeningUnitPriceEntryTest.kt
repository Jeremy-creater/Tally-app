package app.tally.ui.invest

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashLedger
import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.PriceParser
import app.tally.core.invest.QuantityParser
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeDraftResult
import app.tally.core.invest.TradeDraftValidator
import app.tally.core.invest.TradeType
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.at
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.time.Duration
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * F14-7：期初页默认按成本价（单价）填，可切到按总额填；提示手续费可能已含在成本价里；预览多一行“现金 −…”。
 * 内存库，假数据，经真的仓库。
 */
@RunWith(AndroidJUnit4::class)
class InvestOpeningUnitPriceEntryTest {
    private val now = at("2026-12-11 10:30")
    private val jan1 = at("2026-01-01 00:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)
    private val vm = InvestTradeEntryViewModel(repo, { now }, ZoneId.of("Asia/Shanghai"))
    private var session = 0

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

    private fun seed(currency: InvestCurrency = CNY): Long = runBlocking {
        val p = okId(repo.createPortfolio("假组合", currency))
        okId(repo.createSecurity(p, "假ETF", "510300"))
    }

    private fun storeOpening(securityId: Long, qty: String, gross: String, fee: String, note: String = ""): Long = runBlocking {
        savedId(repo.saveTrade(TradeDraft(TradeType.OPENING, securityId, qty, "", fee, jan1, note, gross = gross)))
    }

    private fun trades() = runBlocking {
        db.openHelper.readableDatabase.query("SELECT id FROM invest_trade ORDER BY id").use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }.map { checkNotNull(repo.trade(it)) }
    }

    /** 新开一页：选好标的和期初，等读完。 */
    private fun newOpening(securityId: Long) {
        vm.open(++session, null)
        until("loaded") { vm.state.value.loaded }
        vm.pickSecurity(securityId)
        vm.pickType(TradeType.OPENING)
    }

    private fun type(field: TradeField, text: String) {
        vm.focus(field)
        text.forEach { vm.key(it.toString()) }
    }

    private fun saveAndWait(): Boolean {
        var saved = false
        vm.save { saved = true }
        until("save finished") { saved || vm.state.value.run { !saving && (fieldErrors.isNotEmpty() || message != null || timeError != null) } }
        return saved
    }

    // ---------- WI3-01 ----------

    @Test
    fun `WI3-01 a new opening defaults to unit-price mode`() {
        newOpening(seed())
        val st = vm.state.value
        assertTrue(st.openingByUnitPrice)
        assertEquals(listOf(TradeField.QUANTITY, TradeField.PRICE, TradeField.FEE), st.fields)
        assertTrue(st.draft().openingByUnitPrice)
        vm.focus(TradeField.QUANTITY)
        vm.next()
        assertEquals(TradeField.PRICE, vm.state.value.field)
        vm.next()
        assertEquals(TradeField.FEE, vm.state.value.field)
        vm.next()
        assertEquals(TradeField.QUANTITY, vm.state.value.field)
    }

    // ---------- WI3-02 ----------

    @Test
    fun `WI3-02 switching modes keeps typed numbers, moves focus to quantity and recomputes the total`() {
        newOpening(seed())
        type(TradeField.QUANTITY, "100")
        type(TradeField.PRICE, "30")
        type(TradeField.FEE, "5")
        vm.focus(TradeField.PRICE)
        assertEquals(300_500L, vm.state.value.total)

        vm.pickOpeningMode(false)
        var st = vm.state.value
        assertFalse(st.openingByUnitPrice)
        assertEquals(listOf(TradeField.QUANTITY, TradeField.COST, TradeField.FEE), st.fields)
        assertEquals(TradeField.QUANTITY, st.field)
        assertEquals("100", st.quantity)
        assertEquals("5", st.fee)
        assertEquals("30", st.price)
        assertNull(st.total) // 总额还没填

        type(TradeField.COST, "3000")
        st = vm.state.value
        assertEquals(300_500L, st.total)
        assertTrue(st.cashLine!!.contains("现金 −¥3,005.00"))

        vm.pickOpeningMode(true)
        st = vm.state.value
        assertTrue(st.openingByUnitPrice)
        assertEquals(listOf(TradeField.QUANTITY, TradeField.PRICE, TradeField.FEE), st.fields)
        assertEquals("30", st.price)
        assertEquals("3000", st.cost)
        assertEquals("100", st.quantity)
        assertEquals("5", st.fee)
        assertEquals(300_500L, st.total)

        // 价格改了，合计跟着价格走，不用总额
        type(TradeField.PRICE, "1")
        assertEquals("301", vm.state.value.price)
        assertEquals(3_010_500L, vm.state.value.total)
    }

    // ---------- WI3-03 / WI3-13 / note ----------

    @Test
    fun `WI3-03 a unit-mode save writes one row with the rounded cost`() {
        val s = seed()
        newOpening(s)
        type(TradeField.QUANTITY, "100")
        type(TradeField.PRICE, "30")
        type(TradeField.FEE, "5")
        assertTrue(saveAndWait())
        val row = trades().single()
        assertEquals(TradeType.OPENING, row.type)
        assertEquals(s, row.securityId)
        assertEquals(10_000_000_000L, row.qtyE8)
        assertEquals(300_000L, row.gross)
        assertEquals(500L, row.fee)
        assertEquals(3_000_000_000L, row.priceE8)
    }

    @Test
    fun `WI3-03b unit price with many decimals rounds the cost to cents half up`() {
        val s = seed()
        newOpening(s)
        type(TradeField.QUANTITY, "3")
        type(TradeField.PRICE, "3.335")
        assertTrue(saveAndWait())
        // 3 × 3.335 = 10.005 → 半入到分 10.01
        assertEquals(1_001L, trades().single().gross)
    }

    @Test
    fun `WI3-15 unit mode with a note saves the note exactly with fee zero and the computed cost, then a note-only edit changes only the note`() {
        val s = seed()
        val note = "累计手续费 1.20，已含在成本价里"
        newOpening(s)
        vm.setNote(note)
        type(TradeField.QUANTITY, "100")
        type(TradeField.PRICE, "30")
        assertTrue(vm.state.value.cashLine!!.contains("现金 −¥3,000.00"))
        assertEquals(300_000L, vm.state.value.total)
        assertTrue(saveAndWait())
        val before = trades().single()
        assertEquals(note, before.note)
        assertEquals(0L, before.fee)
        assertEquals(300_000L, before.gross)

        vm.open(++session, before.id)
        until("edit loaded") { vm.state.value.loaded && vm.state.value.editingId == before.id }
        vm.setNote("改过的备注")
        assertTrue(saveAndWait())
        val after = trades().single()
        assertEquals(before.copy(note = "改过的备注"), after)
    }

    @Test
    fun `WI3-13 two rapid saves in unit mode record one row`() {
        val s = seed()
        newOpening(s)
        type(TradeField.QUANTITY, "100")
        type(TradeField.PRICE, "30")
        var saved = 0
        vm.save { saved++ }
        vm.save { saved++ }
        until("saved") { saved >= 1 }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals(1, trades().size)
    }

    // ---------- WI3-04 / 05 / 06 ----------

    @Test
    fun `WI3-04 a total-mode save still stores the entered cost`() {
        val s = seed()
        newOpening(s)
        vm.pickOpeningMode(false)
        type(TradeField.QUANTITY, "100")
        type(TradeField.COST, "1000")
        type(TradeField.FEE, "5")
        assertTrue(saveAndWait())
        val row = trades().single()
        assertEquals(100_000L, row.gross)
        assertEquals(500L, row.fee)
        assertEquals(1_000_000_000L, row.priceE8)
    }

    @Test
    fun `WI3-05 an amount error from unit mode lands on the price row and releases the save guard`() {
        newOpening(seed())
        type(TradeField.QUANTITY, "0.001")
        type(TradeField.PRICE, "0.01")
        assertFalse(saveAndWait())
        val st = vm.state.value
        assertEquals("成交额不到 0.01", st.fieldErrors[TradeField.PRICE])
        assertFalse(TradeField.COST in st.fieldErrors)
        assertFalse(st.saving)
        assertTrue(trades().isEmpty())
    }

    @Test
    fun `WI3-06 a total-mode cost error still lands on the cost row`() {
        newOpening(seed())
        vm.pickOpeningMode(false)
        type(TradeField.QUANTITY, "100")
        assertFalse(saveAndWait())
        val st = vm.state.value
        assertEquals("请填成本", st.fieldErrors[TradeField.COST])
        assertFalse(TradeField.PRICE in st.fieldErrors)
    }

    // ---------- WI3-07 / 08 / 09 ----------

    @Test
    fun `WI3-07 the preview shows the cash that will be deducted on its own line`() {
        newOpening(seed())
        type(TradeField.QUANTITY, "100")
        type(TradeField.PRICE, "30")
        type(TradeField.FEE, "5")
        val st = vm.state.value
        assertEquals(300_500L, st.total)
        assertEquals("现金 −¥3,005.00", st.cashLine)
        assertTrue(st.preview!!.startsWith("记入后：持仓 100 份"))
        assertFalse(st.preview!!.contains("现金"))
    }

    @Test
    fun `WI3-08 the cash line follows the portfolio currency and is absent when not computable or not an opening`() {
        newOpening(seed(USDT))
        type(TradeField.QUANTITY, "100")
        assertNull(vm.state.value.cashLine) // 没填成本价
        assertNull(vm.state.value.total)
        type(TradeField.PRICE, "30")
        type(TradeField.FEE, "5")
        assertEquals("现金 −₮3,005.00", vm.state.value.cashLine)
        vm.pickType(TradeType.BUY)
        assertNull(vm.state.value.cashLine)
        vm.pickType(TradeType.SELL)
        assertNull(vm.state.value.cashLine)
    }

    @Test
    fun `WI3-09 unit mode hides the derived cost price line and total mode keeps it`() {
        newOpening(seed())
        type(TradeField.QUANTITY, "100")
        type(TradeField.PRICE, "30")
        assertNull(vm.state.value.displayPrice)
        vm.pickOpeningMode(false)
        type(TradeField.COST, "3000")
        assertTrue(vm.state.value.displayPrice!!.startsWith("算出的成本价"))
    }

    // ---------- WI3-10 ----------

    @Test
    fun `WI3-10 the fee hint is only on the opening segment and says what to do`() {
        newOpening(seed())
        for (unit in listOf(true, false)) {
            vm.pickOpeningMode(unit)
            val hint = vm.state.value.feeHint
            assertNotNull(hint)
            for (word in listOf("手续费", "已含", "备注")) assertTrue("$word in $hint", hint!!.contains(word))
            assertTrue(hint!!.contains("留空") || hint.contains("不填"))
        }
        for (t in listOf(TradeType.BUY, TradeType.SELL, TradeType.DIVIDEND)) {
            vm.pickType(t)
            assertNull("hint on $t", vm.state.value.feeHint)
        }
    }

    // ---------- WI3-11 / WI3-12 ----------

    @Test
    fun `WI3-11 editing an existing opening opens in total mode and saving without edits changes no column`() {
        val s = seed()
        val odd = storeOpening(s, "3", "1000.01", "")
        val normal = storeOpening(s, "100", "3000", "5")
        for ((id, cost) in listOf(odd to "1000.01", normal to "3000.00")) {
            val before = checkNotNull(runBlocking { repo.trade(id) })
            vm.open(++session, id)
            until("loaded $id") { vm.state.value.loaded && vm.state.value.editingId == id }
            val st = vm.state.value
            assertFalse(st.openingByUnitPrice)
            assertEquals(cost, st.cost)
            assertEquals("", st.price)
            assertTrue(saveAndWait())
            assertEquals(before, runBlocking { repo.trade(id) })
        }
        assertEquals(2, trades().size)
    }

    @Test
    fun `WI3-12 an edited opening switched to unit mode without a price is refused and unchanged`() {
        val s = seed()
        val id = storeOpening(s, "100", "3000", "")
        val before = checkNotNull(runBlocking { repo.trade(id) })
        vm.open(++session, id)
        until("loaded") { vm.state.value.loaded && vm.state.value.editingId == id }
        vm.pickOpeningMode(true)
        assertFalse(saveAndWait())
        assertEquals("请填价格", vm.state.value.fieldErrors[TradeField.PRICE])
        assertEquals(before, runBlocking { repo.trade(id) })
    }

    // ---------- WI3-14 ----------

    @Test
    fun `WI3-14 the previewed cash equals what the ledger will deduct, in both modes`() = runBlocking {
        val choice = SecurityChoice(1, "假ETF", "510300", emptyList())
        val portfolio = PortfolioChoice(1, "假组合", CNY, listOf(choice))
        var checked = 0
        checkAll(
            PropTestConfig(iterations = 200),
            Arb.bind(Arb.long(1L..1_000_000_000_000L), Arb.long(1L..10_000_000_000L), Arb.long(0L..1_000_000L), Arb.boolean()) { q, p, f, unit ->
                listOf(q, p, f, if (unit) 1L else 0L)
            },
        ) { (qtyE8, priceE8, feeMinor, unitFlag) ->
            val unit = unitFlag == 1L
            val ui = TradeEntryUi(
                loaded = true,
                portfolios = listOf(portfolio),
                portfolioId = 1,
                securityId = 1,
                type = TradeType.OPENING,
                quantity = QuantityParser.formatPlain(qtyE8),
                price = if (unit) PriceParser.formatPlain(priceE8) else "",
                cost = if (unit) "" else FeeParser.formatPlain(priceE8 / 100 + 1),
                fee = if (feeMinor == 0L) "" else FeeParser.formatPlain(feeMinor),
                occurredAt = jan1,
                openingByUnitPrice = unit,
            )
            val total = ui.total ?: return@checkAll // 算不出来的样本不看
            checked++
            val v = TradeDraftValidator.validate(ui.draft(), Long.MAX_VALUE) as TradeDraftResult.Valid
            assertEquals(v.amounts.cost, total)
            val flow = CashLedger.tradeFlow(CNY, listOf(Trade(1, 1, TradeType.OPENING, v.occurredAt, v.qtyE8, v.priceE8, v.feeMinor, v.amounts.gross)))
            assertEquals(flow.buyMinor, total)
            assertEquals("现金 −¥" + grouped2(total), ui.cashLine)
        }
        assertTrue("too few usable samples: $checked", checked >= 50)
    }

    /** 手写的千分位 + 2 位小数（不用被测的格式化）。 */
    private fun grouped2(minor: Long): String {
        val int = (minor / 100).toString().reversed().chunked(3).joinToString(",").reversed()
        return "$int." + (minor % 100).toString().padStart(2, '0')
    }
}
