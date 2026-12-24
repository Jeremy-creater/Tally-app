package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USDC
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestTradeGen.NOW
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.InvestTradeGen.zone
import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.withEdgecases
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth
import java.util.Locale
import java.util.TimeZone

class InvestFormatTest {

    private val MINUS = "−"
    private val DASH = "—"

    /** (label, actual text, expected text); the actual is computed lazily so M7-6.09 can rerun it per locale. */
    private class Row(val label: String, val actual: () -> String, val expected: String)

    private fun check(rows: List<Row>) {
        for (r in rows) assertEquals(r.label, r.expected, r.actual())
    }

    private fun etf(p: Long, text: String) = Row("ETF $p", { InvestFormat.price(p, etf = true) }, text)
    private fun stock(p: Long, text: String) = Row("non-ETF $p", { InvestFormat.price(p, etf = false) }, text)

    // ---------- M7-6.01 ----------

    @Test
    fun `M7-6_01 ETF classification table`() {
        val cases = listOf(
            Triple("沪深300ETF", "510300", true),
            Triple("某基金", "510300", true),
            Triple("纳指etf", "", true),
            Triple("示例板", "159009", true),
            Triple("某LOF", "161725", true),
            Triple("贵州茅台", "600519", false),
            Triple("平安银行", "000001", false),
            Triple("x", "5103001", false),
            Triple("x", "51030", false),
            Triple("x", "A51030", false),
            Triple("微软", "MSFT", false),
            Triple("BTC", "", false),
            Triple("NETFLIX", "NFLX", true),
        )
        for ((name, code, expected) in cases) assertEquals("($name, $code)", expected, InvestFormat.isEtf(name, code))
    }

    // ---------- M7-6.02 ----------

    private val priceTable = listOf(
        etf(408_600_000, "4.086"),
        etf(393_600_600, "3.936"),
        etf(408_650_000, "4.087"),
        stock(44_680_000_000, "446.80"),
        stock(44_680_500_000, "446.81"),
        stock(44_680_499_900, "446.80"),
        stock(123_450_000_000, "1,234.50"),
        stock(12_300, "0.000123"),
        stock(500_000, "0.005"),
        stock(1_000_000, "0.01"),
        stock(1_230_000, "0.0123"),
        etf(90_000, "0.0009"),
        stock(-500_000_000, "${MINUS}5.00"),
        stock(7_690_000_000_000, "76,900.00"),
    )

    @Test
    fun `M7-6_02 price text with D9 and the L6 small-price extension`() = check(priceTable)

    // ---------- M7-6.15 ----------

    private val smallPriceTable = listOf(
        etf(99_900, "0.000999"),
        etf(100_000, "0.001"),
        etf(149_900, "0.001"),
        etf(150_000, "0.002"),
        etf(999_900, "0.010"),
        etf(12_000, "0.00012"),
        stock(999_900, "0.009999"),
        stock(1_499_900, "0.014999"),
        stock(1_500_000, "0.015"),
        stock(500, "0.000005"),
        etf(-99_900, "${MINUS}0.000999"),
        etf(-150_000, "${MINUS}0.002"),
        stock(-999_900, "${MINUS}0.009999"),
        stock(-1_500_000, "${MINUS}0.015"),
    )

    @Test
    fun `M7-6_15 small-price extension thresholds`() = check(smallPriceTable)

    // ---------- M7-6.03 ----------

    private suspend fun priceRoundTrip(etf: Boolean, arb: Arb<Long>) {
        checkAll(PropTestConfig(iterations = 1000), arb) { p ->
            val text = InvestFormat.price(p, etf)
            assertEquals("etf=$etf p=$p text=\"$text\"", MoneyResult.Ok(p), PriceParser.parse(text.replace(",", "")))
            assertEquals("etf=$etf -p=${-p}", MINUS + text, InvestFormat.price(-p, etf))
        }
    }

    @Test
    fun `M7-6_03 price text round-trips on representable and small prices`(): Unit = runBlocking {
        val etfK = Arb.long(1L..100_000_000_000L).withEdgecases(1L, 100_000_000_000L)
        priceRoundTrip(true, etfK.map { it * 100_000 })
        priceRoundTrip(true, Arb.long(1L..99_999L).withEdgecases(1L, 99_999L))
        val stockK = Arb.long(1L..10_000_000_000L).withEdgecases(1L, 10_000_000_000L)
        priceRoundTrip(false, stockK.map { it * 1_000_000 })
        priceRoundTrip(false, Arb.long(1L..999_999L).withEdgecases(1L, 999_999L))
    }

    // ---------- M7-6.04 / 6.05 ----------

