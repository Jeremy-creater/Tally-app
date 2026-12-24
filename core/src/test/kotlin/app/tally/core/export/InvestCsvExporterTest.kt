package app.tally.core.export

import app.tally.core.invest.CashEntry
import app.tally.core.invest.CashKind
import app.tally.core.invest.Exchange
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import app.tally.core.stats.FDec
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId

/** 投资账本的两种 CSV：整文件字节、公式防护和引号、顺序稳定、按 RFC 4180 读回等于输入。全部假数据。 */
class InvestCsvExporterTest {
    private val zone = FDec.SHANGHAI
    private val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val tradeHeader = "日期,时间,类型,组合,标的,代码,市场,币种,数量,成交价,成交额,手续费,花费或拿回,备注\r\n"
    private val exchangeHeader = "日期,时间,换出币种,换出金额,换入币种,换入金额,汇率,汇率说明,渠道,备注\r\n"

    private fun file(text: String): ByteArray = bom + text.toByteArray(Charsets.UTF_8)

    private fun parse(bytes: ByteArray): List<List<String>> {
        assertArrayEquals("must start with UTF-8 BOM", bom, bytes.take(3).toByteArray())
        return Rfc4180.parse(String(bytes, 3, bytes.size - 3, Charsets.UTF_8))
    }

    private fun trade(
        id: Long = 1,
        at: Long = FDec.at(2026, 3, 2, 9, 30),
        type: TradeType = TradeType.BUY,
        portfolio: String = "A股",
        security: String = "沪深300ETF",
        code: String? = "510300",
        market: String? = "上交所",
        currency: InvestCurrency = InvestCurrency.CNY,
        qtyE8: Long = 100_000_000_000,
        priceE8: Long = 402_500_000,
        grossMinor: Long = 402_500,
        feeMinor: Long = 500,
        note: String = "",
    ) = TradeCsvRow(id, at, type, portfolio, security, code, market, currency, qtyE8, priceE8, grossMinor, feeMinor, note)

    private fun exchange(
        id: Long = 1,
        at: Long = FDec.at(2026, 1, 5, 10, 0),
        from: InvestCurrency = InvestCurrency.CNY,
        fromMinor: Long = 1_000_000,
        to: InvestCurrency = InvestCurrency.USDT,
        toE8: Long = 138_947_000_000,
        channel: String = "",
        note: String = "",
    ) = Exchange(id, at, from, fromMinor, to, toE8, channel, note)

    // 3.1
    @Test
    fun `trade file has exactly these bytes for a buy, a dividend and a sell`() {
        val buy = trade(id = 1, note = "定投")
        val dividend = trade(
            id = 2, at = FDec.at(2026, 6, 1, 10, 0), type = TradeType.DIVIDEND, qtyE8 = 1_250_000_000,
            priceE8 = 0, grossMinor = 0, feeMinor = 0,
        )
        val sell = trade(
            id = 3, at = FDec.at(2026, 9, 15, 14, 5), type = TradeType.SELL, qtyE8 = 20_000_000_000,
            priceE8 = 408_600_000, grossMinor = 81_720, note = "x,\"y\"",
        )
        val expected = tradeHeader +
            "2026-03-02,09:30,买入,A股,沪深300ETF,510300,上交所,人民币,1000,4.025,4025.00,5.00,4030.00,定投\r\n" +
            "2026-06-01,10:00,分红,A股,沪深300ETF,510300,上交所,人民币,12.5,,,,,\r\n" +
            "2026-09-15,14:05,卖出,A股,沪深300ETF,510300,上交所,人民币,200,4.086,817.20,5.00,812.20,\"x,\"\"y\"\"\"\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.trades(listOf(sell, buy, dividend), zone))
    }

    // 3.1: a dividend has no price, amount or fee even if the stored row carries values.
    @Test
    fun `dividend rows leave price, amounts and fee empty whatever the row carries`() {
        val row = trade(type = TradeType.DIVIDEND, qtyE8 = 100_000_000, priceE8 = 400_000_000, grossMinor = 400, feeMinor = 7)
        val expected = tradeHeader + "2026-03-02,09:30,分红,A股,沪深300ETF,510300,上交所,人民币,1,,,,,\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.trades(listOf(row), zone))
    }

