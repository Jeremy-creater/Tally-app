package app.tally.core.invest

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class MarketNameTest {
    private fun ok(s: String) = InvestNameResult.Ok(s)

    @Test
    fun `M7-7_07 market name table`() {
        val others = mapOf(1L to "A股", 2L to "美股")
        val twelve = "一二三四五六七八九十甲乙"
        val cases = listOf(
            Triple("港股", null, ok("港股")),
            Triple("a股", null, InvestNameResult.Duplicate),
            Triple("美股 ", 2L, ok("美股")),
            Triple("", null, InvestNameResult.Blank),
            Triple(" \t", null, InvestNameResult.Blank),
            Triple(twelve, null, ok(twelve)),
            Triple(twelve + "丙", null, InvestNameResult.TooLong),
        )
        for ((raw, self, expected) in cases) {
            assertEquals("raw '$raw' self=$self", expected, MarketName.validate(raw, others, self))
        }
    }

    @Test
    fun `M7-7_08 market name trim idempotence`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val s = InvestNameGen.sample(seed, MarketName.MAX_LENGTH)
            PortfolioRulesTest.nameLaws(s, MarketName.MAX_LENGTH, Random(seed xor 0x5EED)) { raw, others, self ->
                MarketName.validate(raw, others, self)
            }
        }
    }
}