    private val quantityTable = listOf(
        8_500_000L to "0.085",
        3_000_000_000_000L to "30,000",
        1L to "0.00000001",
        100_000_000L to "1",
        123_456_789_000_000L to "1,234,567.89",
        100_000_000_000_000_000L to "1,000,000,000",
        5_500_000L to "0.055",
        0L to "0",
    ).map { (q, t) -> Row("qty $q", { InvestFormat.quantity(q) }, t) }

    @Test
    fun `M7-6_04 quantity examples`() = check(quantityTable)

    /** 持仓表里的短数量：最多 6 位有效数字，整数部分不动，去尾零，四舍五入。 */
    private val quantityCompactTable = listOf(
        432_154_321L to "4.32154",
        1_103_546_152L to "11.0355",
        12_345_678_900L to "123.457",
        1_234_567_800_000L to "12,345.7",
        123_456_789_100_000L to "1,234,568",
        1_234_567L to "0.0123457",
        1L to "0.00000001",
        999_999_600L to "10",
        100_000_000L to "1",
        3_000_000_000_000L to "30,000",
        0L to "0",
        -432_154_321L to "\u22124.32154",
    ).map { (q, t) -> Row("compact qty $q", { InvestFormat.quantityCompact(q) }, t) }

    @Test
    fun `compact quantity examples`() = check(quantityCompactTable)

    private val quantityShape = Regex("""^\d{1,3}(,\d{3})*(\.\d*[1-9])?$""")

    @Test
    fun `M7-6_05 quantity round-trip`(): Unit = runBlocking {
        val prop: suspend (Long) -> Unit = { q ->
            val text = InvestFormat.quantity(q)
            assertTrue("q=$q text=\"$text\" shape", quantityShape.matches(text))
            assertEquals("q=$q text=\"$text\"", MoneyResult.Ok(q), QuantityParser.parse(text.replace(",", "")))
        }
        checkAll(PropTestConfig(iterations = 1000), Arb.long(1L..QuantityParser.MAX_E8).withEdgecases(1L, QuantityParser.MAX_E8)) { prop(it) }
        checkAll(PropTestConfig(iterations = 1000), Arb.long(1L..100_000_000L).withEdgecases(1L, 100_000_000L)) { prop(it) }
    }

    // ---------- M7-6.06 / 6.16 / 6.07 / 6.17 ----------

    private val signedTable = listOf(
        Row("signed 416400 CNY", { InvestFormat.signed(416_400, CNY) }, "+¥4,164.00"),
        Row("signed -50 USDT", { InvestFormat.signed(-50, USDT) }, "${MINUS}₮0.50"),
        Row("signed 0 CNY", { InvestFormat.signed(0, CNY) }, "¥0.00"),
        Row("signed 123456 HKD", { InvestFormat.signed(123_456, HKD) }, "+HK$1,234.56"),
        Row("signed 100 USDC", { InvestFormat.signed(100, USDC) }, "+USDC 1.00"),
        Row("signed 18193 USDT", { InvestFormat.signed(18_193, USDT) }, "+₮181.93"),
        Row("plain 22383920 CNY", { InvestFormat.plain(22_383_920, CNY) }, "¥223,839.20"),
    )

    @Test
    fun `M7-6_06 signed amounts with the currency symbol`() = check(signedTable)

    private val signedPlainTable = listOf(
        Row("signedPlain 416400", { InvestFormat.signedPlain(416_400) }, "+4,164.00"),
        Row("signedPlain 2113179", { InvestFormat.signedPlain(2_113_179) }, "+21,131.79"),
        Row("signedPlain -50", { InvestFormat.signedPlain(-50) }, "${MINUS}0.50"),
        Row("signedPlain 0", { InvestFormat.signedPlain(0) }, "0.00"),
        Row("signedPlain 18193", { InvestFormat.signedPlain(18_193) }, "+181.93"),
        Row("plainNoSymbol 12258000", { InvestFormat.plainNoSymbol(12_258_000) }, "122,580.00"),
    )

    @Test
    fun `M7-6_16 signed amounts without a symbol`() = check(signedPlainTable)

    private val percentTable = listOf(
        209L to "+2.09%",
        -280L to "${MINUS}2.80%",
        0L to "0.00%",
        5L to "+0.05%",
        -1L to "${MINUS}0.01%",
        1_042L to "+10.42%",
        123_456L to "+1,234.56%",
        null to DASH,
    ).map { (v, t) -> Row("percent $v", { InvestFormat.percent(v) }, t) }

    @Test
    fun `M7-6_07 percent from 0_01 percent units`() = check(percentTable)

