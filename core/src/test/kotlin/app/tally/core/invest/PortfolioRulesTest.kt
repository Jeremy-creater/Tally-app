package app.tally.core.invest

import app.tally.core.invest.InvestNameGen.cp
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortfolioRulesTest {
    private fun ok(s: String) = InvestNameResult.Ok(s)
    private val twelve = "一二三四五六七八九十甲乙"

    @Test
    fun `M7-7_01 portfolio name boundaries`() {
        val others = mapOf(1L to "组合A", 2L to "Crypto")
        val cases = listOf(
            Triple("组合B", null, ok("组合B")),
            Triple(twelve, null, ok(twelve)),
            Triple(twelve + "丙", null, InvestNameResult.TooLong),
            Triple("🐷".repeat(12), null, ok("🐷".repeat(12))),
            Triple("🐷".repeat(13), null, InvestNameResult.TooLong),
            Triple("  $twelve　", null, ok(twelve)),
            Triple("", null, InvestNameResult.Blank),
            Triple("   ", null, InvestNameResult.Blank),
            Triple("　", null, InvestNameResult.Blank),
            Triple("组合a", null, InvestNameResult.Duplicate),
            Triple(" CRYPTO ", null, InvestNameResult.Duplicate),
            Triple("crypto", 2L, ok("crypto")),
            Triple("组合A", 2L, InvestNameResult.Duplicate),
        )
        for ((raw, self, expected) in cases) {
            assertEquals("raw '$raw' self=$self", expected, PortfolioRules.name(raw, others, self))
        }
    }

    @Test
    fun `M7-7_02 currency change is refused only when the currency changes and there are trades`() {
        assertEquals(PortfolioCurrencyChangeResult.HasTrades, PortfolioRules.currencyChange(InvestCurrency.CNY, InvestCurrency.USD, anyTrades = true))
        assertEquals(PortfolioCurrencyChangeResult.Ok, PortfolioRules.currencyChange(InvestCurrency.CNY, InvestCurrency.USD, anyTrades = false))
        assertEquals(PortfolioCurrencyChangeResult.Ok, PortfolioRules.currencyChange(InvestCurrency.CNY, InvestCurrency.CNY, anyTrades = true))
    }

    @Test
    fun `M7-7_02 only an empty portfolio can be deleted`() {
        assertEquals(PortfolioDeleteResult.Ok, PortfolioRules.delete(0))
        assertEquals(PortfolioDeleteResult.NotEmpty(1), PortfolioRules.delete(1))
        assertEquals(PortfolioDeleteResult.NotEmpty(7), PortfolioRules.delete(7))
    }

    @Test
    fun `M7-7_02 target percent 0 to 100, stored in basis points`() {
        val cases = listOf(
            null to PortfolioTargetResult.Ok(null),
            0 to PortfolioTargetResult.Ok(0),
            35 to PortfolioTargetResult.Ok(3500),
            100 to PortfolioTargetResult.Ok(10000),
            -1 to PortfolioTargetResult.OutOfRange,
            101 to PortfolioTargetResult.OutOfRange,
            Int.MIN_VALUE to PortfolioTargetResult.OutOfRange,
            Int.MAX_VALUE to PortfolioTargetResult.OutOfRange,
        )
        for ((input, expected) in cases) assertEquals("input $input", expected, PortfolioRules.target(input))
    }

    @Test
    fun `M7-7_02 targets over 100 percent only warn`() {
        assertTrue(PortfolioRules.targetsOver100(listOf(3500, 4000, 2000, 600)))
        assertFalse(PortfolioRules.targetsOver100(listOf(3500, 4000, 2000, 500, null)))
        assertFalse(PortfolioRules.targetsOver100(emptyList()))
        assertFalse(PortfolioRules.targetsOver100(listOf(null, null)))
        assertTrue(PortfolioRules.targetsOver100(listOf(10000, 1)))
    }

    @Test
    fun `M7-7_03 trim idempotence and own-name rename over generated names`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val s = InvestNameGen.sample(seed, PortfolioRules.NAME_MAX)
            nameLaws(s, PortfolioRules.NAME_MAX, Random(seed xor 0x5EED)) { raw, others, self -> PortfolioRules.name(raw, others, self) }
        }
    }

    companion object {
        /** The M7-7.03 relations, shared with MarketNameTest (M7-7.08). */
        internal fun nameLaws(
            s: InvestNameGen.Sample,
            max: Int,
            rnd: Random,
            check: (String, Map<Long, String>, Long?) -> InvestNameResult,
        ) {
            val ctx = "raw '${s.raw}' others=${s.others} self=${s.selfId}"
            val r = check(s.raw, s.others, s.selfId)
            assertEquals(ctx, r, check(s.raw.trim(), s.others, s.selfId))
            // Independent oracle for the kind of result.
            val t = s.raw.trim()
            val expected = when {
                t.isEmpty() -> InvestNameResult.Blank
                cp(t) > max -> InvestNameResult.TooLong
                s.others.any { (id, n) -> id != s.selfId && n.equals(t, ignoreCase = true) } -> InvestNameResult.Duplicate
                else -> InvestNameResult.Ok(t)
            }
            assertEquals(ctx, expected, r)
            if (r is InvestNameResult.Ok) {
                assertEquals(ctx, t, r.name)
                assertEquals(ctx, r, check(r.name, s.others, s.selfId))
            }
            for ((id, own) in s.others) {
                val v = InvestNameGen.caseVariant(rnd, own)
                if (s.others.none { (o, n) -> o != id && n.equals(v, ignoreCase = true) }) {
                    assertEquals("own '$own' → '$v' others=${s.others}", InvestNameResult.Ok(v), check(v, s.others, id))
                }
            }
        }
    }
}
