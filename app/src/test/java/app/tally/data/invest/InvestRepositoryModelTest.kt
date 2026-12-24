package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestNameResult
import app.tally.core.invest.MarketName
import app.tally.core.invest.PortfolioCurrencyChangeResult
import app.tally.core.invest.PortfolioRef
import app.tally.core.invest.PortfolioRules
import app.tally.core.invest.PortfolioTargetResult
import app.tally.core.invest.SecurityCodeResult
import app.tally.core.invest.SecurityKey
import app.tally.core.invest.SecurityMoveResult
import app.tally.core.invest.SecurityNameResult
import app.tally.core.invest.SecurityRules
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M7-9.09：随机的一串操作（种子 1..40，每个种子 40 步），每一步之后库和一个参考模型完全一致，
 * 组合排序连续、名字不重复，被拒绝的操作一点不改库。模型用 WI-7 的规则加每个标的的交易笔数。
 *
 * 交易的仓库在下一个工作项（WI-10）才有，这里的“记一笔买入”“删一笔交易”直接写原始 SQL：
 * 记买入总是成功；删交易在标的没有交易时算“被拒绝”（什么都不做）。
 */
@RunWith(AndroidJUnit4::class)
class InvestRepositoryModelTest {
    private enum class Op { P_CREATE, P_RENAME, P_MOVE, P_DELETE, P_CURRENCY, M_CREATE, M_DELETE, S_CREATE, S_RENAME, S_MOVE, S_DELETE, T_SAVE, T_DELETE }

    private data class MP(val id: Long, var name: String, var currency: InvestCurrency, var targetBp: Int?)
    private data class MS(val id: Long, var marketId: Long?, var name: String, var code: String?)

    /** 参考模型：组合按顺序，每个组合里的标的按顺序，市场，每个标的的交易笔数。 */
    private class Model {
        val portfolios = mutableListOf<MP>()
        val markets = linkedMapOf<Long, String>()
        val securities = linkedMapOf<Long, MutableList<MS>>()
        val trades = mutableMapOf<Long, Int>()

        fun listOf(pid: Long): MutableList<MS> = securities.getOrPut(pid) { mutableListOf() }
        fun portfolioOf(sid: Long): Long = securities.entries.first { (_, l) -> l.any { it.id == sid } }.key
        fun security(sid: Long): MS = securities.values.flatten().first { it.id == sid }
        fun allSecurityIds(): List<Long> = securities.values.flatten().map { it.id }
        fun keys(pid: Long): List<SecurityKey> = listOf(pid).map { SecurityKey(it.id, it.name, it.code) }
        fun currency(pid: Long): InvestCurrency = portfolios.first { it.id == pid }.currency
        fun tradeCount(sid: Long): Int = trades[sid] ?: 0

        fun projection(): List<String> = (
            portfolios.mapIndexed { i, p -> "P|${p.id}|${p.name}|${p.currency}|${p.targetBp}|$i" } +
                markets.map { (id, name) -> "M|$id|$name" } +
                securities.flatMap { (pid, list) -> list.mapIndexed { i, s -> "S|${s.id}|$pid|${s.marketId}|${s.name}|${s.code}|$i" } } +
                trades.filter { it.value > 0 }.map { (sid, n) -> "T|$sid|$n" }
            ).sorted()
    }

    private fun dbProjection(db: TallyDatabase): List<String> = (
        db.rawRows("SELECT 'P', id, name, currency, targetBp, sortOrder FROM invest_portfolio") +
            db.rawRows("SELECT 'M', id, name FROM invest_market") +
            db.rawRows("SELECT 'S', id, portfolioId, marketId, name, code, sortOrder FROM invest_security") +
            db.rawRows("SELECT 'T', securityId, COUNT(*) FROM invest_trade GROUP BY securityId")
        ).sorted()

    private val portfolioNames = listOf("组合A", "组合a", "美股", "Crypto", "CRYPTO", " ", "一二三四五六七八九十一二三")
    private val securityNames = listOf("BTC", "btc", "ETH", "微软", "Microsoft", " ", "沪深300ETF")
    private val codes = listOf("", "MSFT", "msft", "510300", " ", "12345678901234567")
    private val marketNames = listOf("A股", "a股", "美股", "港股", " ")
    private val currencies = listOf(InvestCurrency.CNY, InvestCurrency.USD, InvestCurrency.HKD)
    private val targets = listOf(null, 0, 35, 100, 101)

    private val accepted = mutableMapOf<Op, Int>()
    private val refused = mutableMapOf<Op, Int>()
    private var currencyRefusedFirstHasNoTrades = 0