    // F12-13 E1: a cash dividend has no quantity, price, amount or fee; the money received is in 花费或拿回
    @Test
    fun `a cash dividend row has exactly these bytes`() {
        val row = trade(
            at = FDec.at(2026, 6, 1, 10, 0), type = TradeType.CASH_DIVIDEND, security = "测试ETF", code = "510999",
            qtyE8 = 0, priceE8 = 0, grossMinor = 12_345, feeMinor = 0,
        )
        val expected = tradeHeader + "2026-06-01,10:00,现金分红,A股,测试ETF,510999,上交所,人民币,,,,,123.45,\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.trades(listOf(row), zone))
    }

    // F12-13 E2: adding a cash dividend leaves the other rows as they were
    @Test
    fun `buy and share dividend rows are unchanged next to a cash dividend`() {
        val buy = trade(id = 1)
        val share = trade(id = 2, at = FDec.at(2026, 6, 1, 10, 0), type = TradeType.DIVIDEND, qtyE8 = 1_250_000_000, priceE8 = 0, grossMinor = 0, feeMinor = 0)
        val cash = trade(id = 3, at = FDec.at(2026, 7, 1, 10, 0), type = TradeType.CASH_DIVIDEND, qtyE8 = 0, priceE8 = 0, grossMinor = 1, feeMinor = 0)
        val expected = tradeHeader +
            "2026-03-02,09:30,买入,A股,沪深300ETF,510300,上交所,人民币,1000,4.025,4025.00,5.00,4030.00,\r\n" +
            "2026-06-01,10:00,分红,A股,沪深300ETF,510300,上交所,人民币,12.5,,,,,\r\n" +
            "2026-07-01,10:00,现金分红,A股,沪深300ETF,510300,上交所,人民币,,,,,0.01,\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.trades(listOf(cash, share, buy), zone))
    }

    // 3.2
    @Test
    fun `exchange file has exactly these bytes in both directions`() {
        val r1 = exchange(id = 1, channel = "银行")
        val r3 = exchange(
            id = 3, at = FDec.at(2026, 3, 1, 11, 30), from = InvestCurrency.USDT, fromMinor = 50_000,
            to = InvestCurrency.CNY, toE8 = 361_250_000_000,
        )
        val expected = exchangeHeader +
            "2026-01-05,10:00,人民币,10000.00,USDT,1389.47,7.196989,1 USDT = 7.196989 CNY,银行,\r\n" +
            "2026-03-01,11:30,USDT,500.00,人民币,3612.50,7.225000,1 USDT = 7.225000 CNY,,\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.exchanges(listOf(r3, r1), zone))
    }

    @Test
    fun `the amount received is written with up to 8 decimals, at least 2`() {
        val r = exchange(id = 1, fromMinor = 723_050, toE8 = 100_312_345_678)
        val tail = exchange(id = 2, at = FDec.at(2026, 1, 6, 10, 0), fromMinor = 100_000, toE8 = 13_800_000_000)
        val expected = exchangeHeader +
            "2026-01-05,10:00,人民币,7230.50,USDT,1003.12345678,7.207986,1 USDT = 7.207986 CNY,,\r\n" +
            "2026-01-06,10:00,人民币,1000.00,USDT,138.00,7.246377,1 USDT = 7.246377 CNY,,\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.exchanges(listOf(tail, r), zone))
    }

    // 3.3
    @Test
    fun `empty lists export the BOM and the header line only`() {
        assertArrayEquals(file(tradeHeader), InvestCsvExporter.trades(emptyList(), zone))
        assertArrayEquals(file(exchangeHeader), InvestCsvExporter.exchanges(emptyList(), zone))
    }

    // 3.3
    @Test
    fun `missing code and market are empty, zero fee prints, extreme numbers are not grouped or in exponent form`() {
        val tiny = trade(id = 1, code = null, market = null, currency = InvestCurrency.HKD, qtyE8 = 1, priceE8 = 100, grossMinor = 1, feeMinor = 0)
        val big = trade(
            id = 2, qtyE8 = 123_456_700_000_000, priceE8 = 123_456_700_000_000, grossMinor = 1_000_000_000_000_000, feeMinor = 0,
        )
        val round = trade(id = 3, qtyE8 = 100_000_000_000, priceE8 = 10_000_000_000, grossMinor = 10_000_000, feeMinor = 0)
        val expected = tradeHeader +
            "2026-03-02,09:30,买入,A股,沪深300ETF,,,港币,0.00000001,0.000001,0.01,0.00,0.01,\r\n" +
            "2026-03-02,09:30,买入,A股,沪深300ETF,510300,上交所,人民币,1234567,1234567,10000000000000.00,0.00,10000000000000.00,\r\n" +
            "2026-03-02,09:30,买入,A股,沪深300ETF,510300,上交所,人民币,1000,100,100000.00,0.00,100000.00,\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.trades(listOf(tiny, big, round), zone))
    }

