package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M7-10.07：改一笔再改回去，快照和库都跟原来一模一样（包括改类型，L1）。
 * 种子 1..25，每个种子：同币种的 2 个标的各 8 笔合法交易；随机改一笔（类型、时间、数量、价格、手续费或标的），
 * 再用原来的内容改回去。至少 5 个种子改的是类型。被拒绝的尝试一点不改库。假数据。
 */
@RunWith(AndroidJUnit4::class)
class InvestTradeRevertTest {
    private enum class Kind { TYPE, TIME, QTY, PRICE, FEE, SECURITY }

    private val now = at("2026-12-11 10:00")

    /** 数量、价格、手续费用“百分之一”为单位生成，写成两位小数的文本。 */
    private fun hundredths(v: Long): String = "${v / 100}.${(v % 100).toString().padStart(2, '0')}"

    /** 一个标的的 8 笔合法交易（第一笔是买入；卖出不超过当时的持仓），按时间先后。 */
    private fun trades(rnd: Random, securityId: Long, day0: Int): List<TradeDraft> {
        var holding = 0L // hundredths
        return (0 until 8).map { i ->
            val time = "2026-0${6 + i / 4}-${(10 + day0 + (i % 4) * 3).toString().padStart(2, '0')} ${10 + rnd.nextInt(8)}:${rnd.nextInt(6)}0"
            val type = when {
                i == 0 || holding == 0L -> if (rnd.nextInt(5) == 0 && i > 0) DIVIDEND else BUY
                else -> listOf(BUY, SELL, SELL, DIVIDEND)[rnd.nextInt(4)]
            }
            val q = if (type == SELL) rnd.nextLong(1, holding + 1) else rnd.nextLong(1, 1001)
            holding += if (type == SELL) -q else q
            val price = hundredths(rnd.nextLong(100, 5001))
            val fee = if (type == BUY) hundredths(rnd.nextLong(0, 501)) else "0"
            TradeDraft(type, securityId, hundredths(q), price, fee, at(time))
        }
    }

    private fun mutate(rnd: Random, kind: Kind, d: TradeDraft, other: Long): TradeDraft = when (kind) {
        Kind.TYPE -> d.copy(type = (TradeType.entries - d.type).random(rnd))
        Kind.TIME -> d.copy(occurredAt = at("2026-0${6 + rnd.nextInt(3)}-${(10 + rnd.nextInt(18)).toString()} 1${rnd.nextInt(10)}:00"))
        Kind.QTY -> d.copy(quantity = hundredths(rnd.nextLong(1, 3001)))
        Kind.PRICE -> d.copy(price = hundredths(rnd.nextLong(100, 9001)))
        Kind.FEE -> d.copy(fee = hundredths(rnd.nextLong(0, 301)))
        Kind.SECURITY -> d.copy(securityId = other)
    }

    @Test
    fun `M7-10_07 edit then revert gives an identical snapshot and dump`() = runBlocking {
        var typeChanges = 0
        val kinds = mutableMapOf<Kind, Int>()
        for (seed in 1..25) {
            val db: TallyDatabase = inMemoryDb()
            try {
                val rnd = Random(seed)
                val repo = InvestRepository(db, { now }, Dispatchers.Default)
                val currency = listOf(InvestCurrency.CNY, InvestCurrency.USD, InvestCurrency.USDT)[seed % 3]
                val p = okId(repo.createPortfolio("组合", currency))
                val s1 = okId(repo.createSecurity(p, "甲"))
                val s2 = okId(repo.createSecurity(p, "乙"))
                val drafts = linkedMapOf<Long, TradeDraft>()
                for ((sec, day0) in listOf(s1 to 0, s2 to 1)) {
                    for (d in trades(rnd, sec, day0)) drafts[savedId(repo.saveTrade(d))] = d
                }
                val snapshot = repo.snapshot()
                val dump = investDump(db)

                val forcedType = seed % 5 == 0
                var applied: Pair<Long, Kind>? = null
                for (attempt in 0 until 200) {
                    val kind = if (forcedType) Kind.TYPE else Kind.entries.random(rnd)
                    val (id, original) = drafts.entries.random(rnd).toPair()
                    val changed = mutate(rnd, kind, original, if (original.securityId == s1) s2 else s1)
                    if (changed == original) continue
                    val r = repo.updateTrade(id, changed)
                    if (r is TradeResult.Saved) {
                        // A price or fee change on a dividend stores nothing new (L1); keep looking for a real change.
                        if (investDump(db) == dump) continue
                        applied = id to kind
                        break
                    }
                    assertTrue("seed $seed: $r", r is TradeResult.Refused || r is TradeResult.Invalid)
                    assertEquals("seed $seed: refused update changed the db", dump, investDump(db))
                }
                val (id, kind) = applied ?: throw AssertionError("seed $seed: no valid update found")
                assertNotEquals("seed $seed: the update changed nothing", dump, investDump(db))
                kinds[kind] = (kinds[kind] ?: 0) + 1
                if (kind == Kind.TYPE) typeChanges++

                assertEquals(TradeResult.Saved(id), repo.updateTrade(id, drafts.getValue(id)))
                assertEquals("seed $seed ($kind)", snapshot, repo.snapshot())
                assertEquals("seed $seed ($kind)", dump, investDump(db))
            } finally {
                db.close()
            }
        }
        assertTrue("type changes: $typeChanges", typeChanges >= 5)
        assertTrue("kinds covered: $kinds", kinds.size >= 4)
    }
}