    private fun nameResult(r: InvestNameResult): PortfolioResult? = when (r) {
        is InvestNameResult.Ok -> null
        InvestNameResult.Blank -> PortfolioResult.Blank
        InvestNameResult.TooLong -> PortfolioResult.TooLong
        InvestNameResult.Duplicate -> PortfolioResult.Duplicate
    }

    private fun marketResult(r: InvestNameResult): MarketResult? = when (r) {
        is InvestNameResult.Ok -> null
        InvestNameResult.Blank -> MarketResult.Blank
        InvestNameResult.TooLong -> MarketResult.TooLong
        InvestNameResult.Duplicate -> MarketResult.Duplicate
    }

    private fun securityResult(name: SecurityNameResult, code: SecurityCodeResult): SecurityResult? = when (name) {
        SecurityNameResult.NameBlank -> SecurityResult.NameBlank
        SecurityNameResult.NameTooLong -> SecurityResult.NameTooLong
        SecurityNameResult.NameDuplicate -> SecurityResult.NameDuplicate
        is SecurityNameResult.Ok -> when (code) {
            SecurityCodeResult.CodeTooLong -> SecurityResult.CodeTooLong
            SecurityCodeResult.CodeDuplicate -> SecurityResult.CodeDuplicate
            is SecurityCodeResult.Ok -> null
        }
    }

    private fun pickOp(rnd: Random, m: Model): Op {
        val needsPortfolio = setOf(Op.P_RENAME, Op.P_MOVE, Op.P_DELETE, Op.P_CURRENCY, Op.S_CREATE)
        val needsSecurity = setOf(Op.S_RENAME, Op.S_MOVE, Op.S_DELETE, Op.T_SAVE, Op.T_DELETE)
        val weighted = listOf(
            Op.P_CREATE to 3, Op.P_RENAME to 2, Op.P_MOVE to 2, Op.P_DELETE to 2, Op.P_CURRENCY to 4,
            Op.M_CREATE to 2, Op.M_DELETE to 1,
            Op.S_CREATE to 6, Op.S_RENAME to 2, Op.S_MOVE to 3, Op.S_DELETE to 1, Op.T_SAVE to 4, Op.T_DELETE to 2,
        ).filter { (op, _) ->
            (op !in needsPortfolio || m.portfolios.isNotEmpty()) &&
                (op !in needsSecurity || m.allSecurityIds().isNotEmpty()) &&
                (op != Op.M_DELETE || m.markets.isNotEmpty())
        }
        var r = rnd.nextInt(weighted.sumOf { it.second })
        for ((op, w) in weighted) {
            if (r < w) return op
            r -= w
        }
        error("unreachable")
    }

    private fun count(op: Op, ok: Boolean) {
        val map = if (ok) accepted else refused
        map[op] = (map[op] ?: 0) + 1
    }

    private fun checkInvariants(db: TallyDatabase, m: Model, context: String) {
        val orders = db.rawRows("SELECT sortOrder FROM invest_portfolio ORDER BY sortOrder").map { it.toInt() }
        assertEquals("$context: portfolio sortOrder", orders.indices.toList(), orders)
        val pNames = db.rawRows("SELECT name FROM invest_portfolio").map { it.lowercase() }
        assertEquals("$context: portfolio names unique", pNames.size, pNames.toSet().size)
        for (pid in db.rawRows("SELECT id FROM invest_portfolio").map { it.toLong() }) {
            val so = db.rawRows("SELECT sortOrder FROM invest_security WHERE portfolioId = ? ORDER BY sortOrder", pid).map { it.toInt() }
            assertEquals("$context: security sortOrder in $pid", so.indices.toList(), so)
            val names = db.rawRows("SELECT name FROM invest_security WHERE portfolioId = ?", pid).map { it.lowercase() }
            assertEquals("$context: security names unique in $pid", names.size, names.toSet().size)
            val cs = db.rawRows("SELECT code FROM invest_security WHERE portfolioId = ? AND code IS NOT NULL", pid).map { it.lowercase() }
            assertEquals("$context: codes unique in $pid", cs.size, cs.toSet().size)
            assertTrue("$context: no empty code stored", cs.none { it.isBlank() })
        }
        assertEquals("$context: projection", m.projection(), dbProjection(db))
    }