    private val shareTable =
        listOf(548 to "54.8%", 8 to "0.8%", 1000 to "100.0%", 0 to "0.0%", null to DASH)
            .map { (v, t) -> Row("shareText $v", { InvestFormat.shareText(v) }, t) } +
            listOf(
                548 to "55%", 287 to "29%", 157 to "16%", 8 to "1%", 485 to "49%", 484 to "48%", 0 to "0%", null to DASH,
            ).map { (v, t) -> Row("shareWhole $v", { InvestFormat.shareWhole(v) }, t) } +
            listOf(
                22_383_920L to "¥22.4万",
                41_963_516L to "¥42.0万",
                1_000_000L to "¥1.0万",
                1_050_000L to "¥1.1万",
                999_999L to "¥9,999.99",
            ).map { (v, t) -> Row("compactWan $v", { InvestFormat.compactWan(v, CNY) }, t) }

    @Test
    fun `M7-6_17 share texts and the ring-centre total`() = check(shareTable)

    // ---------- M7-6.08 ----------

    @Test
    fun `M7-6_08 tone agrees with the sign and x and minus x differ only in the sign`(): Unit = runBlocking {
        val edges = listOf(0L, 1L, -1L, 1_000_000_000_000_000L, -1_000_000_000_000_000L)
        checkAll(
            PropTestConfig(iterations = 1000),
            Arb.long(-1_000_000_000_000_000L..1_000_000_000_000_000L).withEdgecases(edges),
        ) { x ->
            val expectedTone = when {
                x > 0 -> Tone.UP
                x < 0 -> Tone.DOWN
                else -> Tone.FLAT
            }
            assertEquals("tone $x", expectedTone, InvestFormat.tone(x))
            val texts: List<(Long) -> String> =
                InvestCurrency.entries.map { c -> { v: Long -> InvestFormat.signed(v, c) } } +
                    listOf({ v: Long -> InvestFormat.signedPlain(v) }, { v: Long -> InvestFormat.percent(v) })
            for (f in texts) {
                val t = f(x)
                assertFalse("ASCII minus in \"$t\"", t.contains('-'))
                if (x == 0L) {
                    assertFalse("zero has no sign: \"$t\"", t.startsWith("+") || t.startsWith(MINUS))
                } else {
                    val pos = f(if (x > 0) x else -x)
                    val neg = f(if (x > 0) -x else x)
                    assertTrue("x=$x \"$pos\" starts with +", pos.startsWith("+"))
                    assertTrue("x=$x \"$neg\" starts with U+2212", neg.startsWith(MINUS))
                    assertEquals("x=$x", pos.drop(1), neg.drop(1))
                }
            }
        }
    }

    // ---------- M7-6.12 / 6.13 ----------

    private val dateTable = listOf(
        Row("2026-12-08 09:00", { InvestFormat.dateTime(at("2026-12-08 09:00"), zone, NOW) }, "12月8日 09:00"),
        Row("2026-12-03 21:10", { InvestFormat.dateTime(at("2026-12-03 21:10"), zone, NOW) }, "12月3日 21:10"),
        Row("day 2026-10-15", { InvestFormat.day(at("2026-10-15 14:00"), zone, NOW) }, "10月15日"),
        Row("2025-12-31 23:59", { InvestFormat.dateTime(at("2025-12-31 23:59"), zone, NOW) }, "2025年12月31日"),
        Row("day 2025-12-31", { InvestFormat.day(at("2025-12-31 23:59"), zone, NOW) }, "2025年12月31日"),
        Row("month header", { InvestFormat.monthHeader(YearMonth.of(2026, 12)) }, "2026年12月"),
        Row("month count", { InvestFormat.tradeCount(3) }, "3 笔"),
    )

    @Test
    fun `M7-6_12 date texts`() = check(dateTable)

