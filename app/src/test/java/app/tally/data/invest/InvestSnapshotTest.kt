package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.Overview
import app.tally.core.invest.OverviewBuilder
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.SELL
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 快照 → 总览，真内存库 + 真 core 代码（M7-10.13、10.14）。数据是测试矩阵里的假数据 FOUR：
 * 全部经过仓库写入（组合带目标、标的、每笔交易用 saveTrade、现价用 enterPrice 并把时钟拨到填写时间、汇率用 setRate）。
 */
@RunWith(AndroidJUnit4::class)
class InvestSnapshotTest {
    private var now = at("2026-12-11 10:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private suspend fun buildFour() {
        setBase(db, "CNY")
        val p1 = okId(repo.createPortfolio("组合A", CNY, 35))
        val p2 = okId(repo.createPortfolio("组合B", USD, 40))
        val p3 = okId(repo.createPortfolio("组合C", USDT, 20))
        val p4 = okId(repo.createPortfolio("组合D", USDT, 5))

        val etf = okId(repo.createSecurity(p1, "沪深300ETF", "510300"))
        val msft = okId(repo.createSecurity(p2, "微软", "MSFT"))
        val aapl = okId(repo.createSecurity(p2, "苹果", "AAPL"))
        okId(repo.createSecurity(p2, "谷歌", "GOOGL"))
        val btc = okId(repo.createSecurity(p3, "比特币", "BTC"))
        val testa = okId(repo.createSecurity(p4, "TESTA", "TESTA"))

        savedId(repo.saveTrade(draft(BUY, etf, "30000", "3.912", time = "2026-03-02 10:00")))
        savedId(repo.saveTrade(draft(BUY, msft, "30", "400", "1.00", "2026-02-10 10:00")))
        savedId(repo.saveTrade(draft(SELL, msft, "10", "450", "1.00", "2026-11-20 10:00")))
        savedId(repo.saveTrade(draft(BUY, aapl, "20", "200", "0", "2025-06-01 10:00")))
        savedId(repo.saveTrade(draft(SELL, aapl, "10", "210", "0", "2025-12-31 23:59")))
        savedId(repo.saveTrade(draft(SELL, aapl, "10", "220", "0", "2026-01-01 00:30")))
        savedId(repo.saveTrade(draft(BUY, btc, "0.03", "76900", "1.20", "2026-01-15 10:00")))
        savedId(repo.saveTrade(draft(BUY, btc, "0.04", "80500", "1.20", "2026-04-01 10:00")))
        savedId(repo.saveTrade(draft(SELL, btc, "0.015", "91200", "1.20", "2026-10-08 10:00")))
        savedId(repo.saveTrade(draft(BUY, testa, "1000", "0.25", "0.50", "2026-11-01 10:00")))

        now = at("2026-12-08 09:00")
        priceId(repo.enterPrice(btc, 9_000_000_000_000))
        now = at("2026-12-09 21:00")
        priceId(repo.enterPrice(msft, 44_680_000_000))
        now = at("2026-12-10 20:00")
        priceId(repo.enterPrice(etf, 408_600_000))

        assertEquals(RateResult.Ok, repo.setRate(USD, 7_200_000))
        assertEquals(RateResult.Ok, repo.setRate(USDT, 7_100_000))
        now = at("2026-12-11 10:00")
    }

    private suspend fun overview(): Overview =
        OverviewBuilder.build(repo.snapshot().overviewPortfolios(), repo.snapshot().rates, now, INVEST_ZONE)

    @Test
    fun `M7-10_13 the FOUR overview end to end on a real database`() = runBlocking {
        buildFour()
        val o = overview()
        assertEquals(CNY, o.base)
        assertEquals(22_383_920L, o.totalMinor)
        assertEquals(20_270_741L, o.netInvestedMinor)
        assertEquals(2_113_179L, o.plMinor)
        assertEquals(1_042L, o.returnBp)
        assertEquals(632_212L, o.realizedThisYearMinor)
        assertEquals(listOf(548, 287, 157, 8), o.portfolios.map { it.shareMille })
        assertEquals(listOf(3500, 4000, 2000, 500), o.portfolios.map { it.targetBp })
        assertEquals(emptyList<Any>(), o.missing)
        assertEquals(at("2026-12-08 09:00"), o.priceUpdatedAt)
        assertEquals(true, o.pricePartial)

        // the app passes its own clock to core: in 2027 nothing was realized "this year"
        now = at("2027-02-01 10:00")
        val next = overview()
        assertEquals(0L, next.realizedThisYearMinor)
        assertEquals(o.copy(realizedThisYearMinor = 0), next)
    }

    @Test
    fun `M7-10_14 after clearing the USD rate the snapshot gives the M7-5_06 numbers`() = runBlocking {
        buildFour()
        repo.clearRate(USD)
        assertEquals(null, settingValue(db, "invest.rate.USD"))
        val o = overview()
        assertEquals(15_950_000L, o.totalMinor)
        assertEquals(listOf(USD), o.missing)
        assertEquals(727L, o.returnBp)
        assertEquals(listOf(769, null, 220, 11), o.portfolios.map { it.shareMille })
    }
}