    /** 跑一步：算出模型预期，调用仓库，比较结果，更新模型。返回这一步是否被接受。 */
    private suspend fun step(db: TallyDatabase, repo: InvestRepository, m: Model, rnd: Random, op: Op): Boolean {
        fun anyPortfolio() = m.portfolios[rnd.nextInt(m.portfolios.size)]
        fun anySecurity() = m.allSecurityIds().let { it[rnd.nextInt(it.size)] }
        fun others(selfId: Long? = null) = m.portfolios.filter { it.id != selfId }.associate { it.id to it.name }
        return when (op) {
            Op.P_CREATE -> {
                val name = portfolioNames.random(rnd)
                val currency = currencies.random(rnd)
                val target = targets.random(rnd)
                val nameCheck = PortfolioRules.name(name, others())
                val targetCheck = PortfolioRules.target(target)
                val expected = nameResult(nameCheck) ?: if (targetCheck is PortfolioTargetResult.OutOfRange) PortfolioResult.OutOfRange else null
                val actual = repo.createPortfolio(name, currency, target)
                if (expected != null) {
                    assertEquals("$op $name $target", expected, actual)
                    false
                } else {
                    val id = okId(actual)
                    m.portfolios += MP(id, (nameCheck as InvestNameResult.Ok).name, currency, (targetCheck as PortfolioTargetResult.Ok).targetBp)
                    true
                }
            }
            Op.P_RENAME -> {
                val p = anyPortfolio()
                val name = portfolioNames.random(rnd)
                val check = PortfolioRules.name(name, others(p.id), p.id)
                val expected = nameResult(check) ?: PortfolioResult.Ok(p.id)
                assertEquals("$op ${p.id} $name", expected, repo.renamePortfolio(p.id, name))
                if (check is InvestNameResult.Ok) p.name = check.name
                check is InvestNameResult.Ok
            }
            Op.P_MOVE -> {
                val p = anyPortfolio()
                val to = rnd.nextInt(-1, m.portfolios.size + 1)
                repo.movePortfolio(p.id, to)
                m.portfolios.remove(p)
                m.portfolios.add(to.coerceIn(0, m.portfolios.size), p)
                true
            }
            Op.P_DELETE -> {
                val p = anyPortfolio()
                val n = m.listOf(p.id).size
                val expected = if (n > 0) PortfolioResult.NotEmpty(n) else PortfolioResult.Ok(p.id)
                assertEquals("$op ${p.id}", expected, repo.deletePortfolio(p.id))
                if (n == 0) {
                    m.portfolios.remove(p)
                    m.securities.remove(p.id)
                }
                n == 0
            }
            Op.P_CURRENCY -> {
                val p = anyPortfolio()
                val to = currencies.random(rnd)
                val list = m.listOf(p.id)
                val anyTrades = list.any { m.tradeCount(it.id) > 0 }
                val rule = PortfolioRules.currencyChange(p.currency, to, anyTrades)
                val expected = if (rule == PortfolioCurrencyChangeResult.HasTrades) PortfolioResult.HasTrades else PortfolioResult.Ok(p.id)
                assertEquals("$op ${p.id} ${p.currency}->$to", expected, repo.setPortfolioCurrency(p.id, to))
                if (rule == PortfolioCurrencyChangeResult.Ok) {
                    p.currency = to
                } else if (m.tradeCount(list.first().id) == 0) {
                    currencyRefusedFirstHasNoTrades++
                }
                rule == PortfolioCurrencyChangeResult.Ok
            }
            Op.M_CREATE -> {
                val name = marketNames.random(rnd)
                val check = MarketName.validate(name, m.markets)
                val expected = marketResult(check)
                val actual = repo.createMarket(name)
                if (expected != null) {
                    assertEquals("$op $name", expected, actual)
                    false
                } else {
                    m.markets[okId(actual)] = (check as InvestNameResult.Ok).name
                    true
                }
            }
            Op.M_DELETE -> {
                val id = m.markets.keys.random(rnd)
                repo.deleteMarket(id)
                m.markets.remove(id)
                m.securities.values.flatten().filter { it.marketId == id }.forEach { it.marketId = null }
                true
            }
            Op.S_CREATE -> {
                val p = anyPortfolio()
                val name = securityNames.random(rnd)
                val code = codes.random(rnd)
                val market = if (m.markets.isEmpty() || rnd.nextBoolean()) null else m.markets.keys.random(rnd)
                val nameCheck = SecurityRules.name(name, m.keys(p.id))
                val codeCheck = SecurityRules.code(code, m.keys(p.id))
                val expected = securityResult(nameCheck, codeCheck)
                val actual = repo.createSecurity(p.id, name, code, market)
                if (expected != null) {
                    assertEquals("$op $name $code", expected, actual)
                    false
                } else {
                    m.listOf(p.id) += MS(okId(actual), market, (nameCheck as SecurityNameResult.Ok).name, (codeCheck as SecurityCodeResult.Ok).code)
                    true
                }
            }
            Op.S_RENAME -> {
                val sid = anySecurity()
                val s = m.security(sid)
                val pid = m.portfolioOf(sid)
                val name = securityNames.random(rnd)
                val code = if (rnd.nextInt(3) == 0) codes.random(rnd) else s.code.orEmpty()
                val nameCheck = SecurityRules.name(name, m.keys(pid), sid)
                val codeCheck = SecurityRules.code(code, m.keys(pid), sid)
                val expected = securityResult(nameCheck, codeCheck) ?: SecurityResult.Ok(sid)
                assertEquals("$op $sid $name $code", expected, repo.updateSecurity(sid, name, code, s.marketId))
                if (expected is SecurityResult.Ok) {
                    s.name = (nameCheck as SecurityNameResult.Ok).name
                    s.code = (codeCheck as SecurityCodeResult.Ok).code
                }
                expected is SecurityResult.Ok
            }
            Op.S_MOVE -> {
                val sid = anySecurity()
                val s = m.security(sid)
                val from = m.portfolioOf(sid)
                val to = anyPortfolio().id
                val expected = SecurityRules.move(
                    SecurityKey(sid, s.name, s.code),
                    m.tradeCount(sid) > 0,
                    PortfolioRef(from, m.currency(from)),
                    PortfolioRef(to, m.currency(to)),
                    m.keys(to),
                )
                // 模型规则：有交易的标的移到别的币种组合一定被拒
                if (m.tradeCount(sid) > 0 && m.currency(from) != m.currency(to)) {
                    assertTrue(expected is SecurityMoveResult.CurrencyMismatch)
                }
                assertEquals("$op $sid $from->$to", expected, repo.moveSecurity(sid, to))
                if (expected == SecurityMoveResult.Ok && from != to) {
                    m.listOf(from).remove(s)
                    m.listOf(to) += s
                }
                // 移回自己的组合算“没动”，记作被拒绝（库不变）
                expected == SecurityMoveResult.Ok && from != to
            }
            Op.S_DELETE -> {
                val sid = anySecurity()
                assertEquals("$op $sid", SecurityCounts(m.tradeCount(sid), 0), repo.deleteSecurity(sid))
                m.listOf(m.portfolioOf(sid)).removeAll { it.id == sid }
                m.trades.remove(sid)
                true
            }
            Op.T_SAVE -> {
                val sid = anySecurity()
                rawBuy(db, sid, qtyE8 = (1L + rnd.nextInt(100)) * 100_000_000L)
                m.trades[sid] = m.tradeCount(sid) + 1
                true
            }
            Op.T_DELETE -> {
                val sid = anySecurity()
                if (m.tradeCount(sid) == 0) {
                    false
                } else {
                    db.openHelper.writableDatabase.execSQL(
                        "DELETE FROM invest_trade WHERE id = (SELECT MAX(id) FROM invest_trade WHERE securityId = ?)",
                        arrayOf<Any?>(sid),
                    )
                    m.trades[sid] = m.tradeCount(sid) - 1
                    true
                }
            }
        }
    }