    // 3.3: date and time come from the zone passed in, not the JVM default.
    @Test
    fun `date and time follow the zone passed in`() {
        val at = FDec.at(2026, 12, 1, 7, 30) // 2026-11-30 23:30 UTC
        assertEquals(listOf("2026-11-30", "23:30"), parse(InvestCsvExporter.trades(listOf(trade(at = at)), FDec.UTC))[1].take(2))
        assertEquals(listOf("2026-11-30", "23:30"), parse(InvestCsvExporter.exchanges(listOf(exchange(at = at)), FDec.UTC))[1].take(2))
    }

    // 3.4
    @Test
    fun `text starting with a formula character gets an apostrophe in every text column and no numeric column does`() {
        for (c in listOf("=", "+", "-", "@")) {
            val row = trade(portfolio = "${c}p", security = "${c}s", code = "${c}c", market = "${c}m", note = "${c}n")
            assertEquals(
                listOf("2026-03-02", "09:30", "买入", "'${c}p", "'${c}s", "'${c}c", "'${c}m", "人民币", "1000", "4.025", "4025.00", "5.00", "4030.00", "'${c}n"),
                parse(InvestCsvExporter.trades(listOf(row), zone))[1],
            )
            assertEquals(
                listOf("2026-01-05", "10:00", "人民币", "10000.00", "USDT", "1389.47", "7.196989", "1 USDT = 7.196989 CNY", "'${c}ch", "'${c}n"),
                parse(InvestCsvExporter.exchanges(listOf(exchange(channel = "${c}ch", note = "${c}n")), zone))[1],
            )
        }
    }

    // 3.4
    @Test
    fun `commas, quotes and line breaks are quoted`() {
        val row = trade(portfolio = "a,b", security = "c\"d", code = "e\rf", market = "g\nh", note = "i\r\nj")
        val expected = tradeHeader +
            "2026-03-02,09:30,买入,\"a,b\",\"c\"\"d\",\"e\rf\",\"g\nh\",人民币,1000,4.025,4025.00,5.00,4030.00,\"i\r\nj\"\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.trades(listOf(row), zone))
        val exchanged = exchangeHeader +
            "2026-01-05,10:00,人民币,10000.00,USDT,1389.47,7.196989,1 USDT = 7.196989 CNY,\"a,b\",\"\"\"\"\r\n"
        assertArrayEquals(file(exchanged), InvestCsvExporter.exchanges(listOf(exchange(channel = "a,b", note = "\"")), zone))
    }

    // 3.5
    @Test
    fun `rows at the same time are ordered by id`() {
        val trades = InvestCsvExporter.trades(listOf(trade(id = 5, note = "五"), trade(id = 3, note = "三")), zone)
        assertEquals(listOf("三", "五"), parse(trades).drop(1).map { it[13] })
        val exchanges = InvestCsvExporter.exchanges(listOf(exchange(id = 5, note = "五"), exchange(id = 3, note = "三")), zone)
        assertEquals(listOf("三", "五"), parse(exchanges).drop(1).map { it[9] })
    }

    private val hostile: Arb<String> = Arb.choice(
        Arb.string(0..10),
        Arb.list(Arb.element(",", "\"", "\r", "\n", "\r\n", "=", "+", "-", "@", "a", " ", "\t", "旅", "😀", "'", "﻿"), 0..10)
            .map { it.joinToString("") },
    )

    // Few distinct instants, so that ties are common.
    private val times: Arb<Long> = Arb.choice(
        Arb.element(FDec.at(2026, 1, 1, 0, 0), FDec.at(2026, 12, 31, 23, 59)),
        Arb.long(0L..4_000_000_000_000L),
    )

