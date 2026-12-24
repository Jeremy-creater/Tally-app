package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.SecurityMoveResult
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 投资仓库：市场和标的（M7-9.05～9.08）。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestSecurityRepositoryTest {
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { 1_796_000_000_000L }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private fun securityRow(id: Long): String =
        db.rawRows("SELECT portfolioId, marketId, name, code, sortOrder FROM invest_security WHERE id = ?", id).single()

    private fun rowsOf(table: String, securityId: Long): List<String> =
        db.rawRows("SELECT * FROM $table WHERE securityId = ? ORDER BY id", securityId)

    @Test
    fun `editSecurity in the same portfolio keeps the position, trades and prices`() = runBlocking {
        val p = okId(repo.createPortfolio("组合A", CNY))
        val first = okId(repo.createSecurity(p, "甲", "A"))
        val s = okId(repo.createSecurity(p, "乙", "B"))
        val last = okId(repo.createSecurity(p, "丙", "C"))
        val m = okId(repo.createMarket("A股"))
        rawBuy(db, s)
        rawPrice(db, s)
        val trades = rowsOf("invest_trade", s)
        val prices = rowsOf("invest_price", s)

        assertEquals(SecurityEditResult.Ok, repo.editSecurity(s, "新名", "NEW", m, p))

        assertEquals("$p|$m|新名|NEW|1", securityRow(s))
        assertEquals("$p|null|甲|A|0", securityRow(first))
        assertEquals("$p|null|丙|C|2", securityRow(last))
        assertEquals(trades, rowsOf("invest_trade", s))
        assertEquals(prices, rowsOf("invest_price", s))
    }

    @Test
    fun `editSecurity moving to another portfolio renumbers both from zero`() = runBlocking {
        val from = okId(repo.createPortfolio("甲", CNY))
        val to = okId(repo.createPortfolio("乙", CNY))
        val a = okId(repo.createSecurity(from, "甲一"))
        val s = okId(repo.createSecurity(from, "甲二"))
        val b = okId(repo.createSecurity(from, "甲三"))
        okId(repo.createSecurity(to, "乙一"))
        rawBuy(db, s)
        rawPrice(db, s)
        val trades = rowsOf("invest_trade", s)
        val prices = rowsOf("invest_price", s)

        assertEquals(SecurityEditResult.Ok, repo.editSecurity(s, "甲二改", "", null, to))

        fun order(portfolio: Long) =
            db.rawRows("SELECT name, sortOrder FROM invest_security WHERE portfolioId = ? ORDER BY sortOrder", portfolio)
        assertEquals(listOf("甲一|0", "甲三|1"), order(from))
        assertEquals(listOf("乙一|0", "甲二改|1"), order(to))
        assertEquals(listOf(a, b), repo.securities(from).first().map { it.id })
        assertEquals(trades, rowsOf("invest_trade", s))
        assertEquals(prices, rowsOf("invest_price", s))
    }

    @Test
    fun `every refusal of editSecurity writes nothing`() = runBlocking {
        val p = okId(repo.createPortfolio("甲", CNY))
        val usd = okId(repo.createPortfolio("美股", USD))
        val sameName = okId(repo.createPortfolio("同名", CNY))
        val sameCode = okId(repo.createPortfolio("同代码", CNY))
        val s = okId(repo.createSecurity(p, "苹果", "AAPL"))
        okId(repo.createSecurity(p, "微软", "MSFT"))
        okId(repo.createSecurity(sameName, "苹果"))
        okId(repo.createSecurity(sameCode, "别的", "AAPL"))
        rawBuy(db, s)

        suspend fun refused(expected: SecurityEditResult, name: String = "苹果", code: String = "AAPL", to: Long = p) =
            assertRefusedUnchanged(db, expected) { repo.editSecurity(s, name, code, null, to) }

        refused(SecurityEditResult.Refused(SecurityResult.NameBlank), name = "  ")
        refused(SecurityEditResult.Refused(SecurityResult.NameTooLong), name = "长".repeat(21))
        refused(SecurityEditResult.Refused(SecurityResult.NameDuplicate), name = "微软")
        refused(SecurityEditResult.Refused(SecurityResult.CodeTooLong), code = "X".repeat(17))
        refused(SecurityEditResult.Refused(SecurityResult.CodeDuplicate), code = "MSFT")
        refused(SecurityEditResult.Blocked(SecurityMoveResult.CurrencyMismatch(CNY, USD)), to = usd)
        refused(SecurityEditResult.Blocked(SecurityMoveResult.NameClash), to = sameName)
        refused(SecurityEditResult.Blocked(SecurityMoveResult.CodeClash), to = sameCode)
    }

    @Test
    fun `M7-9_05 security move rules on real rows`() = runBlocking {
        val p1 = okId(repo.createPortfolio("组合A", CNY))
        val p2 = okId(repo.createPortfolio("美股", USD))
        val p3 = okId(repo.createPortfolio("另一个", CNY))
        val p4 = okId(repo.createPortfolio("空组合", CNY))
        val s = okId(repo.createSecurity(p1, "沪深300ETF", "510300"))
        val t = okId(repo.createSecurity(p1, "测试股", "TESTA"))
        okId(repo.createSecurity(p3, "某ETF", "510300"))
        rawBuy(db, s, at = 1_795_000_000_000L)
        rawBuy(db, s, at = 1_795_100_000_000L)
        rawPrice(db, s)
        val trades = rowsOf("invest_trade", s)
        val prices = rowsOf("invest_price", s)
        assertEquals(2, trades.size)

        assertRefusedUnchanged(db, SecurityMoveResult.CurrencyMismatch(CNY, USD)) { repo.moveSecurity(s, p2) }
        assertRefusedUnchanged(db, SecurityMoveResult.CodeClash) { repo.moveSecurity(s, p3) }

        assertEquals(SecurityMoveResult.Ok, repo.moveSecurity(s, p4))
        assertEquals("$p4|null|沪深300ETF|510300|0", securityRow(s))
        assertEquals(trades, rowsOf("invest_trade", s))
        assertEquals(prices, rowsOf("invest_price", s))
        // 原组合里剩下的标的排序补齐
        assertEquals("$p1|null|测试股|TESTA|0", securityRow(t))

        assertEquals(SecurityMoveResult.Ok, repo.moveSecurity(t, p2))
        assertEquals("$p2|null|测试股|TESTA|0", securityRow(t))
        assertEquals(emptyList<InvestSecurityEntity>(), repo.securities(p1).first())
        assertEquals(listOf(s), repo.securities(p4).first().map { it.id })
    }

    @Test
    fun `M7-9_05b a move to a portfolio with the same name is refused, a move appends at the end`() = runBlocking {
        val p1 = okId(repo.createPortfolio("甲", CNY))
        val p2 = okId(repo.createPortfolio("乙", CNY))
        val s = okId(repo.createSecurity(p1, "苹果", "AAPL"))
        okId(repo.createSecurity(p2, "苹果", ""))
        okId(repo.createSecurity(p2, "微软", "MSFT"))
        assertRefusedUnchanged(db, SecurityMoveResult.NameClash) { repo.moveSecurity(s, p2) }
        // 移回自己的组合：什么都不变
        assertRefusedUnchanged(db, SecurityMoveResult.Ok) { repo.moveSecurity(s, p1) }

        val m = okId(repo.createSecurity(p1, "测试股"))
        assertEquals(SecurityMoveResult.Ok, repo.moveSecurity(m, p2))
        assertEquals(listOf("苹果|0", "微软|1", "测试股|2"), db.rawRows("SELECT name, sortOrder FROM invest_security WHERE portfolioId = ? ORDER BY sortOrder", p2))
    }

    @Test
    fun `M7-9_06 deleting a security with trades returns counts and leaves no orphans`() = runBlocking {
        val p = okId(repo.createPortfolio("组合A", CNY))
        val s1 = okId(repo.createSecurity(p, "沪深300ETF", "510300"))
        val s2 = okId(repo.createSecurity(p, "测试股", "TESTA"))
        repeat(3) { rawBuy(db, s1, at = 1_795_000_000_000L + it) }
        repeat(2) { rawPrice(db, s1, at = 1_795_000_000_000L + it) }
        repeat(2) { rawBuy(db, s2, at = 1_795_000_000_000L + it) }
        rawPrice(db, s2)
        val s2Trades = rowsOf("invest_trade", s2)
        val s2Prices = rowsOf("invest_price", s2)
        val total = investRowCount(db)

        assertEquals(SecurityCounts(3, 2), repo.deleteCounts(s1))
        assertEquals(total, investRowCount(db))
        assertEquals(SecurityCounts(3, 2), repo.deleteSecurity(s1))

        assertEquals(0L, db.rawLong("SELECT COUNT(*) FROM invest_trade WHERE securityId NOT IN (SELECT id FROM invest_security)"))
        assertEquals(0L, db.rawLong("SELECT COUNT(*) FROM invest_price WHERE securityId NOT IN (SELECT id FROM invest_security)"))
        assertEquals(s2Trades, rowsOf("invest_trade", s2))
        assertEquals(s2Prices, rowsOf("invest_price", s2))
        assertEquals(total - (3 + 2 + 1), investRowCount(db))
        assertEquals("$p|null|测试股|TESTA|0", securityRow(s2))

        assertEquals(SecurityCounts(2, 1), repo.deleteCounts(s2))
        // 没有交易的标的：数目是 0，删掉只少一行
        val lone = okId(repo.createSecurity(p, "新ETF"))
        assertEquals(SecurityCounts(0, 0), repo.deleteCounts(lone))
        val before = investRowCount(db)
        assertEquals(SecurityCounts(0, 0), repo.deleteSecurity(lone))
        assertEquals(before - 1, investRowCount(db))
    }

    @Test
    fun `M7-9_07 markets - create, refuse a duplicate, delete clears the label`() = runBlocking {
        val p = okId(repo.createPortfolio("组合A", CNY))
        val m = okId(repo.createMarket("A股"))
        assertRefusedUnchanged(db, MarketResult.Duplicate) { repo.createMarket("a股") }
        val s1 = okId(repo.createSecurity(p, "沪深300ETF", "510300", m))
        val s2 = okId(repo.createSecurity(p, "测试股", "TESTA", m))
        assertEquals(listOf(m, m), repo.securities(p).first().map { it.marketId })
        assertEquals(listOf("A股"), repo.markets().first().map { it.name })

        repo.deleteMarket(m)
        assertEquals("$p|null|沪深300ETF|510300|0", securityRow(s1))
        assertEquals("$p|null|测试股|TESTA|1", securityRow(s2))
        assertEquals(listOf(null, null), repo.securities(p).first().map { it.marketId })
        assertEquals(emptyList<InvestMarketEntity>(), repo.markets().first())
    }

    @Test
    fun `M7-9_07b market names - blank, too long, rename rules`() = runBlocking {
        val a = okId(repo.createMarket("A股"))
        val b = okId(repo.createMarket(" 美股 "))
        assertRefusedUnchanged(db, MarketResult.Blank) { repo.createMarket("　") }
        assertRefusedUnchanged(db, MarketResult.TooLong) { repo.createMarket("一二三四五六七八九十一二三") }
        assertRefusedUnchanged(db, MarketResult.Duplicate) { repo.renameMarket(a, "美股") }
        assertRefusedUnchanged(db, MarketResult.Blank) { repo.renameMarket(a, " ") }
        assertEquals(MarketResult.Ok(a), repo.renameMarket(a, "a股"))
        assertEquals(listOf("$a|a股", "$b|美股"), db.rawRows("SELECT id, name FROM invest_market ORDER BY id"))
    }

    @Test
    fun `M7-9_08 security name and code rules enforced by the repository`() = runBlocking {
        val p = okId(repo.createPortfolio("美股", USD))
        val q = okId(repo.createPortfolio("另一个美股", USD))
        okId(repo.createSecurity(p, "BTC", ""))
        assertRefusedUnchanged(db, SecurityResult.NameDuplicate) { repo.createSecurity(p, "btc", "") }
        okId(repo.createSecurity(p, "ETH", ""))
        okId(repo.createSecurity(p, "微软", "MSFT"))
        assertRefusedUnchanged(db, SecurityResult.CodeDuplicate) { repo.createSecurity(p, "Microsoft", "msft") }
        okId(repo.createSecurity(q, "Microsoft", "msft"))
        assertRefusedUnchanged(db, SecurityResult.NameBlank) { repo.createSecurity(p, " ", "X") }
        assertRefusedUnchanged(db, SecurityResult.NameTooLong) { repo.createSecurity(p, "一二三四五六七八九十一二三四五六七八九十一", "X") }
        assertRefusedUnchanged(db, SecurityResult.CodeTooLong) { repo.createSecurity(p, "长代码", "12345678901234567") }
        assertEquals(
            listOf("BTC|null|0", "ETH|null|1", "微软|MSFT|2"),
            db.rawRows("SELECT name, code, sortOrder FROM invest_security WHERE portfolioId = ? ORDER BY sortOrder", p),
        )
        assertEquals(listOf("Microsoft|msft|0"), db.rawRows("SELECT name, code, sortOrder FROM invest_security WHERE portfolioId = ?", q))
    }

    @Test
    fun `M7-9_08b editing a security checks the same rules and allows its own name and code`() = runBlocking {
        val p = okId(repo.createPortfolio("美股", USD))
        val m = okId(repo.createMarket("美股市场"))
        val msft = okId(repo.createSecurity(p, "微软", "MSFT"))
        okId(repo.createSecurity(p, "苹果", "AAPL"))
        assertEquals(SecurityResult.Ok(msft), repo.updateSecurity(msft, "微软公司", "msft", m))
        assertEquals("$p|$m|微软公司|msft|0", securityRow(msft))
        assertRefusedUnchanged(db, SecurityResult.NameDuplicate) { repo.updateSecurity(msft, "苹果", "MSFT", null) }
        assertRefusedUnchanged(db, SecurityResult.CodeDuplicate) { repo.updateSecurity(msft, "微软", "aapl", null) }
        assertEquals(SecurityResult.Ok(msft), repo.updateSecurity(msft, "微软", "", null))
        assertEquals("$p|null|微软|null|0", securityRow(msft))
    }
}