    @Test
    fun `M7-6_13 dates use the given zone, not the default`() {
        val old = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertEquals("1月1日 00:30", InvestFormat.dateTime(at("2026-01-01 00:30"), zone, NOW))
        } finally {
            TimeZone.setDefault(old)
        }
    }

    // ---------- M7-6.09 ----------

    @Test
    fun `M7-6_09 output does not depend on the locale`() {
        val all = priceTable + quantityTable + signedTable + percentTable + smallPriceTable + signedPlainTable +
            shareTable + dateTable + underOneTable
        val old = Locale.getDefault()
        try {
            for (locale in listOf(Locale.GERMANY, Locale("ar", "EG"), Locale("hi", "IN"), Locale.CHINA)) {
                Locale.setDefault(locale)
                for (r in all) assertEquals("${r.label} in $locale", r.expected, r.actual())
            }
        } finally {
            Locale.setDefault(old)
        }
    }

    // ---------- added while implementing: negative and large inputs on the unsigned-looking texts ----------

    @Test
    fun `M7-6_18 negatives zero price and large compact totals`() = check(
        listOf(
            Row("qty -8500000", { InvestFormat.quantity(-8_500_000) }, "${MINUS}0.085"),
            Row("plain -416400 CNY", { InvestFormat.plain(-416_400, CNY) }, "${MINUS}¥4,164.00"),
            Row("plainNoSymbol -50", { InvestFormat.plainNoSymbol(-50) }, "${MINUS}0.50"),
            Row("compactWan -22383920", { InvestFormat.compactWan(-22_383_920, CNY) }, "${MINUS}¥22.4万"),
            Row("compactWan -999999", { InvestFormat.compactWan(-999_999, CNY) }, "${MINUS}¥9,999.99"),
            Row("compactWan large USD", { InvestFormat.compactWan(1_234_567_890_000, InvestCurrency.USD) }, "$1,234,567.9万"),
            Row("price 0 non-ETF", { InvestFormat.price(0, etf = false) }, "0.00"),
            Row("price 0 ETF", { InvestFormat.price(0, etf = true) }, "0.000"),
            Row("price max", { InvestFormat.price(PriceParser.MAX_E8, etf = true) }, "100,000,000.000"),
        ),
    )

    // ---------- F12-12：非 ETF 且不到 1 的价格按实际显示 ----------

    private val underOneTable = listOf(
        stock(1_234_567, "0.01234567"),
        stock(1, "0.00000001"),
        stock(50_000_000, "0.50"),
        stock(10_000_000, "0.10"),
        stock(12_340_000, "0.1234"),
        stock(99_500_000, "0.995"),
        stock(99_999_999, "0.99999999"),
        stock(0, "0.00"),
        stock(-1_234_567, "${MINUS}0.01234567"),
        stock(-50_000_000, "${MINUS}0.50"),
    )

    @Test
    fun `F1 a non-ETF price under one shows its significant decimals`() = check(underOneTable)

    @Test
    fun `F2 prices of one or more keep two decimals`() = check(
        listOf(
            stock(100_000_000, "1.00"),
            stock(-100_000_000, "${MINUS}1.00"),
            stock(100_500_000, "1.01"),
            stock(123_456_700, "1.23"),
            stock(123_456_789_012, "1,234.57"),
        ),
    )

    @Test
    fun `F3 ETF prices display as before`() = check(
        listOf(etf(12_345_678, "0.123"), etf(100_000, "0.001"), etf(99_999, "0.00099999"), etf(12_345, "0.00012345")),
    )

    @Test
    fun `F4 every non-ETF price under one reads back exactly`(): Unit = runBlocking {
        val shape = Regex("""^0\.\d{2}(\d{0,5}[1-9])?$""")
        checkAll(PropTestConfig(iterations = 1000), Arb.long(1L..99_999_999L).withEdgecases(1L, 999_999L, 1_000_000L, 99_999_999L)) { p ->
            val text = InvestFormat.price(p, etf = false)
            assertTrue("p=$p text=\"$text\"", shape.matches(text))
            assertEquals("p=$p text=\"$text\"", MoneyResult.Ok(p), PriceParser.parse(text))
            assertEquals("-p=${-p}", MINUS + text, InvestFormat.price(-p, etf = false))
        }
    }

    @Test
    fun `F5 larger prices are rounded half up and grouped`(): Unit = runBlocking {
        fun expected(p: Long, digits: Int): String {
            val scaled = java.math.BigDecimal.valueOf(p, 8).abs().setScale(digits, java.math.RoundingMode.HALF_UP).toPlainString()
            val whole = scaled.substringBefore('.').reversed().chunked(3).joinToString(",").reversed()
            return (if (p < 0) MINUS else "") + whole + "." + scaled.substringAfter('.')
        }
        val max = PriceParser.MAX_E8
        checkAll(PropTestConfig(iterations = 1000), Arb.long(100_000_000L..max).withEdgecases(100_000_000L, 100_499_999L, max)) { p ->
            assertEquals("p=$p", expected(p, 2), InvestFormat.price(p, etf = false))
            assertEquals("p=${-p}", expected(-p, 2), InvestFormat.price(-p, etf = false))
        }
        checkAll(PropTestConfig(iterations = 1000), Arb.long(100_000L..max).withEdgecases(100_000L, 150_000L, max)) { p ->
            assertEquals("ETF p=$p", expected(p, 3), InvestFormat.price(p, etf = true))
        }
    }

    // ---------- M7-6.14 ----------

    @Test
    fun `M7-6_14 price text has no symbol and amount text always does`() {
        for (c in InvestCurrency.entries) {
            assertEquals("price for $c", "446.80", InvestFormat.price(44_680_000_000, etf = false))
            assertTrue("signed 100 $c", InvestFormat.signed(100, c).drop(1).startsWith(c.symbol))
            assertTrue("signed -100 $c", InvestFormat.signed(-100, c).drop(1).startsWith(c.symbol))
            assertTrue("plain 100 $c", InvestFormat.plain(100, c).startsWith(c.symbol))
        }
    }
}
