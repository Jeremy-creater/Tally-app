package app.tally.ui.invest

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.TradeType
import app.tally.core.invest.scan.AmountCheck
import app.tally.core.invest.scan.ReviewFlag
import app.tally.core.invest.scan.SecurityPick
import app.tally.data.invest.at
import app.tally.data.invest.rawRows
import java.time.LocalDate
import java.time.LocalTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** F20-3：核对页的 ViewModel。真库、真解析和核对规则，只有识别引擎是假的。全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestScanViewModelTest {
    private val ledger = ScanLedger()

    @After
    fun close() = ledger.close()

    private fun viewModel(scan: FakeScan, saved: SavedStateHandle = SavedStateHandle()) =
        InvestScanViewModel(ledger.repo, { ledger.now }, ledger.zone, scan.engine, saved)

    private fun started(scan: FakeScan, saved: SavedStateHandle = SavedStateHandle(), session: Int = 1): InvestScanViewModel {
        val vm = viewModel(scan, saved)
        vm.start(session, scan.images)
        awaitMain("recognised") { vm.state.value.phase == ScanPhase.REVIEW || vm.state.value.phase == ScanPhase.DONE }
        return vm
    }

    private val InvestScanViewModel.rows get() = state.value.rows
    private fun InvestScanViewModel.id(index: Int) = rows[index].id
    private fun InvestScanViewModel.checks() = rows.map { it.checked }

    private fun InvestScanViewModel.saveAndWait() {
        save()
        awaitMain("save finished") { !state.value.saving }
    }

    private fun row(securityId: Long, type: String, time: String, qtyE8: Long, priceE8: Long, fee: Long, gross: Long) =
        "$securityId|$type|${at(time)}|$qtyE8|$priceE8|$fee|$gross"

    // ---------- V-01 ----------

    @Test
    fun `V-01 recognise, edit, save writes what the screen shows`() {
        val p = ledger.withDefaults(ledger.portfolio())
        val other = ledger.security(p, "沪深300ETF", "159001")
        ledger.trade(other, TradeType.BUY, "400", "2.000", "2026-01-05 10:00")
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf, FakePages.sellOther)))
        assertEquals(listOf("买 示例ETF", "卖 沪深300ETF"), vm.rows.map { it.title })

        vm.setQuantity(vm.id(0), "200")
        vm.pickPortfolio(vm.id(0), p)
        vm.setChecked(vm.id(0), true) // 改了数量后和图上金额对不上，用户仍要存
        assertEquals(2, vm.state.value.saveCount)
        vm.saveAndWait()

        val created = ledger.db.rawRows("SELECT id FROM invest_security WHERE code = '159000'").single().toLong()
        assertEquals(
            listOf(
                row(other, "BUY", "2026-01-05 10:00", 40_000_000_000, 200_000_000, 0, 80_000),
                row(other, "SELL", "2026-03-03 13:02", 40_000_000_000, 240_000_000, 20, 96_000),
                row(created, "BUY", "2026-04-07 10:11", 20_000_000_000, 250_000_000, 20, 50_000),
            ),
            ledger.trades(),
        )
        assertEquals(ScanPhase.DONE, vm.state.value.phase)
    }

    // ---------- V-02 / V-03 ----------

    @Test
    fun `V-02 total, check, duplicate and opening follow edits and come back`() {
        val p = ledger.withDefaults(ledger.portfolio())
        val s = ledger.security(p)
        ledger.trade(s, TradeType.OPENING, "100", "", "2026-04-01 10:00", gross = "200")
        ledger.trade(s, TradeType.BUY, "400", "2.500", "2026-04-08 10:11")
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf)))
        val before = vm.rows.single().result
        assertEquals(75_020L, before.totalMinor)
        assertEquals(AmountCheck.MATCH, before.amountCheck)
        assertEquals(emptySet<ReviewFlag>(), before.flags)

        vm.setQuantity(vm.id(0), "400")
        vm.setDate(vm.id(0), LocalDate.of(2026, 4, 8))
        assertEquals(100_020L, vm.rows.single().result.totalMinor)
        assertEquals(setOf(ReviewFlag.AMOUNT_MISMATCH, ReviewFlag.POSSIBLE_DUPLICATE), vm.rows.single().result.flags)
        assertEquals(listOf(false), vm.checks())

        vm.setPrice(vm.id(0), "3")
        vm.setDate(vm.id(0), LocalDate.of(2026, 3, 31))
        assertEquals(120_020L, vm.rows.single().result.totalMinor)
        assertEquals(setOf(ReviewFlag.AMOUNT_MISMATCH, ReviewFlag.BEFORE_OPENING), vm.rows.single().result.flags)

        vm.setQuantity(vm.id(0), "300")
        vm.setPrice(vm.id(0), "2.5")
        vm.setDate(vm.id(0), LocalDate.of(2026, 4, 7))
        val after = vm.rows.single().result
        assertEquals(before.totalMinor, after.totalMinor)
        assertEquals(before.amountCheck, after.amountCheck)
        assertEquals(before.flags, after.flags)
        assertEquals(before.occurredAt, after.occurredAt)
        assertEquals(listOf(true), vm.checks())
    }

    @Test
    fun `V-03 a computed price follows the quantity until the user types one`() {
        ledger.portfolio("USDT组合", USDT)
        val vm = started(FakeScan(FakePages.plan))
        assertEquals("40", vm.rows.single().result.price)
        assertTrue("价格是算出来的" in vm.rows.single().tags)

        vm.setQuantity(vm.id(0), "0.3")
        assertEquals("20", vm.rows.single().result.price)

        vm.setPrice(vm.id(0), "30")
        assertEquals("30", vm.rows.single().result.price)
        assertTrue("价格是算出来的" !in vm.rows.single().tags)

        vm.setQuantity(vm.id(0), "0.5")
        assertEquals("30", vm.rows.single().result.price)
    }

    // ---------- V-04 / V-05 ----------

    @Test
    fun `V-04 manual check and uncheck survive recomputation`() {
        val p = ledger.portfolio()
        val s = ledger.security(p)
        val other = ledger.security(p, "沪深300ETF", "159001")
        ledger.trade(s, TradeType.BUY, "300", "2.500", "2026-04-07 10:11")
        ledger.trade(other, TradeType.BUY, "900", "2.000", "2026-01-05 10:00")
        val third = FakePages.buyEtf.copy(date = "2026-05-06")
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf, FakePages.sellOther, third)))
        assertEquals(listOf(false, true, true), vm.checks())

        vm.setChecked(vm.id(0), true)
        vm.setChecked(vm.id(1), false)
        vm.setFee(vm.id(0), "1")
        vm.setFee(vm.id(1), "1")
        vm.setQuantity(vm.id(2), "100") // 没动过勾选的行按默认走

        assertEquals(listOf(true, false, false), vm.checks())
    }

    @Test
    fun `V-05 save tapped twice writes once`() {
        ledger.security(ledger.portfolio())
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf, FakePages.buyEtf.copy(date = "2026-05-06"))))

        vm.save()
        vm.save()
        awaitMain("saved") { vm.state.value.phase == ScanPhase.DONE }
        Thread.sleep(200)

        assertEquals(2, ledger.tradeCount())
    }

    // ---------- V-06 / X-09 ----------

    @Test
    fun `V-06 a checked row that is incomplete or refused is named, nothing is written and edits stay`() {
        val p = ledger.portfolio()
        val s = ledger.security(p)
        val noDate = FakePages.buyEtf.copy(date = "看不清")
        val oversell = FakePages.buyEtf.copy(side = "证券卖出", date = "2026-05-06", qty = "900", amount = "2250.00")
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf, noDate, oversell)))
        vm.setFee(vm.id(0), "0.5")

        vm.saveAndWait()
        assertEquals(vm.id(1), vm.state.value.errorRow)
        assertEquals("第 2 笔（买 示例ETF）：请填日期。整批都没有保存。", vm.state.value.message)
        assertEquals(0, ledger.tradeCount())

        vm.setDate(vm.id(1), LocalDate.of(2026, 4, 9))
        assertNull(vm.state.value.message)
        vm.saveAndWait()
        assertEquals(vm.id(2), vm.state.value.errorRow)
        assertEquals("第 3 笔（卖 示例ETF）：卖出超过当时的持仓。整批都没有保存。", vm.state.value.message)
        assertEquals(0, ledger.tradeCount())
        assertEquals("0.5", vm.rows[0].draft.fee)
        assertEquals(LocalDate.of(2026, 4, 9), vm.rows[1].draft.date)
        assertEquals(listOf(true, true, true), vm.checks())

        vm.setQuantity(vm.id(2), "600")
        vm.setChecked(vm.id(2), true)
        vm.saveAndWait()
        assertEquals(3, ledger.tradeCount())
        assertEquals(ScanPhase.DONE, vm.state.value.phase)
    }

    @Test
    fun `X-09 the error goes to the screen row, not the position in the saved list`() {
        ledger.security(ledger.portfolio())
        val fine = FakePages.buyEtf.copy(date = "2026-05-06")
        val oversell = FakePages.buyEtf.copy(side = "证券卖出", date = "2026-06-01", qty = "900", amount = "2250.00")
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf, fine, oversell)))
        vm.setChecked(vm.id(0), false)

        vm.saveAndWait()

        assertEquals(vm.id(2), vm.state.value.errorRow)
        assertTrue(vm.state.value.message.orEmpty().startsWith("第 3 笔"))
        assertEquals(0, ledger.tradeCount())
    }

    // ---------- V-07 / V-08 ----------

    @Test
    fun `V-07 one unreadable image does not stop the others`() {
        val scan = FakeScan(
            FakePages.fills(FakePages.buyEtf, FakePages.sellOther),
            emptyList(),
            FakePages.fills(FakePages.buyEtf.copy(date = "2026-05-06")),
        )
        scan.failing += 1
        val vm = started(scan)

        assertEquals(3, vm.rows.size)
        assertEquals("有 1 张图读不出来", vm.state.value.notice)
        assertEquals(1, scan.closed)
    }

    @Test
    fun `an image that cannot be loaded and one without records are counted separately`() {
        val scan = FakeScan(FakePages.fills(FakePages.buyEtf), emptyList())
        val vm = viewModel(scan)
        vm.start(1, scan.images + ScanImage { error("broken file") })
        awaitMain("recognised") { vm.state.value.phase == ScanPhase.REVIEW }

        assertEquals(1, vm.rows.size)
        assertEquals("有 1 张图读不出来，有 1 张图里没认出交易记录", vm.state.value.notice)
    }

    @Test
    fun `V-08 nothing recognised leaves nothing to save`() {
        val vm = started(FakeScan(emptyList()))

        assertEquals(emptyList<ScanRowUi>(), vm.rows)
        assertEquals(0, vm.state.value.saveCount)
        vm.save()
        assertEquals(ScanPhase.REVIEW, vm.state.value.phase)
        assertEquals(0, ledger.tradeCount())
    }

    // ---------- 标的 ----------

    @Test
    fun `picking a portfolio applies to the other rows of the same new security and creates it once`() {
        val p = ledger.portfolio()
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf, FakePages.buyEtf.copy(date = "2026-05-06"))))
        assertEquals(listOf(true, true), vm.rows.map { it.needsPortfolio })

        vm.pickPortfolio(vm.id(0), p)
        assertEquals(listOf(false, false), vm.rows.map { it.needsPortfolio })
        vm.saveAndWait()

        assertEquals(listOf("示例ETF|159000"), ledger.db.rawRows("SELECT name, code FROM invest_security"))
        assertEquals(2, ledger.tradeCount())
    }

    @Test
    fun `matching an existing security by hand is remembered`() {
        val p = ledger.portfolio()
        val s = ledger.security(p, "我起的名字", "")
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf)))

        vm.pickSecurity(vm.id(0), s)
        assertEquals("买 我起的名字", vm.rows.single().title)
        vm.saveAndWait()

        assertEquals(listOf("invest.alias.159000|$s"), ledger.db.rawRows("SELECT `key`, value FROM setting WHERE `key` LIKE 'invest.alias.%'"))
    }

    // ---------- 补充用例 ----------

    @Test
    fun `X-01 only the clean row is written`() {
        val p = ledger.withDefaults(ledger.portfolio())
        val s = ledger.security(p)
        val other = ledger.security(p, "沪深300ETF", "159001")
        ledger.trade(s, TradeType.BUY, "300", "2.500", "2026-04-07 10:11")
        ledger.trade(other, TradeType.OPENING, "500", "", "2026-03-31 10:00", gross = "1000")
        val before = ledger.trades()
        val clean = FakePages.buyEtf.copy(date = "2026-05-06")
        val unchecked = FakePages.buyEtf.copy(date = "2026-06-08")
        val vm = started(FakeScan(FakePages.fills(clean, FakePages.buyEtf, FakePages.sellOther, unchecked)))
        vm.setChecked(vm.id(3), false)
        assertEquals(listOf(true, false, false, false), vm.checks())

        vm.saveAndWait()

        assertEquals(before + row(s, "BUY", "2026-05-06 10:11", 30_000_000_000, 250_000_000, 20, 75_000), ledger.trades())
    }

    @Test
    fun `X-03 matching to a security flags duplicates and opening cover, changing side clears the duplicate`() {
        val p = ledger.portfolio()
        val s = ledger.security(p, "我起的名字", "")
        val covered = ledger.security(p, "另一个名字", "")
        ledger.trade(s, TradeType.BUY, "300", "2.500", "2026-04-07 10:11")
        ledger.trade(covered, TradeType.OPENING, "500", "", "2026-03-31 10:00", gross = "1000")
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf, FakePages.sellOther)))
        assertEquals(listOf(true, true), vm.checks())

        vm.pickSecurity(vm.id(0), s)
        vm.pickSecurity(vm.id(1), covered)

        assertEquals(setOf(ReviewFlag.POSSIBLE_DUPLICATE), vm.rows[0].result.flags)
        assertEquals(setOf(ReviewFlag.BEFORE_OPENING), vm.rows[1].result.flags)
        assertEquals(listOf(false, false), vm.checks())

        vm.setType(vm.id(0), TradeType.SELL)
        assertEquals(emptySet<ReviewFlag>(), vm.rows[0].result.flags)
        assertEquals(listOf(true, false), vm.checks())
    }

    @Test
    fun `X-04 saving again, also after recreation, adds nothing`() {
        ledger.security(ledger.portfolio())
        val scan = FakeScan(FakePages.fills(FakePages.buyEtf))
        val saved = SavedStateHandle()
        val vm = started(scan, saved)
        vm.saveAndWait()
        assertEquals(1, ledger.tradeCount())

        vm.saveAndWait()
        assertEquals(1, ledger.tradeCount())

        // 进程重建：新的 ViewModel，存下的状态还在，页面用同一个会话号和同一批图再开一次
        val recreated = started(scan, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        recreated.saveAndWait()
        assertEquals(ScanPhase.DONE, recreated.state.value.phase)
        assertEquals(1, ledger.tradeCount())
    }

    @Test
    fun `a new session starts over and the same session keeps the edits`() {
        ledger.security(ledger.portfolio())
        val scan = FakeScan(FakePages.fills(FakePages.buyEtf))
        val vm = started(scan)
        vm.setFee(vm.id(0), "2")

        vm.start(1, scan.images)
        assertEquals("2", vm.rows.single().draft.fee)

        vm.start(2, scan.images)
        awaitMain("again") { vm.state.value.session == 2 && vm.state.value.phase == ScanPhase.REVIEW }
        assertNull(vm.rows.single().draft.fee)
    }

    @Test
    fun `X-05 the same fill in two images is written once`() {
        ledger.security(ledger.portfolio())
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf), FakePages.fills(FakePages.buyEtf)))
        assertEquals(setOf(ReviewFlag.POSSIBLE_DUPLICATE), vm.rows[1].result.flags)
        assertEquals(listOf(true, false), vm.checks())

        vm.saveAndWait()

        assertEquals(1, ledger.tradeCount())
    }

    @Test
    fun `X-06 every saved field is what was edited`() {
        val p = ledger.withDefaults(ledger.portfolio())
        val s = ledger.security(p)
        val other = ledger.security(p, "沪深300ETF", "159001")
        ledger.trade(s, TradeType.BUY, "1000", "2.000", "2026-01-05 10:00")
        val second = FakePages.sellOther.copy(side = "证券买入")
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf, second)))

        vm.setPrice(vm.id(0), "2.6")
        vm.setTime(vm.id(0), LocalTime.of(9, 45))
        vm.setType(vm.id(0), TradeType.SELL)
        vm.setChecked(vm.id(0), true)
        vm.setFee(vm.id(1), "1.23")
        vm.saveAndWait()

        assertEquals(
            listOf(
                row(s, "BUY", "2026-01-05 10:00", 100_000_000_000, 200_000_000, 0, 200_000),
                row(other, "BUY", "2026-03-03 13:02", 40_000_000_000, 240_000_000, 123, 96_000),
                row(s, "SELL", "2026-04-07 09:45", 30_000_000_000, 260_000_000, 20, 78_000),
            ),
            ledger.trades(),
        )
    }

    @Test
    fun `X-10 a row changed to dividend stores no stale price or fee`() {
        val p = ledger.portfolio()
        val s = ledger.security(p)
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf)))
        vm.setFee(vm.id(0), "3")

        vm.setType(vm.id(0), TradeType.DIVIDEND)
        assertEquals("—", vm.rows.single().total)
        assertEquals("", vm.rows.single().result.fee)
        vm.setChecked(vm.id(0), true)
        vm.saveAndWait()

        assertEquals(listOf(row(s, "DIVIDEND", "2026-04-07 10:11", 30_000_000_000, 0, 0, 0)), ledger.trades())
    }

    @Test
    fun `the crop of each recognised row is kept for checking`() {
        ledger.security(ledger.portfolio())
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf, FakePages.sellOther)))

        for (row in vm.rows) {
            assertNotNull(row.crop)
            assertTrue("${row.crop!!.height}", row.crop!!.height in 100..900)
        }
    }


    @Test
    fun `a trade saved elsewhere while reviewing is not written again without a second look`() {
        val p = ledger.portfolio()
        val s = ledger.security(p)
        val vm = started(FakeScan(FakePages.fills(FakePages.buyEtf)))
        assertEquals(listOf(true), vm.checks())
        ledger.trade(s, TradeType.BUY, "300", "2.500", "2026-04-07 10:11")

        vm.saveAndWait()

        assertEquals(1, ledger.tradeCount())
        assertTrue(ReviewFlag.POSSIBLE_DUPLICATE in vm.rows.single().result.flags)
        assertEquals(listOf(false), vm.checks())
        assertNotNull(vm.state.value.message)
        vm.setChecked(vm.id(0), true) // 确实是两笔
        vm.saveAndWait()
        assertEquals(2, ledger.tradeCount())
    }

    // ---------- F20-24：按记一笔页选中的标的记 ----------

    private fun startedFor(selected: Long?, scan: FakeScan, saved: SavedStateHandle = SavedStateHandle(), session: Int = 1): InvestScanViewModel {
        val vm = viewModel(scan, saved)
        vm.start(session, scan.images, selected)
        awaitMain("recognised") { vm.state.value.phase == ScanPhase.REVIEW || vm.state.value.phase == ScanPhase.DONE }
        return vm
    }

    private val smallSell = FakePages.buyEtf.copy(side = "证券卖出", date = "2026-05-06", qty = "100", amount = "250.00")

    private fun picked() = ledger.security(ledger.withDefaults(ledger.portfolio()), "示例简称", "510000")

    private fun aliases() = ledger.db.rawRows("SELECT `key`, value FROM setting WHERE `key` LIKE 'invest.alias.%'")

    private fun securityCount() = ledger.db.rawRows("SELECT id FROM invest_security").size

    private fun picks(vm: InvestScanViewModel) = vm.rows.map { it.draft.security }

    @Test
    fun `P-V1 rows of one image security are saved to the selected one`() {
        val s = picked()
        val vm = startedFor(s, FakeScan(FakePages.fills(FakePages.buyEtf, smallSell)))
        assertEquals(listOf("买 示例简称", "卖 示例简称"), vm.rows.map { it.title })

        vm.saveAndWait()

        assertEquals(
            listOf(
                row(s, "BUY", "2026-04-07 10:11", 30_000_000_000, 250_000_000, 20, 75_000),
                row(s, "SELL", "2026-05-06 10:11", 10_000_000_000, 250_000_000, 20, 25_000),
            ),
            ledger.trades(),
        )
        assertEquals(1, securityCount())
    }

    @Test
    fun `P-V2 the image wording is remembered for next time`() {
        val s = picked()
        val page = FakePages.fills(FakePages.buyEtf, smallSell)
        startedFor(s, FakeScan(page)).saveAndWait()

        val again = startedFor(null, FakeScan(page), session = 2)

        assertEquals(List(2) { SecurityPick.Existing(s) }, picks(again))
        assertEquals(listOf(false, false), again.checks())
        assertTrue(again.rows.all { ReviewFlag.POSSIBLE_DUPLICATE in it.result.flags })
    }

    @Test
    fun `P-V3 a name that belongs to another security is not re-pointed`() {
        val p = ledger.portfolio()
        val s = ledger.security(p, "示例简称", "510000")
        val t = ledger.security(p, "示例基金", "159002")
        val page = FakePages.fills(FakePages.buyEtf.copy(name = "示例基金159002"))
        val vm = startedFor(s, FakeScan(page))
        assertEquals(listOf(SecurityPick.Existing(s)), picks(vm))
        vm.saveAndWait()
        assertEquals(emptyList<String>(), aliases())

        assertEquals(listOf(SecurityPick.Existing(t)), picks(startedFor(null, FakeScan(page), session = 2)))
    }

    @Test
    fun `P-V4 an ambiguous name is not remembered`() {
        val p = ledger.portfolio()
        val s = ledger.security(p, "示例简称", "510000")
        ledger.security(p, "重名", "")
        ledger.security(ledger.portfolio("第二组合"), "重名", "")
        val vm = startedFor(s, FakeScan(FakePages.fills(FakePages.buyEtf.copy(name = "重名"))))
        assertEquals(listOf(SecurityPick.Existing(s)), picks(vm))

        vm.saveAndWait()

        assertEquals(1, ledger.tradeCount())
        assertEquals(emptyList<String>(), aliases())
    }

    @Test
    fun `P-V5 a selection that no longer exists is ignored`() {
        val p = ledger.portfolio()
        val vm = startedFor(999, FakeScan(FakePages.fills(FakePages.buyEtf)))
        assertEquals(listOf<SecurityPick>(SecurityPick.New(null, "示例ETF", "159000")), picks(vm))

        vm.pickPortfolio(vm.id(0), p)
        vm.saveAndWait()

        assertEquals(1, ledger.tradeCount())
        assertEquals(emptyList<String>(), ledger.db.rawRows("SELECT id FROM invest_trade WHERE securityId = 999"))
    }

    @Test
    fun `P-V6 one row can still be changed alone`() {
        val p = ledger.withDefaults(ledger.portfolio())
        val s = ledger.security(p, "示例简称", "510000")
        val t = ledger.security(p, "示例基金", "159002")
        val vm = startedFor(s, FakeScan(FakePages.fills(FakePages.buyEtf, FakePages.buyEtf.copy(date = "2026-05-06"))))

        vm.pickSecurity(vm.id(0), t)
        assertEquals(listOf(SecurityPick.Existing(t), SecurityPick.Existing(s)), picks(vm))
        vm.saveAndWait()

        assertEquals(
            listOf(
                row(s, "BUY", "2026-05-06 10:11", 30_000_000_000, 250_000_000, 20, 75_000),
                row(t, "BUY", "2026-04-07 10:11", 30_000_000_000, 250_000_000, 20, 75_000),
            ).sorted(),
            ledger.trades().sorted(),
        )
    }

    // F20-24：同一批里手动改过的对应，不能被别的行自动记住的盖掉。
    @Test
    fun `P-V8 a manual pick is what gets remembered, whichever row it was made on`() {
        val p = ledger.portfolio()
        val s = ledger.security(p, "示例简称", "510000")
        val t = ledger.security(p, "示例基金", "159002")
        val page = FakePages.fills(FakePages.buyEtf, FakePages.buyEtf.copy(date = "2026-05-06"))
        for ((session, row) in listOf(0, 1).withIndex()) {
            val vm = startedFor(s, FakeScan(page), session = session + 1)
            vm.pickSecurity(vm.id(row), t)
            vm.saveAndWait()

            val next = startedFor(null, FakeScan(page), session = session + 10)
            assertEquals("changed row $row", listOf(SecurityPick.Existing(t), SecurityPick.Existing(t)), picks(next))
        }
    }

    @Test
    fun `P-V7 recreation after saving does not import again`() {
        val s = picked()
        val scan = FakeScan(FakePages.fills(FakePages.buyEtf))
        val saved = SavedStateHandle()
        startedFor(s, scan, saved).saveAndWait()

        val recreated = startedFor(s, scan, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))

        assertEquals(ScanPhase.DONE, recreated.state.value.phase)
        assertEquals(1, ledger.tradeCount())
    }

    @Test
    fun `G3 two images of two securities are not recorded to the selected one`() {
        val p = ledger.portfolio()
        val s = ledger.security(p, "示例简称", "510000")
        val pages = arrayOf(
            FakePages.fills(FakePages.buyEtf),
            FakePages.fills(FakePages.sellOther.copy(side = "证券买入")),
        )
        val without = picks(startedFor(null, FakeScan(*pages)))
        val vm = startedFor(s, FakeScan(*pages), session = 2)
        assertEquals(without, picks(vm))

        vm.pickPortfolio(vm.id(0), p)
        vm.pickPortfolio(vm.id(1), p)
        vm.saveAndWait()

        assertEquals(2, ledger.tradeCount())
        assertEquals(emptyList<String>(), ledger.db.rawRows("SELECT id FROM invest_trade WHERE securityId = $s"))
    }
}
