package app.tally.core.invest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InvestCurrencyTest {

    @Test
    fun `M7-1_01 every currency round-trips through its code and has the agreed symbol and digits`() {
        assertEquals(listOf("CNY", "USD", "USDT", "USDC", "HKD"), InvestCurrency.entries.map { it.code })
        assertEquals(InvestCurrency.entries.size, InvestCurrency.entries.map { it.code }.toSet().size)
        for (c in InvestCurrency.entries) {
            assertEquals("fromCode(${c.code})", c, InvestCurrency.fromCode(c.code))
            assertEquals("${c.code} minor digits", 2, c.minorDigits)
        }
        assertEquals(
            mapOf("CNY" to "¥", "USD" to "$", "USDT" to "₮", "USDC" to "USDC ", "HKD" to "HK$"),
            InvestCurrency.entries.associate { it.code to it.symbol },
        )
        assertEquals(
            mapOf("CNY" to "人民币", "USD" to "美元", "USDT" to "USDT", "USDC" to "USDC", "HKD" to "港币"),
            InvestCurrency.entries.associate { it.code to it.nameZh },
        )
    }

    @Test
    fun `M7-1_02 unknown or wrong-case code is rejected, not defaulted`() {
        for (code in listOf("", "cny", "EUR", "US D")) {
            assertNull("fromCode(\"$code\")", InvestCurrency.fromCode(code))
        }
    }
}
