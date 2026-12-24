package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDC
import app.tally.core.invest.InvestCurrency.USDT
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BaseCurrencySwitchTest {

    private val f1 = mapOf(CNY to 7_200_000L, HKD to 920_000L, USDT to 1_010_000L)
    private val cap = 1_000_000_000L

    private fun switched(p: SwitchPlan): SwitchPlan.Switched = p as SwitchPlan.Switched

    private fun roundHalfAway(num: BigInteger, den: BigInteger): BigInteger =
        num.shiftLeft(1).add(den).divide(den.shiftLeft(1))

    @Test
    fun `WI-1-01 USD to CNY exact values`() {
        val p = switched(BaseCurrencySwitch.plan(USD, CNY, f1))
        assertEquals(mapOf(USD to 138_889L, HKD to 127_778L, USDT to 140_278L), p.ratesE6)
        assertEquals(emptyList<RateChange>(), p.cleared)
    }

    @Test
    fun `WI-1-02 exactly half rounds away from zero on a cross rate`() {
        val p = switched(BaseCurrencySwitch.plan(CNY, USD, mapOf(USD to 2_000_000L, HKD to 1_500_001L)))
        assertEquals(750_001L, p.ratesE6[HKD])
        assertEquals(500_000L, p.ratesE6[CNY])
    }

    @Test
    fun `WI-1-03 exactly half on the old base row`() {
        val p = switched(BaseCurrencySwitch.plan(CNY, USD, mapOf(USD to 8_192L)))
        assertEquals(122_070_313L, p.ratesE6[CNY])
    }

    @Test
    fun `WI-1-04 rounds to zero is cleared and listed`() {
        val p = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to 2_000_001L, HKD to 1L)))
        assertEquals(mapOf(USD to 500_000L), p.ratesE6)
        assertEquals(listOf(RateChange(HKD, 1L, null)), p.cleared)
    }

    @Test
    fun `WI-1-05 one half rounds up to one and is kept`() {
        val p = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to 2_000_000L, HKD to 1L)))
        assertEquals(1L, p.ratesE6[HKD])
        assertEquals(emptyList<RateChange>(), p.cleared)
    }

    @Test
    fun `WI-1-06 over the cap is cleared without overflow`() {
        val a = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to 1L)))
        assertEquals(emptyMap<InvestCurrency, Long>(), a.ratesE6)
        assertEquals(listOf(RateChange(USD, 1_000_000L, null)), a.cleared)

        val b = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to 1L, HKD to cap)))
        assertEquals(listOf(RateChange(USD, 1_000_000L, null), RateChange(HKD, cap, null)), b.cleared)

        val c1 = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to 1_000_000L)))
        assertEquals(1_000_000L, c1.ratesE6[USD])
        val c2 = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to 1_000L)))
        assertEquals(cap, c2.ratesE6[USD])
        assertEquals(emptyList<RateChange>(), c2.cleared)

        val d = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to 999L)))
        assertEquals(listOf(RateChange(USD, 1_000_000L, null)), d.cleared)
        assertEquals(emptyMap<InvestCurrency, Long>(), d.ratesE6)
    }

    @Test
    fun `WI-1-07 old base rate missing clears everything else including the old base`() {
        val p = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(HKD to 920_000L, USDT to 1_010_000L)))
        assertEquals(emptyMap<InvestCurrency, Long>(), p.ratesE6)
        assertEquals(
            listOf(RateChange(USD, 1_000_000L, null), RateChange(USDT, 1_010_000L, null), RateChange(HKD, 920_000L, null)),
            p.cleared,
        )
        assertTrue(p.cleared.none { it.currency == CNY })
    }

    @Test
    fun `WI-1-08 a missing rate clears only that currency`() {
        val p = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to 7_200_000L, USDT to 1_010_000L)))
        assertEquals(mapOf(USD to 138_889L, USDT to 140_278L), p.ratesE6)
        assertFalse(HKD in p.ratesE6)
        // Matrix text says cleared = [HKD(null->null)], which contradicts WI-1-01 (USDC absent, cleared = []).
        // Pinned here: absent-before entries are not listed; nothing that HAD a rate is cleared.
        assertTrue(p.cleared.none { it.before != null })
    }

    @Test
    fun `WI-1-09 stray old base entry is ignored`() {
        val p = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(USD to 5_000_000L, CNY to 7_200_000L)))
        assertEquals(138_889L, p.ratesE6[USD])
    }

    @Test
    fun `WI-1-10 same currency is NoOp`() {
        assertEquals(SwitchPlan.NoOp, BaseCurrencySwitch.plan(USD, USD, f1))
    }

    @Test
    fun `WI-1-11 HKD USDT USDC refused as new base`() {
        for (base in listOf(USD, CNY)) for (n in listOf(HKD, USDT, USDC)) {
            assertEquals(SwitchPlan.Rejected(SwitchRejection.UnsupportedBase), BaseCurrencySwitch.plan(base, n, f1))
        }
    }

    @Test
    fun `WI-1-12 non positive old rate rejected`() {
        for (r in listOf(0L, -5L)) {
            assertEquals(
                SwitchPlan.Rejected(SwitchRejection.InvalidRate),
                BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to r)),
            )
        }
    }

    @Test
    fun `WI-1-13 PRD example round trip pins the true value`() {
        val first = switched(BaseCurrencySwitch.plan(USD, CNY, f1))
        val back = switched(BaseCurrencySwitch.plan(CNY, USD, first.ratesE6))
        assertEquals(mapOf(CNY to 7_199_994L, HKD to 920_001L, USDT to 1_010_001L), back.ratesE6)
    }

    private fun table(r: Long, hkd: Long?, usdt: Long?, base: InvestCurrency, other: InvestCurrency): Map<InvestCurrency, Long> =
        buildMap {
            put(other, r)
            hkd?.let { put(HKD, it) }
            usdt?.let { put(USDT, it) }
        }

    @Test
    fun `WI-1-P1 round trip stays within the rounding bound and nothing vanishes silently`() {
        runBlocking {
        checkAll(
            PropTestConfig(seed = 1401L, iterations = 400),
            Arb.long(100_000L..20_000_000L), Arb.long(0L..50_000_000L), Arb.long(0L..50_000_000L), Arb.boolean(),
        ) { r, h, u, flip ->
            val a = if (flip) USD else CNY
            val b = if (flip) CNY else USD
            val orig = table(r, h.takeIf { it >= 10_000 }, u.takeIf { it >= 10_000 }, a, b)
            val s1 = switched(BaseCurrencySwitch.plan(a, b, orig))
            val s2 = switched(BaseCurrencySwitch.plan(b, a, s1.ratesE6))
            val aRate = s1.ratesE6[a]
            val cleared = (s1.cleared + s2.cleared).map { it.currency }.toSet()
            // Original table currencies (+ old base itself, whose original rate is 1e6 only conceptually): nothing silent.
            for ((c, o) in orig) {
                val back = s2.ratesE6[c]
                if (back == null) {
                    assertTrue("$c vanished silently", c in cleared)
                } else if (c != b) {
                    val bound = BigInteger.valueOf(o + 1_000_000)
                        .add(BigInteger.valueOf(2 * aRate!!).subtract(BigInteger.ONE))
                        .divide(BigInteger.valueOf(2 * aRate)).add(BigInteger.ONE)
                    assertTrue("$c: $o -> $back", BigInteger.valueOf(Math.abs(back - o)) <= bound)
                }
            }
            if (aRate != null) {
                val back = s2.ratesE6[b]
                assertTrue("old base lost", back != null)
                val bound = BigInteger.valueOf(r + 1_000_000)
                    .add(BigInteger.valueOf(2 * aRate).subtract(BigInteger.ONE))
                    .divide(BigInteger.valueOf(2 * aRate)).add(BigInteger.ONE)
                assertTrue("base: $r -> $back", BigInteger.valueOf(Math.abs(back!! - r)) <= bound)
            }
        }
        }
    }

    @Test
    fun `WI-1-P2 identity and new base invariant`() {
        runBlocking {
        val gen = Arb.long(-2L..60_000_000L)
        checkAll(
            PropTestConfig(seed = 1402L, iterations = 500),
            Arb.boolean(), Arb.boolean(), gen, gen, gen, gen, gen,
        ) { flip, same, rc, ru, rh, rd, rn ->
            val old = if (flip) USD else CNY
            val new = if (same) old else if (flip) CNY else USD
            val table = buildMap {
                listOf(CNY to rc, USD to ru, HKD to rh, USDT to rd, USDC to rn).forEach { (c, v) -> if (v != -2L) put(c, v) }
            }
            when (val p = BaseCurrencySwitch.plan(old, new, table)) {
                SwitchPlan.NoOp -> assertTrue(same)
                is SwitchPlan.Rejected -> assertEquals(SwitchRejection.InvalidRate, p.reason).also {
                    assertTrue((table[new] ?: 1L) <= 0L)
                }
                is SwitchPlan.Switched -> {
                    assertFalse(same)
                    assertTrue(p.ratesE6[new] == null)
                    assertTrue(p.cleared.none { it.currency == new })
                    assertTrue(p.ratesE6.values.all { it in 1..cap })
                    for (c in InvestCurrency.entries.filter { it != new }) {
                        val present = table[c] != null || c == old
                        if (present) assertTrue("$c in table or cleared", c in p.ratesE6 || p.cleared.any { it.currency == c })
                        assertFalse("$c both", c in p.ratesE6 && p.cleared.any { it.currency == c })
                    }
                }
            }
            if (same) assertEquals(SwitchPlan.NoOp, BaseCurrencySwitch.plan(old, new, table))
        }
        }
    }

    @Test
    fun `WI-1-P3 cross rate between two other currencies survives the switch`() {
        runBlocking {
        checkAll(
            PropTestConfig(seed = 1403L, iterations = 400),
            Arb.long(1_000_000L..20_000_000L), Arb.long(1_000_000L..50_000_000L), Arb.long(1_000_000L..50_000_000L),
        ) { r, x, y ->
            val p = switched(BaseCurrencySwitch.plan(USD, CNY, mapOf(CNY to r, HKD to x, USDT to y)))
            val nx = BigInteger.valueOf(p.ratesE6.getValue(HKD))
            val ny = BigInteger.valueOf(p.ratesE6.getValue(USDT))
            val lhs = nx.multiply(BigInteger.valueOf(y)).subtract(ny.multiply(BigInteger.valueOf(x))).abs()
            assertTrue(lhs <= BigInteger.valueOf(x + y))
            // independent oracle for one value
            assertEquals(roundHalfAway(BigInteger.valueOf(x).multiply(BigInteger.valueOf(1_000_000)), BigInteger.valueOf(r)).toLong(), nx.toLong())
        }
        }
    }
}
