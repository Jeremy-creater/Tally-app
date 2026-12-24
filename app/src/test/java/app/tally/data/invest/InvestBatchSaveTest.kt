package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.SellExceedsHolding
import app.tally.core.invest.TradeDraftField
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.SELL
import app.tally.core.invest.scan.BatchTrade
import app.tally.core.invest.scan.ReviewRules
import app.tally.core.invest.scan.SecurityMatch
import app.tally.core.invest.scan.SecurityPick
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.data.readInvest
import app.tally.data.writeInvest
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 识别结果的批量保存（F20-3、F20-14、F20-16～F20-18）。内存库，全部假数据；时钟固定在 2026-12-11 10:00（上海）。 */
@RunWith(AndroidJUnit4::class)
class InvestBatchSaveTest {
    private val now = at("2026-12-11 10:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)
    private val extra = mutableListOf<TallyDatabase>()

    @After
    fun close() {
        db.close()
        extra.forEach { it.close() }
    }

    private fun otherDb(): TallyDatabase = inMemoryDb().also { extra += it }
    private fun repoOf(d: TallyDatabase) = InvestRepository(d, { now }, Dispatchers.Default)

    private suspend fun portfolio(name: String = "A股", currency: app.tally.core.invest.InvestCurrency = CNY) =
        okId(repo.createPortfolio(name, currency))

    private suspend fun security(portfolio: Long, name: String = "示例ETF", code: String = "159000") =
        okId(repo.createSecurity(portfolio, name, code))

    private fun existing(id: Long) = SecurityPick.Existing(id)
    private fun fresh(portfolio: Long?, name: String, code: String? = null) = SecurityPick.New(portfolio, name, code)

    private fun row(
        pick: SecurityPick,
        type: TradeType = BUY,
        qty: String = "100",
        price: String = "2.500",
        time: String = "2026-04-07 10:11",
        fee: String = "",
        alias: String? = null,
    ) = BatchTrade(pick, CNY, type, qty, price, fee, at(time), alias)

    private fun saved(result: BatchSaveResult): List<Long> {
        assertTrue("$result", result is BatchSaveResult.Saved)
        return (result as BatchSaveResult.Saved).tradeIds
    }

    private fun dump(): List<String> = investDump(db)

    /** 被拒绝，指到第 [index] 行，库里一点没变。 */
    private suspend fun refused(rows: List<BatchTrade>, index: Int): BatchRefusal {
        val before = dump()
        val result = repo.saveBatch(rows)
        assertTrue("$result", result is BatchSaveResult.Rejected)
        assertEquals(index, (result as BatchSaveResult.Rejected).index)
        assertEquals(before, dump())
        return result.reason
    }

    private fun count(table: String) = db.rawLong("SELECT COUNT(*) FROM $table")
    private fun aliases(d: TallyDatabase = db) =
        d.rawRows("SELECT `key`, value FROM setting WHERE `key` LIKE 'invest.alias.%' ORDER BY `key`")

    @Test
    fun `B-01 three rows are saved with exact values`() = runBlocking {
        val p = portfolio()
        val s = security(p)
        val ids = saved(
            repo.saveBatch(
                listOf(
                    row(fresh(p, "AAAA"), qty = "2.5", price = "4", time = "2026-04-01 09:30"),
                    row(existing(s), qty = "300", price = "2.500", fee = "0.20", time = "2026-04-02 09:30"),
                    row(existing(s), SELL, "100", "3.000", "2026-04-03 09:30"),
                ),
            ),
        )
        assertEquals(3, ids.size)
        assertEquals("BUY|${at("2026-04-01 09:30")}|250000000|400000000|0|1000", tradeRow(db, ids[0]))
        assertEquals("BUY|${at("2026-04-02 09:30")}|30000000000|250000000|20|75000", tradeRow(db, ids[1]))
        assertEquals("SELL|${at("2026-04-03 09:30")}|10000000000|300000000|0|30000", tradeRow(db, ids[2]))
        val holdings = repo.snapshot().portfolios.single().securities.associate { it.security.name to it.metrics.position.qtyE8 }
        assertEquals(mapOf("示例ETF" to 200 * ONE_E8, "AAAA" to 250_000_000L), holdings)
    }

    @Test
    fun `B-02 an oversell in the last row rolls everything back`() = runBlocking {
        val p = portfolio()
        val s = security(p)
        val reason = refused(
            listOf(
                row(fresh(p, "示例新", "159009"), alias = "示例简称"),
                row(existing(s)),
                row(existing(s), SELL, "101", time = "2026-04-08 10:00"),
            ),
            2,
        )
        assertTrue("$reason", reason is BatchRefusal.Oversell)
        val error = (reason as BatchRefusal.Oversell).error
        assertEquals(listOf(100 * ONE_E8, 101 * ONE_E8), listOf(error.availableE8, error.wantedE8))
    }

    @Test
    fun `B-03 an invalid row or a bad new security in the middle writes nothing`() = runBlocking {
        val p = portfolio()
        val s = security(p)
        fun three(middle: BatchTrade) = listOf(row(fresh(p, "示例新")), middle, row(existing(s)))
        val price = refused(three(row(existing(s), price = "")), 1)
        assertEquals(setOf(TradeDraftField.PRICE), (price as BatchRefusal.Invalid).errors.keys)
        assertEquals(BatchRefusal.BadSecurity(SecurityResult.NameTooLong), refused(three(row(fresh(p, "示".repeat(21)))), 1))
        assertEquals(BatchRefusal.BadSecurity(SecurityResult.NameDuplicate), refused(three(row(fresh(p, "示例ETF"))), 1))
        assertEquals(BatchRefusal.BadSecurity(SecurityResult.CodeDuplicate), refused(three(row(fresh(p, "别名", "159000"))), 1))
        assertEquals(BatchRefusal.NoSecurity, refused(three(row(existing(999))), 1))
        assertEquals(BatchRefusal.NoSecurity, refused(three(row(fresh(null, "示例二"))), 1))
        assertEquals(BatchRefusal.NoSecurity, refused(three(row(SecurityPick.Unpicked)), 1))
        assertEquals(BatchRefusal.WrongCurrency, refused(three(row(existing(s)).copy(currency = USDT)), 1))
        assertEquals(BatchRefusal.WrongCurrency, refused(three(row(fresh(p, "示例二")).copy(currency = USDT)), 1))
    }

    @Test
    fun `B-04 same minute, the buy is stored first`() = runBlocking {
        val s = security(portfolio())
        val ids = saved(repo.saveBatch(listOf(row(existing(s), SELL), row(existing(s), BUY))))
        assertTrue("$ids", ids.size == 2 && ids[1] < ids[0])
        assertStoredReplays(db, s, "B-04")
        assertEquals(2L, count("invest_trade"))
    }

    @Test
    fun `B-05 only the final state has to hold`() = runBlocking {
        val s = security(portfolio())
        savedId(repo.saveTrade(draft(BUY, s, "100", "2", time = "2026-01-01 10:00")))
        savedId(repo.saveTrade(draft(SELL, s, "100", "2", time = "2026-05-01 10:00")))
        saved(
            repo.saveBatch(
                listOf(row(existing(s), SELL, "50", time = "2026-02-01 10:00"), row(existing(s), BUY, "50", time = "2026-03-01 10:00")),
            ),
        ).also { assertEquals(2, it.size) }
        assertEquals(4L, count("invest_trade"))
    }

    @Test
    fun `X-02a a sell before its buy is refused by time order`() = runBlocking {
        val s = security(portfolio())
        val reason = refused(
            listOf(row(existing(s), BUY, time = "2026-02-01 10:00"), row(existing(s), SELL, time = "2026-01-01 10:00")),
            1,
        )
        assertEquals(0L, (reason as BatchRefusal.Oversell).error.availableE8)
    }

    @Test
    fun `X-02b a backdated sell that breaks a later stored sell is refused even with a positive end`() = runBlocking {
        val s = security(portfolio())
        savedId(repo.saveTrade(draft(BUY, s, "100", "2", time = "2026-01-01 10:00")))
        savedId(repo.saveTrade(draft(SELL, s, "80", "2", time = "2026-05-01 10:00")))
        val reason = refused(
            listOf(row(existing(s), BUY, "100", time = "2026-06-01 10:00"), row(existing(s), SELL, "50", time = "2026-02-01 10:00")),
            1,
        )
        assertTrue("$reason", reason is BatchRefusal.Oversell)
    }

    private fun content(d: TallyDatabase): List<String> = d.rawRows(
        "SELECT s.name, t.type, t.occurredAt, t.qtyE8, t.priceE8, t.fee, t.gross, t.note " +
            "FROM invest_trade t JOIN invest_security s ON s.id = t.securityId",
    ).sorted()

    private suspend fun metrics(r: InvestRepository) =
        r.snapshot().portfolios.flatMap { it.securities }.associate { it.security.name to it.metrics }

    @Test
    fun `B-06 a shuffled batch ends up exactly like entering the trades one by one`(): Unit = runBlocking {
        repeat(25) { round ->
            val rnd = Random(round.toLong())
            val batchDb = otherDb()
            val oneDb = otherDb()
            val batchRepo = repoOf(batchDb)
            val oneRepo = repoOf(oneDb)
            val names = List(1 + rnd.nextInt(3)) { "示例$it" }
            val ids = names.map { name ->
                listOf(batchRepo, oneRepo).map { r ->
                    val p = r.snapshot().portfolios.firstOrNull()?.portfolio?.id ?: okId(r.createPortfolio("A股", CNY))
                    okId(r.createSecurity(p, name))
                }
            }
            val held = IntArray(names.size)
            val trades = List(1 + rnd.nextInt(12)) { i ->
                val s = rnd.nextInt(names.size)
                val sell = held[s] > 0 && rnd.nextInt(3) == 0
                val qty = if (sell) 1 + rnd.nextInt(held[s]) else 1 + rnd.nextInt(500)
                held[s] += if (sell) -qty else qty
                Triple(s, if (sell) SELL else BUY, Triple("$qty", "${1 + rnd.nextInt(20)}.${rnd.nextInt(10)}", "2026-03-%02d 10:00".format(i + 1)))
            }
            for ((s, type, t) in trades) {
                savedId(oneRepo.saveTrade(draft(type, ids[s][1], t.first, t.second, "0.10", t.third)))
            }
            val rows = trades.map { (s, type, t) -> row(existing(ids[s][0]), type, t.first, t.second, t.third, "0.10") }
                .shuffled(kotlin.random.Random(round))
            assertEquals(rows.size, saved(batchRepo.saveBatch(rows)).size)
            assertEquals("round $round", content(oneDb), content(batchDb))
            assertEquals("round $round", metrics(oneRepo), metrics(batchRepo))
        }
    }

    @Test
    fun `B-07 a time after the ledger clock is refused`() = runBlocking {
        val s = security(portfolio())
        val reason = refused(listOf(row(existing(s)), row(existing(s), time = "2026-12-11 10:01")), 1)
        assertEquals(setOf(TradeDraftField.TIME), (reason as BatchRefusal.Invalid).errors.keys)
    }

    @Test
    fun `B-08 one new security per identity and portfolio`() = runBlocking {
        val p = portfolio()
        val q = portfolio("另一个")
        saved(
            repo.saveBatch(
                listOf(row(fresh(p, "示例X", "159002")), row(fresh(p, "示例x")), row(fresh(p, "示例Y", "159002"))),
            ),
        )
        assertEquals(listOf("示例X|159002"), db.rawRows("SELECT name, code FROM invest_security"))
        assertEquals(3L, count("invest_trade"))
        saved(repo.saveBatch(listOf(row(fresh(p, "示例Z")), row(fresh(q, "示例Z")))))
        assertEquals(3L, count("invest_security"))
    }

    @Test
    fun `B-08b a code read on a later row is kept, two different codes are not merged`() = runBlocking {
        val p = portfolio()
        saved(repo.saveBatch(listOf(row(fresh(p, "示例W")), row(fresh(p, "示例W", "159005")))))
        assertEquals(listOf("示例W|159005"), db.rawRows("SELECT name, code FROM invest_security"))
        assertEquals(
            BatchRefusal.BadSecurity(SecurityResult.NameDuplicate),
            refused(listOf(row(fresh(p, "示例V", "111111")), row(fresh(p, "示例V", "222222"))), 1),
        )
    }

    @Test
    fun `B-09 an empty batch writes nothing`() = runBlocking {
        security(portfolio())
        val before = dump()
        assertEquals(BatchSaveResult.Saved(emptyList()), repo.saveBatch(emptyList()))
        assertEquals(before, dump())
    }

    @Test
    fun `B-10 two calls at once save the batch once`() = runBlocking {
        val p = portfolio()
        val s = security(p)
        savedId(repo.saveTrade(draft(BUY, s, "100", "2", time = "2026-01-01 10:00")))
        val rows = listOf(row(fresh(p, "AAAA")), row(existing(s), SELL, "100"))
        val results = listOf(async(Dispatchers.Default) { repo.saveBatch(rows) }, async(Dispatchers.Default) { repo.saveBatch(rows) }).awaitAll()
        assertEquals(1, results.count { it is BatchSaveResult.Saved })
        assertEquals(1, results.count { it is BatchSaveResult.Rejected })
        assertEquals(2L, count("invest_security"))
        assertEquals(3L, count("invest_trade"))
        assertStoredReplays(db, s, "B-10")
    }

    private suspend fun restored(): TallyDatabase = otherDb().also { it.writeInvest(db.readInvest()) }

    @Test
    fun `B-11 the alias is stored on success and survives backup and restore`() = runBlocking {
        val s = security(portfolio())
        saved(repo.saveBatch(listOf(row(existing(s), alias = "示例简称"))))
        assertEquals(listOf("invest.alias.示例简称|$s"), aliases())
        val library = repoOf(restored()).scanLibrary()
        assertEquals(SecurityMatch.Found(s), ReviewRules.match("示例简称", null, CNY, library))
        assertEquals("示例ETF", library.securities.single { it.id == s }.name)
    }

    @Test
    fun `B-11b a manual match replaces an alias that differs only in case`() = runBlocking {
        val p = portfolio()
        val a = security(p)
        val b = security(p, "示例B", "159003")
        saved(repo.saveBatch(listOf(row(existing(a), alias = "abc"))))
        saved(repo.saveBatch(listOf(row(existing(b), alias = "ABC"))))
        assertEquals(listOf("invest.alias.ABC|$b"), aliases())
    }

    @Test
    fun `B-12 a deleted security takes its aliases, so a reused id is not matched`() = runBlocking {
        val p = portfolio()
        security(p)
        val gone = security(p, "示例B", "159003")
        saved(repo.saveBatch(listOf(row(existing(gone), alias = "示例简称"))))
        repo.deleteSecurity(gone)
        val after = restored()
        val again = okId(repoOf(after).createSecurity(p, "示例C", "159004"))
        assertEquals(gone, again)
        assertEquals(SecurityMatch.NotFound, ReviewRules.match("示例简称", null, CNY, repoOf(after).scanLibrary()))
    }

    @Test
    fun `X-11 deleting one security keeps the other aliases`() = runBlocking {
        val p = portfolio()
        val kept = security(p)
        val gone = security(p, "示例B", "159003")
        saved(repo.saveBatch(listOf(row(existing(kept), alias = "甲简称"), row(existing(gone), alias = "乙简称"))))
        repo.deleteSecurity(gone)
        assertEquals(listOf("invest.alias.甲简称|$kept"), aliases())
    }

    @Test
    fun `B-13 wiping the ledger removes every alias`() = runBlocking {
        val p = portfolio()
        val s = security(p)
        saved(repo.saveBatch(listOf(row(existing(s), alias = "示例简称"))))
        repo.wipe()
        assertEquals(emptyList<String>(), aliases(restored()))
    }

    @Test
    fun `the library lists portfolios, securities and trades for the review page`() = runBlocking {
        val p = portfolio()
        val s = security(p)
        saved(repo.saveBatch(listOf(row(existing(s)))))
        val library = repo.scanLibrary()
        assertEquals(listOf(app.tally.core.invest.PortfolioRef(p, CNY)), library.portfolios)
        assertEquals(listOf(app.tally.core.invest.scan.ScanSecurity(s, p, "示例ETF", "159000")), library.securities)
        assertEquals(listOf(at("2026-04-07 10:11")), library.trades.map { it.occurredAt })
    }


    @Test
    fun `B-10 one row matching two new securities rejects the whole batch`() = runBlocking {
        val p = portfolio()
        val rows = listOf(
            row(fresh(p, "示例A", "111111")), row(fresh(p, "示例B", "222222")), row(fresh(p, "示例A", "222222")),
        )
        assertEquals(BatchRefusal.BadSecurity(SecurityResult.NameDuplicate), refused(rows, 2))
    }

    @Test
    fun `B-11 a code already used by a stored security cannot be adopted`() = runBlocking {
        val p = portfolio()
        security(p)
        val reason = refused(listOf(row(fresh(p, "示例新")), row(fresh(p, "示例新", "159000"))), 1)
        assertTrue("$reason", reason is BatchRefusal.BadSecurity)
    }
}
