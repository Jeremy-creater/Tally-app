package app.tally.core.export

import app.tally.core.entry.EntryType
import app.tally.core.money.AmountParser
import app.tally.core.money.Currency
import app.tally.core.money.MoneyResult
import app.tally.core.money.RateParser
import app.tally.core.stats.FDec
import app.tally.core.stats.Gen
import app.tally.core.stats.MonthRange
import app.tally.core.stats.MonthlySummary
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.string
import io.kotest.property.arbitrary.stringPattern
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 导出 CSV：表头、每列格式、RFC 4180 引号、公式前缀防护、金额对得上统计、顺序稳定。全部假数据。 */
class CsvExporterTest {
    private val zone = FDec.SHANGHAI
    private val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val header = "日期,时间,类型,一级分类,二级分类,金额(元),币种,原币金额,汇率,标签,备注\r\n"

    private fun text(bytes: ByteArray): String {
        assertArrayEquals("must start with UTF-8 BOM", bom, bytes.copyOfRange(0, 3))
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }

    /** 去掉表头后的数据行文字（每行含结尾 CRLF）。 */
    private fun dataText(rows: List<ExportRow>): String {
        val t = text(CsvExporter.export(rows, zone))
        assertTrue(t.startsWith(header))
        return t.removePrefix(header)
    }

    private fun row(
        id: Long = 1,
        type: EntryType = EntryType.EXPENSE,
        parent: String = "餐饮",
        child: String = "三餐",
        cny: Long = 100,
        currency: Currency = Currency.CNY,
        original: Long = cny,
        rate: Long = 1_000_000,
        at: Long = FDec.at(2026, 12, 2, 10, 0),
        tags: List<String> = emptyList(),
        note: String = "",
    ) = ExportRow(id, type, parent, child, cny, currency, original, rate, at, tags, note)

    // X: 10.50 美元 @7.1234 → 74.80 元（10.50 × 7.1234 = 74.7957，四舍五入）
    private val x = row(
        id = 11, parent = "购物", child = "数码电器", cny = 7480, currency = Currency.USD, original = 1050,
        rate = 7_123_400, at = FDec.at(2026, 12, 5, 20, 15), tags = listOf("旅行", "日本"), note = "Apple, \"Store\"",
    )

    // W8-01
    @Test
    fun `empty export is exactly BOM plus header line`() {
        assertArrayEquals(bom + header.toByteArray(Charsets.UTF_8), CsvExporter.export(emptyList(), zone))
    }

    // W8-02
    @Test
    fun `CNY and USD rows have exact columns`() {
        val rows = listOf(FDec.E1, FDec.E2, FDec.E6).map(ExportFixtures::row) + x
        val expected =
            "2026-12-01,07:30,支出,餐饮,三餐,30.00,人民币,,,,\r\n" +
                "2026-12-01,12:00,支出,餐饮,,25.00,人民币,,,,\r\n" +
                "2026-12-05,20:15,支出,购物,数码电器,74.80,美元,10.50,7.123400,旅行、日本,\"Apple, \"\"Store\"\"\"\r\n" +
                "2026-12-10,09:00,收入,工资,,12000.00,人民币,,,,\r\n"
        assertEquals(expected, dataText(rows))
    }

    // W8-03
    @Test
    fun `notes starting with a formula character get a leading apostrophe`() {
        val cases = listOf(
            "=SUM(A1)" to "'=SUM(A1)",
            "+86" to "'+86",
            "-5" to "'-5",
            "@x" to "'@x",
            "a=b" to "a=b",
            " =x" to " =x",
        )
        for ((note, expected) in cases) {
            val line = dataText(listOf(row(note = note)))
            assertEquals("note $note", "2026-12-02,10:00,支出,餐饮,三餐,1.00,人民币,,,,$expected\r\n", line)
        }
    }

