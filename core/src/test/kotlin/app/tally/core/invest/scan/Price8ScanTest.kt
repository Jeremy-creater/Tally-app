package app.tally.core.invest.scan

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.PortfolioRef
import app.tally.core.invest.TradeType
import app.tally.core.ocr.TextLine
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F12-12 / F20-5：识别出的价格、倒算的价格保留 8 位小数。版式照样例，数字全是编的。 */
class Price8ScanTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDateTime.parse("2026-12-20T18:00").atZone(zone).toInstant().toEpochMilli()
    private val library = ScanLibrary(
        listOf(PortfolioRef(1, InvestCurrency.CNY), PortfolioRef(3, InvestCurrency.USDT)),
        listOf(ScanSecurity(10, 1, "示例基金", "159002"), ScanSecurity(11, 3, "CCCC", null)),
    )

    private fun review(lines: List<TextLine>) =
        ReviewRules.review(ScanParser.parse(lines).map { ReviewRules.draft(it, library) }, library, now, zone)

    private fun alpha(price: String, cash: String = "-12345.67 USDT"): List<TextLine> =
        ScanFixtures.alpha(headerCoin = "+1000000 CCCC", headerCash = cash, estimate = "+1000000.00000000 CCCC")
            .map { if (it.text == "130.00000650 USDT") it.copy(text = "$price USDT") else it }

    private fun recognised(price: String, cash: String = "-12345.67 USDT"): Long? =
        ScanParser.parse(alpha(price, cash)).single().priceE8

    // V1
    @Test
    fun `V1 a detail page price with 8 decimals is kept and matches the amount`() {
        val row = review(alpha("0.01234567")).single()
        assertEquals("0.01234567", row.price)
        assertEquals(AmountCheck.MATCH, row.amountCheck)
    }

    // V1 list layout
    @Test
    fun `V1 a list page price with 8 decimals is kept and matches the amount`() {
        val swapped = mapOf("2.500" to "0.01234567", "750.00" to "12,345.67", "300" to "1000000")
        val lines = ScanFixtures.records.map { t -> swapped[t.text]?.let { t.copy(text = it) } ?: t }
        val row = review(lines).first()
        assertEquals("0.01234567", row.price)
        assertEquals(AmountCheck.MATCH, row.amountCheck)
    }

    // V2
    @Test
    fun `V2 the ninth decimal rounds half up`() {
        assertEquals(12_345_679L, recognised("0.123456785"))
        assertEquals(12_345_678L, recognised("0.123456784"))
        assertEquals(1L, recognised("0.000000005", cash = "无"))
        assertNull(recognised("0.000000004", cash = "无"))
    }

    // V3
    @Test
    fun `V3 the back computed price keeps 8 decimals`() {
        fun computed(amount: Long, qty: String) = ReviewRules.review(
            listOf(
                ReviewDraft(
                    "CCCC", null, InvestCurrency.USDT, SecurityPick.Existing(11), TradeType.BUY, qty, null, "",
                    LocalDate.parse("2026-04-07"), null, amount,
                ),
            ),
            library, now, zone,
        ).single()
        assertEquals("33.33333333", computed(10_000, "3").price)
        assertEquals("0.00000001", computed(1, "2000000").price)
        val none = computed(1, "2000000.00000001")
        assertEquals("", none.price)
        assertTrue(none.problems.any { it.message == "价格算不出来，请手填" })
    }

    // V4
    @Test
    fun `V4 any on screen price with up to 8 decimals is recognised exactly`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.long(1L..10_000_000_000_000_000L)) { p ->
            assertEquals(p, recognised(BigDecimal.valueOf(p, 8).stripTrailingZeros().toPlainString()))
        }
    }
}
