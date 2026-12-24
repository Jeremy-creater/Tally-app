package app.tally.core.invest

import app.tally.core.invest.InvestTradeGen.ONE
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TradePreviewTest {

    private val new = TradePreview.NEW_ID

    /** Any thrown exception becomes null, so the assertion (not the exception) fails the test. */
    private fun preview(trades: List<Trade>, draft: Trade): PreviewResult? =
        runCatching { TradePreview.after(trades, draft) }.getOrNull()

    private fun ok(qtyE8: Long, n: Long, diluted: Long?, realized: Long?, before: Long?) =
        PreviewResult.Ok(DraftPreview(qtyE8, n, diluted, realized, before))

    // M7-3.12 existing trade: BUY 30,000 @ 3.912, fee 0 → gross 11,736,000
    private val etfBuy = Trade(1, 1, BUY, at("2026-03-02 10:00"), 30_000 * ONE, 391_200_000, 0)
    private val etfDraft = Trade(new, 1, BUY, at("2026-12-05 10:00"), 5_000 * ONE, 408_000_000, 20)

    @Test
    fun `M7-3_12 the mockup preview, recomputed`() {
        assertEquals(
            ok(3_500_000_000_000, 13_776_020, 393_600_571, null, 391_200_000),
            preview(listOf(etfBuy), etfDraft),
        )
    }

    @Test
    fun `M7-3_13a a sell draft shows its realized P-L`() {
        val t1 = Trade(1, 1, BUY, at("2026-01-15 10:00"), 3_000_000, 7_690_000_000_000, 120)
        val t2 = Trade(2, 1, BUY, at("2026-04-01 10:00"), 4_000_000, 8_050_000_000_000, 120)
        val draft = Trade(new, 1, SELL, at("2026-10-08 10:00"), 1_500_000, 9_120_000_000_000, 120)
        // N 416,260 / Q 0.055 → 75,683,636,363.6 → 75,683,636,364; before 552,940 / 0.07 → 78,991,428,571.4
        assertEquals(ok(5_500_000, 416_260, 7_568_363_636_364, 18_193, 7_899_142_857_143), preview(listOf(t1, t2), draft))
    }

    @Test
    fun `M7-3_13b edit mode replaces the trade with the same id`() {
        val saved = listOf(etfBuy, etfDraft.copy(id = 2))
        val draft = etfBuy.copy(qtyE8 = 20_000 * ONE)
        // Q 25,000 (not 55,000); N 7,824,000 + 2,040,020 = 9,864,020 → diluted 3,945,608; before 3,936,006
        assertEquals(ok(2_500_000_000_000, 9_864_020, 394_560_800, null, 393_600_571), preview(saved, draft))
    }

    @Test
    fun `M7-3_13c a dividend draft ignores price and fee`() {
        val priced = Trade(new, 1, DIVIDEND, at("2026-12-05 10:00"), 5_000 * ONE, 900_000_000, 100)
        val plain = priced.copy(priceE8 = 0, feeMinor = 0)
        val expected = ok(3_500_000_000_000, 11_736_000, 335_314_286, null, 391_200_000)
        assertEquals("plain", expected, preview(listOf(etfBuy), plain))
        assertEquals("priced", expected, preview(listOf(etfBuy), priced))
    }

    @Test
    fun `M7-3_13d an oversell draft is named by the new sentinel`() {
        val draft = Trade(new, 1, SELL, at("2026-12-05 10:00"), 30_000 * ONE + 1, 400_000_000, 0)
        assertEquals(
            PreviewResult.Oversell(SellExceedsHolding(new, 3_000_000_000_000, 3_000_000_000_001)),
            preview(listOf(etfBuy), draft),
        )
    }

    @Test
    fun `M7-3_13e edit mode with a type change to dividend`() {
        val draft = etfBuy.copy(type = DIVIDEND, priceE8 = 0, feeMinor = 0)
        assertEquals(ok(3_000_000_000_000, 0, 0, null, 391_200_000), preview(listOf(etfBuy), draft))
    }

    @Test
    fun `M7-3_13 preview equals the replay of trades with the draft`(): Unit = runBlocking {
        var editMode = 0
        var typeChanged = 0
        var oversold = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val large = rnd.nextBoolean()
            val ts = InvestTradeGen.accepted(rnd, listOf(1L), large)
            if (ts.isEmpty()) return@checkAll // the generator may skip every draw
            val draft: Trade = if (rnd.nextBoolean()) {
                val original = ts[rnd.nextInt(ts.size)]
                val d = InvestTradeGen.mutate(rnd, original, listOf(1L), large) ?: return@checkAll
                editMode++
                if (d.type != original.type) typeChanged++
                d
            } else {
                val base = Trade(new, 1, TradeType.entries[rnd.nextInt(3)], InvestTradeGen.minutes[rnd.nextInt(8)], 1, 100, 0)
                InvestTradeGen.mutate(rnd, base, listOf(1L), large)?.copy(id = new) ?: return@checkAll
            }
            val replaced = ts.filter { it.id != draft.id } + draft
            val before = (PositionReplay.of(ts) as ReplayResult.Ok).position
            val want = when (val r = PositionReplay.of(replaced)) {
                is SellExceedsHolding -> { oversold++; PreviewResult.Oversell(r) }
                is ReplayResult.Ok -> {
                    val p = r.position
                    val realized = if (draft.type == SELL) p.sells.single { it.tradeId == draft.id }.realizedMinor else null
                    ok(
                        p.qtyE8, p.netInvestedMinor, InvestTradeGen.diluted(p.netInvestedMinor, p.qtyE8), realized,
                        InvestTradeGen.diluted(before.netInvestedMinor, before.qtyE8),
                    )
                }
            }
            assertEquals("draft $draft on $ts", want, preview(ts, draft))
        }
        assertTrue("edit-mode drafts ($editMode)", editMode >= 200)
        assertTrue("type-changing drafts ($typeChanged)", typeChanged >= 50)
        assertTrue("oversold drafts ($oversold)", oversold >= 50)
    }

    @Test
    fun `M7-3_16 the preview of a mockup-sized sell does not overflow`() {
        fun buy(fee: Long) = etfBuy.copy(feeMinor = fee)
        fun sell(units: Long) = Trade(new, 1, SELL, at("2026-12-05 10:00"), units * ONE, 408_600_000, 0)
        assertEquals("(a)", ok(2_000_000_000_000, 7_650_000, 382_500_000, 174_000, 391_200_000), preview(listOf(buy(0)), sell(10_000)))
        assertEquals("(b)", ok(1_500_000_000_000, 5_607_001, 373_800_067, 260_999, 391_200_033), preview(listOf(buy(1)), sell(15_000)))
    }

    @Test
    fun `M7-3_18 (added) trades of other securities are ignored, a moved draft previews its new security`() {
        val other = Trade(7, 2, BUY, at("2026-03-01 10:00"), 10 * ONE, 100_000_000, 0)
        // Draft = etfBuy (id 1) moved to security 2: security 2 gets it, security 1's copy does not count.
        val moved = etfBuy.copy(securityId = 2)
        // Q 30,010; N 11,736,000 + 1,000 = 11,737,000; before (security 2 only) 1,000 minor / 10 units → 1.00000000 → 100,000,000
        assertEquals(
            ok(3_001_000_000_000, 11_737_000, InvestTradeGen.diluted(11_737_000, 3_001_000_000_000), null, 100_000_000),
            preview(listOf(etfBuy, other), moved),
        )
        // Before is null when nothing is held before the draft.
        assertEquals(ok(3_000_000_000_000, 11_736_000, 391_200_000, null, null), preview(emptyList(), etfBuy.copy(id = new)))
    }
    @Test
    fun `M7-3_19 (added) diluted cost rounds away from zero when negative, and is null when it cannot fit`() {
        // Dividend 2,000,001 then sell 1 @ 0.01 (proceeds 1): Q 2,000,000, N −1 → round(−0.5) = −1
        val div = Trade(1, 1, DIVIDEND, at("2026-03-01 10:00"), 2_000_001 * ONE, 0, 0)
        val sellOne = Trade(new, 1, SELL, at("2026-03-02 10:00"), ONE, 1_000_000, 0)
        assertEquals(ok(200_000_000_000_000, -1, -1, 1, 0), preview(listOf(div), sellOne))
        // Buy 100 @ 1,000,000 (gross 1e10), sell all but 1e-8 @ 1: N ≈ 1e10 on Q 1 → N·1e14/Q overflows Long → null
        val bigBuy = Trade(1, 1, BUY, at("2026-03-01 10:00"), 100 * ONE, 100_000_000_000_000, 0)
        val almostAll = Trade(new, 1, SELL, at("2026-03-02 10:00"), 100 * ONE - 1, 100_000_000, 0)
        assertEquals(ok(1, 9_999_990_000, null, -9_999_989_999, 100_000_000_000_000), preview(listOf(bigBuy), almostAll))
    }
    @Test
    fun `M7-3_20 (added) before is null when the stored trades do not replay, and the draft can repair them`() {
        // Legacy data: a lone sell of 5. Draft: an earlier buy of 10 @ 1 → Q 5, cost-out round(1,000·5/10) = 500
        val loneSell = Trade(1, 1, SELL, at("2026-03-02 10:00"), 5 * ONE, 100_000_000, 0)
        val buy = Trade(new, 1, BUY, at("2026-03-01 10:00"), 10 * ONE, 100_000_000, 0)
        assertEquals(ok(5 * ONE, 500, 100_000_000, null, null), preview(listOf(loneSell), buy))
    }
}