    private val tradeRows: Arb<List<TradeCsvRow>> = Arb.list(
        arbitrary {
            TradeCsvRow(
                id = 0,
                occurredAt = times.bind(),
                type = Arb.enum<TradeType>().filter { it != TradeType.OPENING }.bind(), // OPENING rows: WI-7
                portfolio = hostile.bind(),
                security = hostile.bind(),
                code = hostile.orNull().bind(),
                market = hostile.orNull().bind(),
                currency = Arb.enum<InvestCurrency>().bind(),
                qtyE8 = Arb.long(1L..Long.MAX_VALUE / 2).bind(),
                priceE8 = Arb.long(1L..Long.MAX_VALUE / 2).bind(),
                grossMinor = Arb.long(1L..10_000_000_000_000L).bind(),
                feeMinor = Arb.long(0L..1L).bind(),
                note = hostile.bind(),
            )
        },
        0..6,
    ).map { list -> list.mapIndexed { i, r -> r.copy(id = i + 1L) } }

    private val exchangeRows: Arb<List<Exchange>> = Arb.list(
        arbitrary {
            val from = Arb.enum<InvestCurrency>().bind()
            val to = Arb.element(InvestCurrency.entries.filter { it != from }).bind()
            Exchange(
                id = 0,
                occurredAt = times.bind(),
                from = from,
                fromMinor = Arb.long(1L..1_000_000_000L).bind(),
                to = to,
                toE8 = Arb.long(1_000_000L..100_000_000_000_000L).bind(), // 至少 0.01，汇率放得进整数
                channel = hostile.bind(),
                note = hostile.bind(),
                fromExternal = Arb.boolean().bind(),
                toExternal = Arb.boolean().bind(),
            )
        },
        0..6,
    ).map { list -> list.mapIndexed { i, e -> e.copy(id = i + 1L) } }

    private fun guarded(raw: String) = if (raw.isNotEmpty() && raw[0] in "=+-@") "'$raw" else raw

    /** 换入金额：8 位小数去尾零，但至少留 2 位。 */
    private fun received(e8: Long): String {
        val d = BigDecimal.valueOf(e8, 8).stripTrailingZeros()
        return d.setScale(maxOf(d.scale(), 2)).toPlainString()
    }

    private fun money(minor: Long) = BigDecimal.valueOf(minor, 2).toPlainString()

    private fun trimmed(value: Long, scale: Int) = BigDecimal.valueOf(value, scale).stripTrailingZeros().toPlainString()

    private fun dateAndTime(millis: Long, at: ZoneId): List<String> {
        val t = Instant.ofEpochMilli(millis).atZone(at).toLocalDateTime().toString()
        return listOf(t.substring(0, 10), t.substring(11, 16))
    }

    private fun name(c: InvestCurrency) = mapOf("CNY" to "人民币", "USD" to "美元", "USDT" to "USDT", "USDC" to "USDC", "HKD" to "港币").getValue(c.code)

    private fun expectedTrade(r: TradeCsvRow): List<String> {
        val label = mapOf(TradeType.BUY to "买入", TradeType.SELL to "卖出", TradeType.DIVIDEND to "分红", TradeType.CASH_DIVIDEND to "现金分红").getValue(r.type)
        val numbers = when (r.type) {
            TradeType.BUY -> listOf(trimmed(r.priceE8, 8), money(r.grossMinor), money(r.feeMinor), money(r.grossMinor + r.feeMinor))
            TradeType.SELL -> listOf(trimmed(r.priceE8, 8), money(r.grossMinor), money(r.feeMinor), money(r.grossMinor - r.feeMinor))
            TradeType.DIVIDEND -> listOf("", "", "", "")
            TradeType.OPENING -> error("OPENING rows are specified by the WI-7 tests")
            TradeType.CASH_DIVIDEND -> listOf("", "", "", money(r.grossMinor))
        }
        return dateAndTime(r.occurredAt, zone) +
            listOf(label, guarded(r.portfolio), guarded(r.security), guarded(r.code ?: ""), guarded(r.market ?: ""), name(r.currency), if (r.type == TradeType.CASH_DIVIDEND) "" else trimmed(r.qtyE8, 8)) +
            numbers + guarded(r.note)
    }