    // W8-03b
    @Test
    fun `formula guard covers category names and the joined tag field but never numbers`() {
        val a = row(parent = "=HYPERLINK", child = "+子类", tags = listOf("-负", "旅行"))
        assertEquals("2026-12-02,10:00,支出,'=HYPERLINK,'+子类,1.00,人民币,,,'-负、旅行,\r\n", dataText(listOf(a)))
        val b = row(tags = listOf("旅行", "@x"))
        assertEquals("2026-12-02,10:00,支出,餐饮,三餐,1.00,人民币,,,旅行、@x,\r\n", dataText(listOf(b)))
        val income = row(type = EntryType.INCOME, parent = "工资", child = "", cny = 1)
        assertEquals("2026-12-02,10:00,收入,工资,,0.01,人民币,,,,\r\n", dataText(listOf(income)))
    }

    // W8-04
    @Test
    fun `line breaks and quotes inside a note are quoted`() {
        assertEquals("2026-12-02,10:00,支出,餐饮,三餐,1.00,人民币,,,,\"第一行\n第二行\"\r\n", dataText(listOf(row(note = "第一行\n第二行"))))
        assertEquals("2026-12-02,10:00,支出,餐饮,三餐,1.00,人民币,,,,\"a\rb\"\r\n", dataText(listOf(row(note = "a\rb"))))
        assertEquals("2026-12-02,10:00,支出,餐饮,三餐,1.00,人民币,,,,\"\"\"\"\r\n", dataText(listOf(row(note = "\""))))
    }

    private val nastyText: Arb<String> = Arb.choice(
        Arb.string(0..12),
        Arb.list(Arb.element(",", "\"", "\r", "\n", "\r\n", "=", "+", "-", "@", "a", " ", "旅", "日本", "😀", "'", "、"), 0..10)
            .map { it.joinToString("") },
        Arb.stringPattern("[=+\\-@][a-z,\"]{0,5}"),
    )

    private fun guarded(raw: String) = if (raw.isNotEmpty() && raw[0] in "=+-@") "'$raw" else raw

    // W8-05
    @Test
    fun `every text field round-trips through an RFC 4180 reader`(): Unit = runBlocking {
        val one = Arb.bind(nastyText, nastyText, Arb.list(nastyText.map { it.ifEmpty { "t" } }, 0..3), nastyText) { p, c, tags, note ->
            row(parent = p, child = c, tags = tags, note = note)
        }
        checkAll(Arb.list(one, 1..5)) { rows ->
            val parsed = Rfc4180.parse(text(CsvExporter.export(rows, zone)))
            assertEquals(rows.size + 1, parsed.size)
            parsed.forEach { assertEquals(11, it.size) }
            rows.zip(parsed.drop(1)).forEach { (r, fields) ->
                assertEquals(guarded(r.parentCategory), fields[3])
                assertEquals(guarded(r.childCategory), fields[4])
                assertEquals(guarded(r.tags.joinToString("、")), fields[9])
                assertEquals(guarded(r.note), fields[10])
            }
        }
    }

    private fun cents(text: String): Long = (AmountParser.parseYuanToCents(text) as MoneyResult.Ok).value

