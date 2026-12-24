package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 投资仓库：组合的增删改、排序和拒绝（M7-9.01～9.04、9.11、9.12）。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestPortfolioRepositoryTest {
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { NOW }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private fun portfolioRows(): List<String> =
        db.rawRows("SELECT name, currency, targetBp, sortOrder FROM invest_portfolio ORDER BY sortOrder, id")

    private fun currencyOf(id: Long): String = db.rawRows("SELECT currency FROM invest_portfolio WHERE id = ?", id).single()

    @Test
    fun `M7-9_01 create, rename, reorder and delete portfolios`() = runBlocking {
        val a = okId(repo.createPortfolio("组合A", CNY, 35))
        val b = okId(repo.createPortfolio("组合B", USD))
        val c = okId(repo.createPortfolio("组合C", USDT, 20))
        assertEquals(listOf("组合A|CNY|3500|0", "组合B|USD|null|1", "组合C|USDT|2000|2"), portfolioRows())

        assertEquals(PortfolioResult.Ok(b), repo.renamePortfolio(b, "美股"))
        repo.movePortfolio(c, 0)
        assertEquals(listOf("组合C|USDT|2000|0", "组合A|CNY|3500|1", "美股|USD|null|2"), portfolioRows())

        assertEquals(PortfolioResult.Ok(a), repo.deletePortfolio(a))
        assertEquals(listOf("组合C|USDT|2000|0", "美股|USD|null|1"), portfolioRows())

        val flowed = repo.portfolios().first().map { "${it.name}|${it.currency}|${it.targetBp}|${it.sortOrder}" }
        assertEquals(portfolioRows(), flowed)
        assertEquals(listOf(c, b), repo.portfolios().first().map { it.id })
    }

    @Test
    fun `M7-9_01b reorder clamps the index and keeps sortOrder contiguous`() = runBlocking {
        val ids = listOf("甲", "乙", "丙", "丁").map { okId(repo.createPortfolio(it, CNY)) }
        repo.movePortfolio(ids[0], 99)
        assertEquals(listOf("乙|0", "丙|1", "丁|2", "甲|3"), db.rawRows("SELECT name, sortOrder FROM invest_portfolio ORDER BY sortOrder"))
        repo.movePortfolio(ids[3], -5)
        assertEquals(listOf("丁|0", "乙|1", "丙|2", "甲|3"), db.rawRows("SELECT name, sortOrder FROM invest_portfolio ORDER BY sortOrder"))
        repo.movePortfolio(ids[2], 2)
        assertEquals(listOf("丁|0", "乙|1", "丙|2", "甲|3"), db.rawRows("SELECT name, sortOrder FROM invest_portfolio ORDER BY sortOrder"))
        repo.deletePortfolio(ids[1])
        assertEquals(listOf("丁|0", "丙|1", "甲|2"), db.rawRows("SELECT name, sortOrder FROM invest_portfolio ORDER BY sortOrder"))
    }

    @Test
    fun `M7-9_02 refused portfolio writes change nothing`() = runBlocking {
        val p = okId(repo.createPortfolio("组合A", CNY))
        okId(repo.createSecurity(p, "沪深300ETF", "510300"))

        assertRefusedUnchanged(db, PortfolioResult.Duplicate) { repo.createPortfolio("组合a", USD) }
        assertRefusedUnchanged(db, PortfolioResult.TooLong) { repo.createPortfolio("一二三四五六七八九十一二三", CNY) }
        assertRefusedUnchanged(db, PortfolioResult.OutOfRange) { repo.createPortfolio("x", CNY, 101) }
        assertRefusedUnchanged(db, PortfolioResult.OutOfRange) { repo.createPortfolio("x", CNY, -1) }
        assertRefusedUnchanged(db, PortfolioResult.NotEmpty(1)) { repo.deletePortfolio(p) }
        assertRefusedUnchanged(db, PortfolioResult.Blank) { repo.renamePortfolio(p, "  ") }
        assertEquals(listOf("组合A|CNY|null|0"), portfolioRows())
    }

    @Test
    fun `M7-9_03 a currency change is refused once there are trades, allowed before`() = runBlocking {
        val p = okId(repo.createPortfolio("组合A", CNY))
        val s = okId(repo.createSecurity(p, "沪深300ETF", "510300"))

        assertEquals(PortfolioResult.Ok(p), repo.setPortfolioCurrency(p, USD))
        assertEquals("USD", currencyOf(p))

        rawBuy(db, s)
        assertRefusedUnchanged(db, PortfolioResult.HasTrades) { repo.setPortfolioCurrency(p, HKD) }
        assertEquals("USD", currencyOf(p))
        // 币种没变总是可以
        assertEquals(PortfolioResult.Ok(p), repo.setPortfolioCurrency(p, USD))
        assertEquals("USD", currencyOf(p))
    }

    @Test
    fun `M7-9_04 renaming to the same name in another case is saved`() = runBlocking {
        val p = okId(repo.createPortfolio("Crypto", USDT))
        assertEquals(PortfolioResult.Ok(p), repo.renamePortfolio(p, "CRYPTO"))
        assertEquals(listOf("CRYPTO"), db.rawRows("SELECT name FROM invest_portfolio"))
        // 名字去掉首尾空白后存
        assertEquals(PortfolioResult.Ok(p), repo.renamePortfolio(p, "  加密  "))
        assertEquals(listOf("加密"), db.rawRows("SELECT name FROM invest_portfolio"))
    }

    @Test
    fun `M7-9_12a the currency check sees a trade on the second security`() = runBlocking {
        val p = okId(repo.createPortfolio("组合A", CNY))
        okId(repo.createSecurity(p, "新ETF"))
        val s2 = okId(repo.createSecurity(p, "沪深300ETF", "510300"))
        rawBuy(db, s2, qtyE8 = 10_000_000_000, priceE8 = 100_000_000)
        assertRefusedUnchanged(db, PortfolioResult.HasTrades) { repo.setPortfolioCurrency(p, USD) }
        assertEquals("CNY", currencyOf(p))
    }

    @Test
    fun `M7-9_12b the currency check sees a trade on the first security`() = runBlocking {
        val p = okId(repo.createPortfolio("组合A", CNY))
        val s1 = okId(repo.createSecurity(p, "新ETF"))
        okId(repo.createSecurity(p, "沪深300ETF", "510300"))
        rawBuy(db, s1)
        assertRefusedUnchanged(db, PortfolioResult.HasTrades) { repo.setPortfolioCurrency(p, USD) }
        assertEquals("CNY", currencyOf(p))
    }

    @Test
    fun `M7-9_12c trades removed with a deleted security no longer block the change`() = runBlocking {
        val p = okId(repo.createPortfolio("组合A", CNY))
        okId(repo.createSecurity(p, "新ETF"))
        okId(repo.createSecurity(p, "沪深300ETF", "510300"))
        val s3 = okId(repo.createSecurity(p, "某指数"))
        rawBuy(db, s3)
        assertEquals(SecurityCounts(1, 0), repo.deleteSecurity(s3))
        assertEquals(PortfolioResult.Ok(p), repo.setPortfolioCurrency(p, USD))
        assertEquals("USD", currencyOf(p))
    }

    @Test
    fun `M7-9_14 the editor saves name, currency, target and colour together, or nothing`() = runBlocking {
        val p = okId(repo.createPortfolio("组合A", CNY, 35, "red"))
        okId(repo.createPortfolio("美股", USD))
        assertEquals(PortfolioResult.Ok(p), repo.updatePortfolio(p, " 沪深 ", HKD, 0, null))
        assertEquals(
            listOf("沪深|HKD|0|0|null", "美股|USD|null|1|null"),
            db.rawRows("SELECT name, currency, targetBp, sortOrder, colorKey FROM invest_portfolio ORDER BY sortOrder"),
        )
        assertEquals(PortfolioResult.Ok(p), repo.updatePortfolio(p, "沪深", HKD, 100, "blue"))
        assertEquals(listOf("沪深|HKD|10000|blue"), db.rawRows("SELECT name, currency, targetBp, colorKey FROM invest_portfolio WHERE id = ?", p))

        // 任何一项不行，整个不写（名字、目标、币种都不改）
        assertRefusedUnchanged(db, PortfolioResult.Duplicate) { repo.updatePortfolio(p, "美股", CNY, 10, "green") }
        assertRefusedUnchanged(db, PortfolioResult.OutOfRange) { repo.updatePortfolio(p, "新名", CNY, 101, "green") }
        val s = okId(repo.createSecurity(p, "腾讯", "00700"))
        rawBuy(db, s)
        assertRefusedUnchanged(db, PortfolioResult.HasTrades) { repo.updatePortfolio(p, "新名", CNY, 10, "green") }
        // 有交易时币种不变，其他项照样能改
        assertEquals(PortfolioResult.Ok(p), repo.updatePortfolio(p, "港股", HKD, null, null))
        assertEquals(listOf("港股|HKD|null|null"), db.rawRows("SELECT name, currency, targetBp, colorKey FROM invest_portfolio WHERE id = ?", p))
    }

    @Test
    fun `M7-9_11 the portfolio Flow emits after each write`() = runBlocking {
        val seen = Channel<List<String>>(Channel.UNLIMITED)
        val job = launch(Dispatchers.Default) {
            repo.portfolios().collect { list -> seen.send(list.map { it.name }) }
            seen.close()
        }
        suspend fun next(): List<String>? = withTimeout(5_000) { seen.receiveCatching().getOrNull() }

        assertEquals(emptyList<String>(), next())
        okId(repo.createPortfolio("组合A", CNY))
        assertEquals(listOf("组合A"), next())
        okId(repo.createPortfolio("组合B", USD))
        assertEquals(listOf("组合A", "组合B"), next())
        job.cancel()
    }

    private companion object {
        const val NOW = 1_796_000_000_000L
    }
}