    private fun expectedExchange(e: Exchange): List<String> {
        // Quote currency priority: CNY, HKD, USDC, USDT, USD.
        val quoteCode = listOf("CNY", "HKD", "USDC", "USDT", "USD").first { it == e.from.code || it == e.to.code }
        val fromIsQuote = e.from.code == quoteCode
        val fromE8 = BigDecimal.valueOf(e.fromMinor, 2).movePointRight(8)
        val toE8 = BigDecimal.valueOf(e.toE8)
        val quote = if (fromIsQuote) fromE8 else toE8
        val base = if (fromIsQuote) toE8 else fromE8
        val rate = quote.divide(base, 6, RoundingMode.HALF_UP).toPlainString()
        val baseCode = if (fromIsQuote) e.to.code else e.from.code
        return dateAndTime(e.occurredAt, zone) +
            listOf(name(e.from), money(e.fromMinor), name(e.to), received(e.toE8), rate, "1 $baseCode = $rate $quoteCode",
                guarded(e.channel), guarded(e.note))
    }

    // 3.6
    @Test
    fun `trades parse back to the input fields, one row each, whatever the input order`(): Unit = runBlocking {
        checkAll(tradeRows) { rows ->
            val bytes = InvestCsvExporter.trades(rows, zone)
            val parsed = parse(bytes)
            assertEquals(rows.size + 1, parsed.size)
            val ordered = rows.sortedWith(compareBy<TradeCsvRow> { it.occurredAt }.thenBy { it.id })
            assertEquals(ordered.map(::expectedTrade), parsed.drop(1))
            assertArrayEquals(bytes, InvestCsvExporter.trades(rows.shuffled(), zone))
        }
    }

    // 3.6
    @Test
    fun `exchanges parse back to the input fields, one row each, whatever the input order`(): Unit = runBlocking {
        checkAll(exchangeRows) { rows ->
            val bytes = InvestCsvExporter.exchanges(rows, zone)
            val parsed = parse(bytes)
            assertEquals(rows.size + 1, parsed.size)
            val ordered = rows.sortedWith(compareBy<Exchange> { it.occurredAt }.thenBy { it.id })
            assertEquals(ordered.map(::expectedExchange), parsed.drop(1))
            assertArrayEquals(bytes, InvestCsvExporter.exchanges(rows.shuffled(), zone))
        }
    }

    // F16-8: the cash file
    @Test
    fun `cash file has exactly these bytes, newest last, amounts with up to 8 decimals and at least 2`() {
        val a = CashEntry(2, FDec.at(2026, 3, 1, 11, 30), CashKind.OUT, InvestCurrency.USDT, 123_456_780_000, "", "取走")
        val b = CashEntry(1, FDec.at(2026, 1, 5, 10, 0), CashKind.IN, InvestCurrency.CNY, 13_000_000_000_000, "银行", "")
        val c = CashEntry(3, FDec.at(2026, 1, 6, 10, 0), CashKind.OPENING, InvestCurrency.HKD, 500_000_000, "", "")
        val expected = "日期,时间,类型,币种,金额,渠道,备注\r\n" +
            "2026-01-05,10:00,转入,人民币,130000.00,银行,\r\n" +
            "2026-01-06,10:00,期初资金,港币,5.00,,\r\n" +
            "2026-03-01,11:30,转出,USDT,1234.5678,,取走\r\n"
        assertArrayEquals(file(expected), InvestCsvExporter.cash(listOf(a, b, c), zone))
    }

    @Test
    fun `an empty cash list exports the header only, and text columns are guarded against formulas`() {
        assertArrayEquals(file("日期,时间,类型,币种,金额,渠道,备注\r\n"), InvestCsvExporter.cash(emptyList(), zone))
        val row = CashEntry(1, FDec.at(2026, 1, 5, 10, 0), CashKind.IN, InvestCurrency.CNY, 100_000_000, "=ch", "+n")
        assertEquals(listOf("2026-01-05", "10:00", "转入", "人民币", "1.00", "'=ch", "'+n"), parse(InvestCsvExporter.cash(listOf(row), zone))[1])
    }

    @Test
    fun `exchange rows have no source or destination columns any more`() {
        val header = parse(InvestCsvExporter.exchanges(listOf(exchange(id = 1).copy(fromExternal = false, toExternal = true)), zone))[0]
        assertEquals(listOf("日期", "时间", "换出币种", "换出金额", "换入币种", "换入金额", "汇率", "汇率说明", "渠道", "备注"), header)
    }
}
