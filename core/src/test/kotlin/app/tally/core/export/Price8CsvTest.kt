package app.tally.core.export

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigDecimal
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** F12-12：CSV 里的成交价是 8 位小数的实际值。 */
class Price8CsvTest {
    private fun priceCell(priceE8: Long): String {
        val row = TradeCsvRow(1, 0, TradeType.BUY, "组合", "假币", null, null, InvestCurrency.USDT, 100_000_000, priceE8, 100, 0, "")
        val bytes = InvestCsvExporter.trades(listOf(row), ZoneId.of("Asia/Shanghai"))
        val table = Rfc4180.parse(String(bytes, 3, bytes.size - 3, Charsets.UTF_8))
        return table[1][table[0].indexOf("成交价")]
    }

    // E1
    @Test
    fun `E1 the price cell shows 8 decimals`() = assertEquals("0.01234567", priceCell(1_234_567))

    // E2
    @Test
    fun `E2 the price cell reads back as the stored price`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.long(1L..10_000_000_000_000_000L)) { p ->
            assertEquals(p, BigDecimal(priceCell(p)).movePointRight(8).longValueExact())
        }
    }
}
