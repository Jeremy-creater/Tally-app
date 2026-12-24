package app.tally.core.invest.scan

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.SELL
import app.tally.core.ocr.TextLine
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.set
import io.kotest.property.checkAll
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanParserTest {
    private val none = ScanRect(0, 0, 0, 0)
    private fun parse(lines: List<TextLine>) = ScanParser.parse(lines).map { it.copy(source = none) }
    private fun day(m: Int, d: Int) = LocalDate.of(2026, m, d)

    private fun coin(symbol: String, qty: Long, price: Long, amount: Long, date: LocalDate) = RecognizedTrade(
        symbol, symbol, BUY, qty, price, amount, null, USDT, date, null,
    )

    private val orderExpected = listOf(
        coin("AAAA", 300_000_000, 399_999_950, 1200, day(3, 15)),
        coin("BBBB", 15_000_000, 4_000_000_000, 600, day(3, 15)),
    )

    private val planExpected = RecognizedTrade(
        "BBBB", "BBBB", BUY, 15_000_000, 4_000_000_000, 600, 0, USDT, day(3, 12), LocalTime.of(21, 7), priceComputed = true,
    )

    private val alphaExpected = RecognizedTrade(
        "CCCC", "CCCC", BUY, 7_692_307, 13_000_000_650, 1000, null, USDT, day(3, 10), LocalTime.of(17, 41),
    )

    private fun listed(type: app.tally.core.invest.TradeType, qty: Long, price: Long, amount: Long, fee: Long, date: LocalDate) =
        RecognizedTrade("示例科技", null, type, qty * 100_000_000, price, amount, fee, CNY, date, null)

    private val recordsExpected = listOf(
        listed(BUY, 300, 250_000_000, 75_000, 20, day(3, 9)),
        listed(BUY, 500, 240_000_000, 120_000, 21, day(3, 2)),
        listed(SELL, 110, 300_000_000, 33_000, 22, day(2, 16)),
    )

    private val fillsExpected = listOf(
        RecognizedTrade("示例ETF", "159000", BUY, 30_000_000_000, 250_000_000, 75_000, null, CNY, day(4, 7), LocalTime.of(10, 11)),
        RecognizedTrade("沪深300ETF", "159001", SELL, 40_000_000_000, 240_000_000, 96_000, null, CNY, day(3, 3), LocalTime.of(13, 2)),
    )

    // P-01
    @Test fun `order detail lists every coin with a half-up price and no fee`() {
        assertEquals(orderExpected, parse(ScanFixtures.order()))
    }

    // P-02
    @Test fun `completion time wins over the order date and the release time`() {
        val expected = orderExpected.map { it.copy(date = day(3, 18), time = LocalTime.of(2, 11)) }
        assertEquals(expected, parse(ScanFixtures.order(ScanFixtures.completion)))
    }

    // P-03
    @Test fun `plan detail computes the price from amount and quantity`() {
        assertEquals(listOf(planExpected), parse(ScanFixtures.plan()))
    }

    // P-04
    @Test fun `alpha buy takes the 8-decimal quantity and the average price`() {
        assertEquals(listOf(alphaExpected), parse(ScanFixtures.alpha()))
    }

    // P-05
    @Test fun `alpha uses the update time even when date and time are glued`() {
        assertEquals(listOf(alphaExpected), parse(ScanFixtures.alpha(updated = "2026-03-1017:41:02")))
    }

    // P-06
    @Test fun `alpha estimate that disagrees with the header is flagged and the header wins`() {
        assertEquals(
            listOf(alphaExpected.copy(qtyE8 = 7_600_000, quantityDisagrees = true)),
            parse(ScanFixtures.alpha(headerCoin = "+0.076000 CCCC")),
        )
    }

    // P-07
    @Test fun `record list uses the page title as name and never the current price`() {
        assertEquals(recordsExpected, parse(ScanFixtures.records))
    }

    // P-08
    @Test fun `fills take date from the group header and code from the name`() {
        assertEquals(fillsExpected, parse(ScanFixtures.fills))
    }

    // X-08
    @Test fun `all fills under one date header share that date`() {
        assertEquals(listOf(day(4, 7), day(4, 7), day(3, 3)), parse(ScanFixtures.groupedFills).map { it.date })
    }

    // P-09
    @Test fun `a fill whose date header scrolled off has no date`() {
        val got = parse(ScanFixtures.fills.drop(1))
        assertEquals(listOf(fillsExpected[0].copy(date = null), fillsExpected[1]), got)
        assertEquals(TimePrecision.MISSING, got[0].timePrecision)
        assertEquals(TimePrecision.MINUTE, got[1].timePrecision)
    }

    // P-09
    @Test fun `a record cut off at the bottom is still listed without the missing fields`() {
        val got = parse(ScanFixtures.records.dropLast(4))
        assertEquals(recordsExpected.dropLast(1) + recordsExpected.last().copy(qtyE8 = null, feeMinor = null), got)
        assertEquals(TimePrecision.DATE_ONLY, got.last().timePrecision)
    }

    // P-10
    @Test fun `states that are not a fill give no record`() {
        for (status in listOf("失败", "已撤单", "处理中")) {
            assertEquals(status, emptyList<RecognizedTrade>(), parse(ScanFixtures.plan(status = status)))
        }
        val failed = ScanFixtures.box(400, 420, 640, 470, "交易失败")
        assertEquals(emptyList<RecognizedTrade>(), parse(ScanFixtures.alpha() + failed))
    }

    // P-11
    @Test fun `unknown layouts and empty input give nothing`() {
        assertEquals(emptyList<RecognizedTrade>(), parse(ScanFixtures.chat))
        assertEquals(emptyList<RecognizedTrade>(), parse(emptyList()))
    }

    // P-12
    @Test fun `an unusable fee stays blank`() {
        for (fee in listOf("0.00012345 USDT", "$0.05", "0.001 BBBB", "--")) {
            assertEquals(fee, listOf(planExpected.copy(feeMinor = null)), parse(ScanFixtures.plan(fee = fee)))
        }
        assertEquals(listOf(planExpected.copy(feeMinor = 5)), parse(ScanFixtures.plan(fee = "0.05 USDT")))
    }

    // P-13
    @Test fun `typical recognition noise does not change the records`() {
        fun swap(lines: List<TextLine>, vararg pairs: Pair<String, String>) =
            lines.map { line -> pairs.firstOrNull { it.first == line.text }?.let { line.copy(text = it.second) } ?: line }
        val stray = listOf(ScanFixtures.box(1045, 700, 1090, 750, "×"), ScanFixtures.box(20, 792, 70, 838, "口"))
        val order = swap(ScanFixtures.order(), "0.15000000" to "O.15000000", "金额(USDT)" to "金额（USDT)", "价格 (USDT)" to "价格 (USDT）") +
            stray + ScanFixtures.box(836, 466, 924, 510, "加投")
        assertEquals(orderExpected, parse(order))
        val records = swap(ScanFixtures.records, "1,200.00" to "1 , 200.00", "卖出" to "卖出2")
        assertEquals(recordsExpected, parse(records))
    }

    // P-14
    @Test fun `alpha sell takes the quantity from the coin header, not from the cash estimate`() {
        val got = parse(
            ScanFixtures.alpha(headerCoin = "-0.050000 CCCC", headerCash = "+6.5 USDT", kind = "即时/卖出", estimate = "+6.50000000 USDT"),
        )
        assertEquals(listOf(alphaExpected.copy(type = SELL, qtyE8 = 5_000_000, amountMinor = 650)), got)
    }

    // X-12
    @Test fun `thousands separators in quantity and price`() {
        val lines = ScanFixtures.fills.map {
            when (it.text) {
                "300" -> it.copy(text = "1,300")
                "2.5000" -> it.copy(text = "1,234.5000")
                else -> it
            }
        }
        val first = parse(lines).first()
        assertEquals(130_000_000_000L to 123_450_000_000L, first.qtyE8 to first.priceE8)
    }

    @Test fun `the source rectangle covers the record's own lines only`() {
        val (first, second) = ScanParser.parse(ScanFixtures.fills)
        assertTrue(first.source.toString(), first.source.top in 60..200 && first.source.bottom in 420..700)
        assertTrue(second.source.toString(), second.source.top in 680..820 && second.source.bottom >= 1070)
    }

    private val fixtures = listOf(
        ScanFixtures.order(), ScanFixtures.plan(), ScanFixtures.alpha(), ScanFixtures.records, ScanFixtures.fills,
    )

    // P-15 law: translation, uniform scaling and input order change nothing but the rectangle.
    @Test fun `result is invariant under translation scaling and order`(): Unit = runBlocking {
        checkAll(Arb.element(fixtures), Arb.int(0..500), Arb.int(0..500), Arb.int(50..300), Arb.long()) { lines, dx, dy, percent, seed ->
            val k = percent / 100.0
            fun x(v: Int) = (v * k).roundToInt() + dx
            fun y(v: Int) = (v * k).roundToInt() + dy
            val moved = lines.map { it.copy(left = x(it.left), top = y(it.top), right = x(it.right), bottom = y(it.bottom)) }
                .shuffled(Random(seed))
            val original = ScanParser.parse(lines)
            val got = ScanParser.parse(moved)
            assertTrue(original.isNotEmpty())
            assertEquals(original.map { it.copy(source = none) }, got.map { it.copy(source = none) })
            original.zip(got).forEach { (a, b) ->
                assertTrue(abs(x(a.source.left) - b.source.left) <= 1 && abs(y(a.source.top) - b.source.top) <= 1)
                assertTrue(abs(x(a.source.right) - b.source.right) <= 1 && abs(y(a.source.bottom) - b.source.bottom) <= 1)
            }
        }
    }

    // P-16 law: dropping boxes may blank fields but never moves a value from one record to another.
    @Test fun `dropping boxes never borrows a value from another record`(): Unit = runBlocking {
        val multi = listOf(ScanFixtures.order(), ScanFixtures.records, ScanFixtures.fills, ScanFixtures.groupedFills)
        for (lines in multi) {
            val original = ScanParser.parse(lines)
            assertTrue(original.size >= 2)
            checkAll(2000, Arb.set(Arb.int(lines.indices), 1..3)) { dropped ->
                for (got in ScanParser.parse(lines.filterIndexed { i, _ -> i !in dropped })) {
                    val middle = (got.source.top + got.source.bottom) / 2
                    val own = original.minBy { abs((it.source.top + it.source.bottom) / 2 - middle) }
                    val where = "dropped ${dropped.map { lines[it] }} got $got"
                    fun same(a: Any?, b: Any?) = assertTrue(where, a == null || a == b)
                    same(got.name, own.name)
                    same(got.code, own.code)
                    same(got.type, own.type)
                    same(got.qtyE8, own.qtyE8)
                    same(got.amountMinor, own.amountMinor)
                    same(got.feeMinor, own.feeMinor)
                    same(got.date, own.date)
                    same(got.time, own.time)
                    if (got.priceComputed) {
                        assertEquals(where, own.qtyE8, got.qtyE8)
                        assertEquals(where, own.amountMinor, got.amountMinor)
                    } else {
                        same(got.priceE8, own.priceE8)
                    }
                }
            }
        }
    }


    private fun unread(vararg texts: String, lines: List<TextLine>) = lines.filterNot { it.text in texts }

    @Test fun `alpha direction comes from the header signs when the kind is unread`() {
        fun types(lines: List<TextLine>) = parse(lines).map { it.type }
        val buy = ScanFixtures.alpha()
        assertEquals(listOf(BUY), types(unread("即时/买入", lines = buy)))
        for (minus in listOf("-", "−")) {
            val sell = ScanFixtures.alpha(headerCoin = "${minus}0.050000 CCCC", headerCash = "+6.5 USDT", estimate = "+6.50000000 USDT")
            assertEquals(listOf(SELL), types(unread("即时/买入", lines = sell)))
        }
        // 币那一行也没认到：看钱是进还是出。
        assertEquals(listOf(BUY), types(unread("即时/买入", "+0.076923 CCCC", lines = buy)))
        val cashIn = ScanFixtures.alpha(headerCash = "+6.5 USDT", estimate = "--")
        assertEquals(listOf(SELL), types(unread("即时/买入", "+0.076923 CCCC", lines = cashIn)))
        val estimateOnly = ScanFixtures.alpha(estimate = "+6.50000000 USDT")
        assertEquals(listOf(SELL), types(unread("即时/买入", "+0.076923 CCCC", "-10 USDT", lines = estimateOnly)))
    }

    @Test fun `alpha direction stays blank when nothing shows it`() {
        val lines = unread("即时/买入", "+0.076923 CCCC", "-10 USDT", "+0.07692307 CCCC", lines = ScanFixtures.alpha())
        assertEquals(listOf(null), parse(lines).map { it.type })
    }

    @Test fun `a record with only its header visible is listed and a bare button is not`() {
        val headerOnly = parse(ScanFixtures.records.dropLast(8))
        assertEquals(
            recordsExpected.dropLast(1) +
                recordsExpected.last().copy(qtyE8 = null, priceE8 = null, amountMinor = null, feeMinor = null),
            headerOnly,
        )
        val button = ScanFixtures.box(400, 1300, 500, 1360, "买入")
        assertEquals(recordsExpected, parse(ScanFixtures.records + button))
    }

    @Test fun `an amount never takes the next coin's quantity`() {
        val lines = unread("价格 (USDT)", "到账数量 (AAAA)", "3.99999950", "3.00000000", lines = ScanFixtures.order()) +
            ScanFixtures.box(51, 1287, 253, 1335, "价格 (USDT)")
        val got = parse(lines)
        assertEquals(orderExpected[0].copy(qtyE8 = null, priceE8 = null), got[0])
        assertEquals(orderExpected[1], got[1])
    }

    @Test fun `impossible dates and clock values stay blank`() {
        assertEquals(listOf(alphaExpected.copy(date = null, time = null)), parse(ScanFixtures.alpha(updated = "2026-13-40 10:00")))
        assertEquals(listOf(alphaExpected.copy(time = null)), parse(ScanFixtures.alpha(updated = "2026-03-10 25:99")))
    }


    @Test fun `a detail page that mentions selling leaves the direction to the user`() {
        for (word in listOf("卖出", "定投赎回")) {
            val extra = ScanFixtures.box(400, 1500, 640, 1550, word)
            assertEquals(listOf(null, null), parse(ScanFixtures.order() + extra).map { it.type })
            assertEquals(listOf(null), parse(ScanFixtures.plan() + extra).map { it.type })
        }
    }

    // ---- F20-25：建仓=买入、清仓=卖出 ----

    private fun synonym(text: String) = text.replace("买入", "建仓").replace("卖出", "清仓")

    /** 只换表头上的买卖字样；页面上别的字不动。 */
    private fun swapSides(lines: List<TextLine>, pick: (Int) -> Boolean = { true }): List<TextLine> {
        var n = 0
        return lines.map { if (("买入" in it.text || "卖出" in it.text) && pick(n++)) it.copy(text = synonym(it.text)) else it }
    }

    // P1
    @Test fun `a record list written with open and close words reads like buy and sell`() {
        val swapped = swapSides(ScanFixtures.records)
        assertEquals(listOf("建仓", "建仓2026-03-02", "清仓"), swapped.map { it.text }.filter { it.startsWith("建仓") || it == "清仓" })
        assertEquals(recordsExpected, parse(swapped))
    }

    // P2
    @Test fun `fills written with open and close words read like buy and sell`() {
        val grouped = parse(ScanFixtures.groupedFills)
        for ((lines, expected) in listOf(ScanFixtures.fills to fillsExpected, ScanFixtures.groupedFills to grouped)) {
            assertEquals(expected, parse(swapSides(lines)))
            val bare = swapSides(lines).map { it.copy(text = it.text.removePrefix("证券")) }
            assertEquals(expected, parse(bare))
            // 名称代码和买卖粘在一个框里。
            val glued = swapSides(lines).mapNotNull { line ->
                if (line.text.startsWith("证券")) return@mapNotNull null
                val side = swapSides(lines).firstOrNull { it.text.startsWith("证券") && it.top == line.top && line.left == 42 }
                if (side == null) line else line.copy(text = line.text + side.text.removePrefix("证券"), right = side.right)
            }
            assertTrue(glued.any { it.text == "示例ETF159000建仓" } && glued.any { it.text == "沪深300ETF159001清仓" })
            assertEquals(expected, parse(glued))
        }
    }

    // P3 law: any subset of side words may be written the other way.
    @Test fun `swapping any side words for their synonyms changes nothing`(): Unit = runBlocking {
        val pages = listOf(ScanFixtures.records, ScanFixtures.fills, ScanFixtures.groupedFills)
        checkAll(300, Arb.element(pages), Arb.int(0..15), Arb.int(0..1), Arb.long()) { lines, mask, bare, seed ->
            val swapped = swapSides(lines) { mask and (1 shl it) != 0 }
                .map { if (bare == 1) it.copy(text = it.text.removePrefix("证券")) else it }
                .shuffled(Random(seed))
            assertEquals(parse(lines), parse(swapped))
        }
    }

    // P1：字后面多认出符号，和“买入”“卖出”一样照认。
    @Test fun `stray punctuation after an open or close word does not lose the record`() {
        val arrows = swapSides(ScanFixtures.records).map { if (it.text == "建仓" || it.text == "清仓") it.copy(text = it.text + " >") else it }
        assertEquals(recordsExpected, parse(arrows))
        val colon = swapSides(ScanFixtures.records).map { it.copy(text = it.text.replace("建仓2026", "建仓:2026")) }
        assertEquals(recordsExpected, parse(colon))
    }

    // F20-25：两个词连写在一起也是一笔。
    @Test fun `open or close written together with buy or sell is still a record`() {
        val joined = ScanFixtures.records.map { it.copy(text = it.text.replace("买入", "建仓买入").replace("卖出", "清仓卖出")) }
        assertEquals(recordsExpected, parse(joined))
    }

    // P4
    @Test fun `open and close heads with dates identify a record list by themselves`() {
        val lines = swapSides(ScanFixtures.records).filterNot { it.text in listOf("示例科技", "现价2.345 0.50%", "交易记录") }
        assertEquals(recordsExpected.map { it.copy(name = null) }, parse(lines))
    }

    private class RecordHead(val y: Int, val side: String, val date: String)

    private val recordHeadRows =
        listOf(RecordHead(319, "买入", "2026-03-09"), RecordHead(590, "买入", "2026-03-02"), RecordHead(863, "卖出", "2026-02-16"))

    private fun recordsWithHeads(newWords: Boolean, glued: Boolean): List<TextLine> {
        val body = ScanFixtures.records.filterNot { line -> recordHeadRows.any { line.top == it.y || line.top == it.y + 2 } }
        return body + recordHeadRows.flatMap {
            val side = if (newWords) synonym(it.side) else it.side
            if (glued) listOf(ScanFixtures.box(41, it.y, 473, it.y + 60, side + it.date))
            else listOf(ScanFixtures.box(39, it.y, 153, it.y + 60, side), ScanFixtures.box(184, it.y + 2, 473, it.y + 56, it.date))
        }
    }

    /** 表头行上的小标记：[dy] 是它中线比表头中线低多少。 */
    private fun tag(left: Int, right: Int, centre: Int, height: Int, dy: Int, word: String) =
        ScanFixtures.box(left, centre + dy - height / 2, right, centre + dy + height / 2, word)

    // P5 law: a redundant open/close tag on a record's head row adds nothing and takes nothing.
    @Test fun `a redundant tag on a record head row does not add a trade or take the date`() {
        for (newWords in listOf(false, true)) for (glued in listOf(false, true)) {
            val lines = recordsWithHeads(newWords, glued)
            val places = listOfNotNull(if (glued) null else 156 to 182, 480 to 560, 950 to 1050)
            for ((left, right) in places) for (height in listOf(30, 56)) for (dy in listOf(-height / 2, 0, height / 2)) {
                val tags = recordHeadRows.map { tag(left, right, it.y + 30, height, dy, synonym(it.side)) }
                val where = "new=$newWords glued=$glued x=$left h=$height dy=$dy"
                assertEquals(where, recordsExpected, parse(lines + tags))
                for (one in tags) assertEquals("$where ${one.top}", recordsExpected, parse(lines + one))
            }
        }
    }

    // P5（成交列表）
    @Test fun `a redundant tag on a fill head row does not add a trade or take the name`() {
        val pages = listOf(ScanFixtures.fills to fillsExpected, ScanFixtures.groupedFills to parse(ScanFixtures.groupedFills))
        for ((lines, expected) in pages) for (newWords in listOf(false, true)) {
            val page = if (newWords) swapSides(lines) else lines
            val heads = lines.filter { it.text.startsWith("证券") }
            for ((left, right) in listOf(600 to 680, 1045 to 1100)) for (height in listOf(30, 56)) {
                for (dy in listOf(-height / 2, 0, height / 2)) {
                    val tags = heads.map { tag(left, right, it.top + 29, height, dy, synonym(it.text.removePrefix("证券"))) }
                    assertEquals("new=$newWords x=$left h=$height dy=$dy", expected, parse(page + tags))
                }
            }
        }
    }

    // P6
    @Test fun `the trade word wins over a contradicting tag`() {
        for (glued in listOf(false, true)) for ((left, right) in listOf(2 to 36, 480 to 560)) {
            for (dy in listOf(-15, 0, 15)) {
                val stray = tag(left, right, 349, 30, dy, "清仓")
                assertEquals("glued=$glued x=$left dy=$dy", recordsExpected, parse(recordsWithHeads(false, glued) + stray))
            }
        }
        for ((left, right) in listOf(600 to 680, 1045 to 1100)) {
            assertEquals(fillsExpected, parse(ScanFixtures.fills + tag(left, right, 219, 30, -15, "清仓")))
        }
    }

    // P7
    @Test fun `lone open and close buttons are not trades`() {
        val pages = listOf(ScanFixtures.records to recordsExpected, ScanFixtures.fills to fillsExpected)
        for ((lines, expected) in pages) {
            val bottom = 1500
            for (top in listOf(5, bottom)) {
                val open = ScanFixtures.box(40, top, 140, top + 40, "建仓")
                val close = ScanFixtures.box(200, top, 300, top + 40, "清仓")
                for (buttons in listOf(listOf(open), listOf(close), listOf(open, close))) {
                    assertEquals("$top ${buttons.map { it.text }}", expected, parse(lines + buttons))
                }
            }
        }
        val button = ScanFixtures.box(400, 1300, 500, 1360, "清仓")
        assertEquals(
            recordsExpected.dropLast(1) +
                recordsExpected.last().copy(qtyE8 = null, priceE8 = null, amountMinor = null, feeMinor = null),
            parse(ScanFixtures.records.dropLast(8) + button),
        )
    }

    // P8
    @Test fun `summary lines starting with open or close are not trades`() {
        val summary = listOf(
            ScanFixtures.box(43, 134, 400, 174, "建仓日期 2026-01-05"),
            ScanFixtures.box(500, 134, 800, 174, "清仓收益 12.00"),
        )
        assertEquals(recordsExpected, parse(ScanFixtures.records + summary))
        for (line in summary) assertEquals(line.text, recordsExpected, parse(ScanFixtures.records + line))
    }

    private fun extraCell(word: String) = ScanFixtures.box(400, 1500, 640, 1550, word)

    // T1
    @Test fun `a detail page that mentions closing leaves the direction to the user`() {
        for (word in listOf("清仓", "定投清仓")) {
            assertEquals(word, listOf(null, null), parse(ScanFixtures.order() + extraCell(word)).map { it.type })
            assertEquals(word, listOf(null), parse(ScanFixtures.plan() + extraCell(word)).map { it.type })
        }
    }

    // T2
    @Test fun `a detail page that mentions opening is still a buy`() {
        assertEquals(listOf(BUY, BUY), parse(ScanFixtures.order() + extraCell("建仓")).map { it.type })
        assertEquals(listOf(BUY), parse(ScanFixtures.plan() + extraCell("建仓")).map { it.type })
    }

    // T3
    @Test fun `the alpha type field with open or close beats the signs`() {
        assertEquals(listOf(SELL), parse(ScanFixtures.alpha(kind = "即时/清仓")).map { it.type })
        val outgoing = ScanFixtures.alpha(
            headerCoin = "-0.050000 CCCC", headerCash = "+6.5 USDT", kind = "即时/建仓", estimate = "+6.50000000 USDT",
        )
        assertEquals(listOf(BUY), parse(outgoing).map { it.type })
    }

    // T4 law: the synonym behaves exactly as the trade word, whatever the other signs say.
    @Test fun `detail pages read the synonym the same as the trade word`(): Unit = runBlocking {
        val signs = Arb.element("+", "-")
        checkAll(200, Arb.element("买入", "卖出"), signs, signs, Arb.element("USDT", "CCCC")) { word, coin, cash, unit ->
            fun alpha(side: String) = parse(
                ScanFixtures.alpha(
                    headerCoin = "${coin}0.076923 CCCC", headerCash = "${cash}10 USDT", kind = "即时/$side",
                    estimate = "+6.50000000 $unit",
                ),
            )
            assertEquals(alpha(word), alpha(synonym(word)))
            assertEquals(parse(ScanFixtures.plan() + extraCell(word)), parse(ScanFixtures.plan() + extraCell(synonym(word))))
            assertEquals(parse(ScanFixtures.order() + extraCell(word)), parse(ScanFixtures.order() + extraCell(synonym(word))))
        }
    }
}