    @Test
    fun `M7-9_09 random operations keep the invariants and match a reference model`() = runBlocking {
        for (seed in 1..40) {
            val db = inMemoryDb()
            try {
                val repo = InvestRepository(db, { 1_796_000_000_000L }, Dispatchers.Default)
                val m = Model()
                val rnd = Random(seed)
                repeat(40) { i ->
                    val op = pickOp(rnd, m)
                    val before = investDump(db)
                    val ok = try {
                        step(db, repo, m, rnd, op)
                    } catch (e: AssertionError) {
                        fail("seed $seed step $i $op: ${e.message}")
                        false
                    }
                    count(op, ok)
                    if (!ok) assertEquals("seed $seed step $i: refused $op changed the DB", before, investDump(db))
                    checkInvariants(db, m, "seed $seed step $i $op")
                }
            } finally {
                db.close()
            }
        }
        // 每种操作都既有成功也有被拒；本来就拒不了的（排序、删市场、删标的、记买入）只要求成功过
        val cannotBeRefused = setOf(Op.P_MOVE, Op.M_DELETE, Op.S_DELETE, Op.T_SAVE)
        for (op in Op.entries) {
            assertTrue("$op never accepted: $accepted", (accepted[op] ?: 0) > 0)
            if (op !in cannotBeRefused) assertTrue("$op never refused: $refused", (refused[op] ?: 0) > 0)
        }
        assertTrue("setCurrency refusals with a tradeless first security: $currencyRefusedFirstHasNoTrades", currencyRefusedFirstHasNoTrades >= 5)
    }
}
