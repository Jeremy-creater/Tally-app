package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestTradeGen.NOW
import app.tally.core.invest.InvestTradeGen.ONE
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeType.BUY
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaseSwitchPreviewTest {

    private val zone = InvestTradeGen.zone

    /** 一个组合，只有一个标的：买 [shares] 股，成交价 [buyE6]，现价 [priceE8]（价格都是 E6）。 */
    private fun pf(id: Long, c: InvestCurrency, shares: Long, buyE6: Long, priceE8: Long) = OverviewPortfolio.of(
        id, id.toInt(), c, null,
        listOf(
            SecurityHistory(
                id * 10, 0,
                listOf(Trade(id * 100, id * 10, BUY, at("2026-03-02 10:00"), shares * ONE, buyE6, 0)),
                listOf(PriceEntry(id, priceE8, at("2026-12-10 20:00"))),
            ),
        ),
    )

    // F2：A=CNY 市值 1_000_000，B=USD 200_000，C=HKD 100_000
    private val portfolios = listOf(
        pf(1, CNY, 1000, 800_000_000, 1_000_000_000),
        pf(2, USD, 100, 1_500_000_000, 2_000_000_000),
        pf(3, HKD, 100, 800_000_000, 1_000_000_000),
    )
    private val held = portfolios.map { it.currency }.toSet()
    private val oldRates = InvestRates(CNY, mapOf(USD to 7_200_000L, HKD to 920_000L))

    private fun preview(
        rates: InvestRates = oldRates,
        newBase: InvestCurrency = USD,
        ps: List<OverviewPortfolio> = portfolios,
    ): BaseSwitchPreview {
        val plan = BaseCurrencySwitch.plan(rates.base, newBase, rates.ratesE6)
        return BaseSwitchPreview.of(ps, rates, newBase, plan, NOW, zone)!!
    }

    private fun BaseSwitchPreview.row(c: InvestCurrency) = rows.single { it.currency == c }

    @Test
    fun `WI-2-01 totals before and after each in its own base`() {
        val p = preview()
        assertEquals(CNY, p.oldBase)
        assertEquals(USD, p.newBase)
        assertEquals(2_532_000L, p.beforeTotalMinor)
        assertEquals(351_667L, p.afterTotalMinor)
        assertEquals(1_000_000L, p.row(CNY).before)
        assertEquals(138_889L, p.row(CNY).after)
        assertEquals(7_200_000L, p.row(USD).before)
        assertEquals(1_000_000L, p.row(USD).after)
        assertEquals(920_000L, p.row(HKD).before)
        assertEquals(127_778L, p.row(HKD).after)
        assertEquals(listOf(CNY, USD, HKD), p.rows.map { it.currency })
        assertTrue(p.cleared.isEmpty())
        assertTrue(p.missingAfter.isEmpty())
    }

    @Test
    fun `WI-2-02 equals a direct OverviewBuilder run on the recomputed state`() {
        val p = preview()
        val plan = BaseCurrencySwitch.plan(CNY, USD, oldRates.ratesE6) as SwitchPlan.Switched
        assertEquals(OverviewBuilder.build(portfolios, InvestRates(USD, plan.ratesE6), NOW, zone).totalMinor, p.afterTotalMinor)
        assertEquals(OverviewBuilder.build(portfolios, oldRates, NOW, zone).totalMinor, p.beforeTotalMinor)
    }

    @Test
    fun `WI-2-03 currency without a rate is excluded and flagged missing`() {
        val p = preview(InvestRates(CNY, mapOf(USD to 7_200_000L)))
        assertEquals(2_440_000L, p.beforeTotalMinor)
        assertEquals(338_889L, p.afterTotalMinor)
        val hkd = p.row(HKD)
        assertNull(hkd.before)
        assertNull(hkd.after)
        assertEquals(100_000L, hkd.nativeMarketValueMinor)
        assertNull(hkd.afterBaseMinor)
        assertEquals(listOf(HKD), p.missingBefore)
        assertEquals(listOf(HKD), p.missingAfter)
        // 它本来就没填，不算“被清空”
        assertTrue(p.cleared.isEmpty())
    }

    @Test
    fun `WI-2-03b currency whose rate gets cleared is listed in cleared and excluded after`() {
        // 新本位币 USD 没有汇率：旧本位币 CNY 和 HKD 的汇率都清空，只剩 USD 组合计入
        val p = preview(InvestRates(CNY, mapOf(HKD to 920_000L)))
        assertEquals(listOf(CNY, HKD), p.cleared)
        assertEquals(1_092_000L, p.beforeTotalMinor)
        assertEquals(200_000L, p.afterTotalMinor)
        assertNull(p.row(USD).before)
        assertEquals(1_000_000L, p.row(USD).after)
        assertEquals(listOf(USD), p.missingBefore)
        assertEquals(listOf(CNY, HKD), p.missingAfter)
        assertEquals(1_000_000L, p.row(CNY).nativeMarketValueMinor)
        assertNull(p.row(CNY).afterBaseMinor)
    }

    @Test
    fun `WI-2-04 switching to the current base changes nothing`() {
        val p = preview(newBase = CNY)
        assertEquals(2_532_000L, p.beforeTotalMinor)
        assertEquals(2_532_000L, p.afterTotalMinor)
        assertTrue(p.rows.all { it.before == it.after })
        assertEquals(setOf(CNY, USD, HKD), p.rows.map { it.currency }.toSet())
        assertTrue(p.cleared.isEmpty())
    }

    @Test
    fun `rejected plan gives no preview`() {
        val plan = BaseCurrencySwitch.plan(CNY, USDT, oldRates.ratesE6)
        assertNull(BaseSwitchPreview.of(portfolios, oldRates, USDT, plan, NOW, zone))
    }

    @Test
    fun `no portfolios gives zero totals and only rate rows`() {
        val p = preview(ps = emptyList())
        assertEquals(0L, p.beforeTotalMinor)
        assertEquals(0L, p.afterTotalMinor)
        assertEquals(setOf(CNY, USD, HKD), p.rows.map { it.currency }.toSet())
        assertNull(p.row(HKD).nativeMarketValueMinor)
    }

    @Test
    fun `WI-2-P1 new total is about old total times 1e6 over R`() = runBlocking<Unit> {
        // 每个组合在两边各取整一次：新边的汇率取整误差 <= 0.5 个汇率单位，再乘以市值，加折合时的 0.5 分。
        // 所以 |new x R - old x 1e6| <= sum(R x (1 + mv / 1e6))（mv 是该组合的原币市值，分）。比矩阵里的 n x (R + 1e6) 严格但随市值增长。
        val ccy = listOf(CNY, USD, HKD)
        checkAll(PropTestConfig(iterations = 1000, seed = 20261216L), Arb.long()) { seed ->
            val rnd = Random(seed)
            val oldBase = if (rnd.nextBoolean()) CNY else USD
            val newBase = if (oldBase == CNY) USD else CNY
            val r = rnd.nextLong(1_000_000, 20_000_001)
            val h = rnd.nextLong(100_000, 2_000_001)
            val rates = InvestRates(oldBase, mapOf(newBase to r, HKD to h))
            val mvs = List(rnd.nextInt(1, 5)) { rnd.nextLong(1, 1_000_000_001) }
            val ps = mvs.mapIndexed { i, mv ->
                val id = i + 1L
                pf(id, ccy[rnd.nextInt(3)], 1, mv * 10_000, mv * 10_000)
            }
            val plan = BaseCurrencySwitch.plan(oldBase, newBase, rates.ratesE6)
            val p = BaseSwitchPreview.of(ps, rates, newBase, plan, NOW, zone)!!
            val lhs = BigInteger.valueOf(p.afterTotalMinor).multiply(BigInteger.valueOf(r))
                .subtract(BigInteger.valueOf(p.beforeTotalMinor).multiply(BigInteger.valueOf(1_000_000L))).abs()
            val bound = mvs.fold(BigInteger.ZERO) { acc, mv ->
                acc.add(BigInteger.valueOf(r).multiply(BigInteger.valueOf(mv).add(BigInteger.valueOf(1_000_000L))).divide(BigInteger.valueOf(1_000_000L)).add(BigInteger.valueOf(r)))
            }
            assertTrue("seed=$seed lhs=$lhs bound=$bound", lhs <= bound)
        }
    }
}