    // W8-06
    @Test
    fun `sum of exported amounts by type equals the monthly summary`(): Unit = runBlocking {
        val range = MonthRange.of(FDec.DEC, zone)
        // 时间集中在月初、月末边界前后几毫秒到一天，以便常常落在边界上
        val nearEdge = Arb.bind(Arb.element(range.start, range.endExclusive), Arb.element(1L, 1_000L, 3_600_000L), Arb.long(-24L..24L)) { e, unit, k ->
            e + unit * k
        }
        val ids = FDec.categories.map { it.id }
        val entries = Arb.bind(Gen.entries(ids, times = range.start - 86_400_000L..range.endExclusive + 86_400_000L, size = 0..40), Arb.list(nearEdge, 0..20)) { list, edges ->
            list + edges.mapIndexed { i, t -> FDec.E1.copy(id = 10_000L + i, occurredAt = t) }
        }
        val filter = DateRangeFilter(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), zone)
        checkAll(entries) { all ->
            val inRange = filter.filter(all) { it.occurredAt }
            val parsed = Rfc4180.parse(text(CsvExporter.export(inRange.map(ExportFixtures::row), zone))).drop(1)
            val summary = MonthlySummary.of(all, FDec.DEC, zone)
            assertEquals(summary.expenseCents, parsed.filter { it[2] == "支出" }.sumOf { cents(it[5]) })
            assertEquals(summary.incomeCents, parsed.filter { it[2] == "收入" }.sumOf { cents(it[5]) })
            assertEquals(all.count { it.occurredAt in range }, parsed.size)
        }
    }

    // W8-07
    @Test
    fun `foreign rows print rate with six decimals and original amount exactly`(): Unit = runBlocking {
        val one = Arb.bind(Arb.enum<Currency>(), Arb.long(1L..AmountParser.MAX_CENTS), Arb.long(1L..RateParser.MAX_MICROS)) { cur, orig, rate ->
            if (cur == Currency.CNY) row(cny = orig, currency = cur) else row(cny = 1, currency = cur, original = orig, rate = rate)
        }
        checkAll(Arb.list(one, 1..8)) { rows ->
            val parsed = Rfc4180.parse(text(CsvExporter.export(rows, zone))).drop(1)
            rows.zip(parsed).forEach { (r, f) ->
                if (r.currency == Currency.CNY) {
                    assertEquals("", f[7]); assertEquals("", f[8])
                } else {
                    assertTrue(f[8], Regex("""^\d+\.\d{6}$""").matches(f[8]))
                    assertEquals(MoneyResult.Ok(r.rateMicros), RateParser.parseRate(f[8]))
                    assertEquals(MoneyResult.Ok(r.originalCents), AmountParser.parseYuanToCents(f[7]))
                }
            }
        }
    }

    // W8-08
    @Test
    fun `entries in a hidden category are exported`() {
        val line = dataText(listOf(ExportFixtures.row(FDec.E10)))
        assertTrue(line, line.endsWith(",娱乐,游戏,40.00,人民币,,,,\r\n"))
        assertEquals("2026-12-20,20:00,支出,娱乐,游戏,40.00,人民币,,,,\r\n", line)
    }

    // W8-09
    @Test
    fun `output does not depend on input order and repeats byte for byte`(): Unit = runBlocking {
        val ids = FDec.categories.map { it.id }
        checkAll(100, Gen.entries(ids, size = 0..40)) { all ->
            val rows = all.map(ExportFixtures::row)
            val a = CsvExporter.export(rows, zone)
            assertArrayEquals(a, CsvExporter.export(rows.shuffled(), zone))
            assertArrayEquals(a, CsvExporter.export(rows, zone))
        }
    }

    // W8-09b
    @Test
    fun `ties at the same instant are ordered by id`() {
        val at = FDec.at(2026, 12, 2, 10, 0)
        val seven = row(id = 7, at = at, note = "七")
        val three = row(id = 3, at = at, note = "三")
        val a = CsvExporter.export(listOf(seven, three), zone)
        val b = CsvExporter.export(listOf(three, seven), zone)
        assertArrayEquals(a, b)
        val notes = Rfc4180.parse(text(a)).drop(1).map { it[10] }
        assertEquals(listOf("三", "七"), notes)
    }

    // W8-02 / W8-08 companion: time column uses the given zone, not the JVM default.
    @Test
    fun `date and time follow the zone passed in`() {
        val t = 1_796_081_400_000 // 2026-12-01 07:30 Shanghai = 2026-11-30 23:30 UTC
        val utc = String(CsvExporter.export(listOf(row(at = t)), FDec.UTC), Charsets.UTF_8)
        assertTrue(utc, utc.contains("\r\n2026-11-30,23:30,支出,"))
    }
}
