package app.tally.core.invest

import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import java.math.BigInteger
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

/** Test-only helpers shared by the WI-3 tests (TradeEdits, TradePreview). Independent of the code under test. */
internal object InvestTradeGen {
    val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** "2026-01-15 10:00" in Asia/Shanghai → epoch millis. */
    fun at(text: String): Long = LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli()

    const val ONE = 100_000_000L // 1 unit in qtyE8

    /** The matrix's default "now": 2026-12-11 10:00 +08:00. */
    val NOW: Long = at("2026-12-11 10:00")

    /** Eight minutes, all before NOW; generated trades use only these, so ties happen often. */
    val minutes: List<Long> = (0 until 8).map { at("2026-06-01 10:00") + it * 60_000L }

    fun amountsOk(type: TradeType, q: Long, p: Long, fee: Long): Boolean =
        q > 0 && (fee in 0..FeeParser.MAX_MINOR || type == DIVIDEND) &&
            TradeMath.amounts(type, q, p, fee) is TradeAmountsResult.Ok

    fun qty(rnd: Random, large: Boolean): Long =
        if (large) rnd.nextLong(1_000_000_000_000L, 100_000_000_000_001L) else rnd.nextLong(1L, 10_000_000_001L)

    fun price(rnd: Random, large: Boolean): Long =
        if (large) rnd.nextLong(100_000_000_000L, 10_000_000_000_001L) else rnd.nextLong(1_000_000L, 100_000_000_001L)

    /** A BUY/SELL with a TradeMath-valid (qty ≤ maxQty for a sell) amount, or null after 100 attempts. */
    private fun pricedDraw(rnd: Random, type: TradeType, large: Boolean, maxQty: Long?): Triple<Long, Long, Long>? {
        for (attempt in 0 until 100) {
            val q = when {
                maxQty == null -> qty(rnd, large)
                rnd.nextInt(100) < 35 -> maxQty
                else -> rnd.nextLong(1, maxQty + 1)
            }
            val p = price(rnd, large)
            var fee = rnd.nextLong(0, 501)
            val g = BigInteger.valueOf(q).multiply(BigInteger.valueOf(p)).add(BigInteger.TEN.pow(14).shiftRight(1))
                .divide(BigInteger.TEN.pow(14))
            if (type == SELL && g < BigInteger.valueOf(fee)) fee = g.toLong()
            if (amountsOk(type, q, p, fee)) return Triple(q, p, fee)
        }
        return null
    }

    /**
     * An ACCEPTED multi-security sequence, valid by construction (every sell ≤ the holding at that point).
     * Ids are unique across securities; times come from [minutes] (non-decreasing in intended order) and
     * ids ascend inside a same-minute group, so the (occurredAt, id) order is the intended order.
     */
    fun accepted(rnd: Random, securities: List<Long>, large: Boolean, maxPerSecurity: Int = 15): List<Trade> {
        data class Draft(val sec: Long, val type: TradeType, val q: Long, val p: Long, val fee: Long)
        val perSec = securities.map { sec ->
            val n = rnd.nextInt(1, maxPerSecurity + 1)
            var holding = 0L
            val drafts = mutableListOf<Draft>()
            repeat(n) {
                val roll = rnd.nextInt(100)
                val type = when {
                    holding == 0L && roll >= 50 -> BUY
                    roll < 45 -> BUY
                    roll < 85 -> SELL
                    else -> DIVIDEND
                }
                val d = when (type) {
                    DIVIDEND -> Draft(sec, type, qty(rnd, large), 0, 0)
                    BUY -> pricedDraw(rnd, type, large, null)?.let { (q, p, f) -> Draft(sec, type, q, p, f) }
                    SELL -> if (holding == 0L) null else pricedDraw(rnd, type, large, holding)?.let { (q, p, f) -> Draft(sec, type, q, p, f) }
                    OPENING -> error("this generator never draws OPENING (see OpeningReplayTest)")
                    TradeType.CASH_DIVIDEND -> error("this generator never draws CASH_DIVIDEND (see CashDividendTest)")
                } ?: return@repeat
                drafts += d
                holding = if (d.type == SELL) holding - d.q else holding + d.q
            }
            drafts
        }
        val total = perSec.sumOf { it.size }
        val ids = (1L..total.toLong()).shuffled(rnd)
        var offset = 0
        val out = mutableListOf<Trade>()
        for (drafts in perSec) {
            val times = drafts.map { minutes[rnd.nextInt(minutes.size)] }.sorted()
            val mine = ids.subList(offset, offset + drafts.size)
            offset += drafts.size
            var i = 0
            while (i < drafts.size) {
                var j = i
                while (j < drafts.size && times[j] == times[i]) j++
                val groupIds = mine.subList(i, j).sorted()
                for (k in i until j) {
                    val d = drafts[k]
                    out += Trade(groupIds[k - i], d.sec, d.type, times[k], d.q, d.p, d.fee)
                }
                i = j
            }
        }
        return out.shuffled(rnd)
    }

    /**
     * A new version of [t]: one or more of type, time, qty, price, fee, security changed.
     * A change to DIVIDEND zeroes price and fee (L1); a BUY/SELL without a price draws one. Null if no
     * TradeMath-valid version was found.
     */
    fun mutate(rnd: Random, t: Trade, securities: List<Long>, large: Boolean): Trade? {
        for (attempt in 0 until 50) {
            var changed = false
            var n = t
            if (rnd.nextInt(100) < 35) { n = n.copy(type = TradeType.entries[rnd.nextInt(3)]); changed = true }
            if (rnd.nextInt(100) < 35) { n = n.copy(occurredAt = minutes[rnd.nextInt(minutes.size)]); changed = true }
            if (rnd.nextInt(100) < 35) {
                val q = if (rnd.nextBoolean()) rnd.nextLong(1, t.qtyE8 * 2 + 1) else qty(rnd, large)
                n = n.copy(qtyE8 = q); changed = true
            }
            if (rnd.nextInt(100) < 25) { n = n.copy(priceE8 = price(rnd, large)); changed = true }
            if (rnd.nextInt(100) < 25) { n = n.copy(feeMinor = rnd.nextLong(0, 501)); changed = true }
            if (rnd.nextInt(100) < 35) { n = n.copy(securityId = securities[rnd.nextInt(securities.size)]); changed = true }
            if (!changed) continue
            if (n.type == DIVIDEND) n = n.copy(priceE8 = 0, feeMinor = 0)
            else if (n.priceE8 == 0L) n = n.copy(priceE8 = price(rnd, large))
            if (n.type == SELL && !amountsOk(n.type, n.qtyE8, n.priceE8, n.feeMinor)) n = n.copy(feeMinor = 0)
            if (n != t && amountsOk(n.type, n.qtyE8, n.priceE8, n.feeMinor)) return n
        }
        return null
    }

    /** round(num / den), half away from zero, in BigInteger (independent oracle). */
    fun roundHalfAway(num: BigInteger, den: BigInteger): BigInteger {
        val q = num.abs().shiftLeft(1).add(den.abs()).divide(den.abs().shiftLeft(1))
        return if (num.signum() * den.signum() < 0) q.negate() else q
    }

    /** Diluted cost E6 = round(N × 1e12 / Q); null when Q = 0 or when the result does not fit a Long. */
    fun diluted(n: Long, q: Long): Long? {
        if (q == 0L) return null
        val d = roundHalfAway(BigInteger.valueOf(n).multiply(BigInteger.TEN.pow(14)), BigInteger.valueOf(q))
        return if (d.bitLength() > 63) null else d.toLong()
    }
}
