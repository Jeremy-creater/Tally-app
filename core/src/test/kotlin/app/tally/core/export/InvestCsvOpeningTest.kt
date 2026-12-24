package app.tally.core.export

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import app.tally.core.stats.FDec
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

/** 期初持仓行的 CSV（矩阵 WI-7-01..03）。现有的买入、卖出、分红行字节不变，由 [InvestCsvExporterTest] 管。全部假数据。 */
class InvestCsvOpeningTest {
    private val zone = FDec.SHANGHAI
    private val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val header = "日期,时间,类型,组合,标的,代码,市场,币种,数量,成交价,成交额,手续费,花费或拿回,备注\r\n"

    private fun file(text: String): ByteArray = bom + text.toByteArray(Charsets.UTF_8)

    private fun row(
        id: Long,
        at: Long,
        type: TradeType,
        qtyE8: Long,
        priceE8: Long,
        grossMinor: Long,
        feeMinor: Long,
        note: String = "",
        currency: InvestCurrency = InvestCurrency.CNY,
    ) = TradeCsvRow(id, at, type, "长期", "测试基金", "FUND1", "沪深", currency, qtyE8, priceE8, grossMinor, feeMinor, note)

    // WI-7-01
    @Test
    fun `an opening row shows the label, the stored cost and the fee`() {
        val r = row(1, FDec.at(2026, 1, 1, 0, 0), TradeType.OPENING, 10_000_000_000, 1_000_000_000, 100_000, 500, "期初")
        val expected = header + "2026-01-01,00:00,期初持仓,长期,测试基金,FUND1,沪深,人民币,100,10,1000.00,5.00,1005.00,期初\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.trades(listOf(r), zone))
    }

    // WI-7-02
    @Test
    fun `an opening with no fee and an indivisible cost prints the cost, not quantity times price`() {
        val r = row(1, FDec.at(2026, 1, 1, 0, 0), TradeType.OPENING, 3_000_000_000_000, 3_333_333, 100_000, 0)
        val expected = header + "2026-01-01,00:00,期初持仓,长期,测试基金,FUND1,沪深,人民币,30000,0.03333333,1000.00,0.00,1000.00,\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.trades(listOf(r), zone))
    }

    // WI-7-03
    @Test
    fun `a mixed file has these exact bytes and the opening comes first at the same minute`() {
        val sameMinute = FDec.at(2026, 1, 1, 0, 0)
        val buy = row(8, sameMinute, TradeType.BUY, 5_000_000_000, 402_500_000, 20_125, 500, "定投")
        val opening = row(7, sameMinute, TradeType.OPENING, 10_000_000_000, 1_000_000_000, 100_000, 500, "期初")
        val sell = row(9, FDec.at(2026, 3, 2, 9, 30), TradeType.SELL, 2_000_000_000, 408_600_000, 8_172, 500)
        val dividend = row(10, FDec.at(2026, 6, 1, 10, 0), TradeType.DIVIDEND, 1_250_000_000, 0, 0, 0)
        val expected = header +
            "2026-01-01,00:00,期初持仓,长期,测试基金,FUND1,沪深,人民币,100,10,1000.00,5.00,1005.00,期初\r\n" +
            "2026-01-01,00:00,买入,长期,测试基金,FUND1,沪深,人民币,50,4.025,201.25,5.00,206.25,定投\r\n" +
            "2026-03-02,09:30,卖出,长期,测试基金,FUND1,沪深,人民币,20,4.086,81.72,5.00,76.72,\r\n" +
            "2026-06-01,10:00,分红,长期,测试基金,FUND1,沪深,人民币,12.5,,,,,\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.trades(listOf(dividend, sell, buy, opening), zone))
    }

    private fun money(minor: Long) = BigDecimal.valueOf(minor, 2).toPlainString()

    private fun trimmed(value: Long, scale: Int) = BigDecimal.valueOf(value, scale).stripTrailingZeros().toPlainString()

    // The old round-trip property leaves OPENING out; this one covers it with its own oracle (S4).
    @Test
    fun `any opening row parses back to label, cost, fee and cost plus fee whatever the price column holds`(): Unit = runBlocking {
        val rows: Arb<List<TradeCsvRow>> = Arb.list(
            arbitrary {
                TradeCsvRow(
                    id = 0, occurredAt = Arb.long(0L..4_000_000_000_000L).bind(), type = TradeType.OPENING,
                    portfolio = "组合", security = "标的", code = null, market = null,
                    currency = Arb.enum<InvestCurrency>().bind(),
                    qtyE8 = Arb.long(1L..Long.MAX_VALUE / 2).bind(), priceE8 = Arb.long(0L..Long.MAX_VALUE / 2).bind(),
                    grossMinor = Arb.long(1L..10_000_000_000_000L).bind(), feeMinor = Arb.long(0L..10_000_000_000_000L).bind(),
                    note = "",
                )
            },
            0..6,
        ).map { list -> list.mapIndexed { i, r -> r.copy(id = i + 1L) } }
        checkAll(rows) { list ->
            val bytes = InvestCsvExporter.trades(list, zone)
            assertArrayEquals(bom, bytes.take(3).toByteArray())
            val parsed = Rfc4180.parse(String(bytes, 3, bytes.size - 3, Charsets.UTF_8)).drop(1)
            val ordered = list.sortedWith(compareBy<TradeCsvRow> { it.occurredAt }.thenBy { it.id })
            assertEquals(ordered.size, parsed.size)
            for ((r, f) in ordered.zip(parsed)) {
                assertEquals("期初持仓", f[2])
                assertEquals(trimmed(r.qtyE8, 8), f[8])
                assertEquals(trimmed(r.priceE8, 8), f[9])
                assertEquals(money(r.grossMinor), f[10])
                assertEquals(money(r.feeMinor), f[11])
                assertEquals(money(r.grossMinor + r.feeMinor), f[12])
            }
        }
    }
}
