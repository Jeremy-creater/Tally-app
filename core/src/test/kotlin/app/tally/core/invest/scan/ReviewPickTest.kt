package app.tally.core.invest.scan

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestNames
import app.tally.core.invest.PortfolioRef
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.OPENING
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F20-24：记一笔页已选标的时，识别结果记到该标的。全部假数据。 */
class ReviewPickTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(text: String) = LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-20 18:00")
    private val e8 = 100_000_000L

    private val s = 10L
    private val library = ScanLibrary(
        listOf(PortfolioRef(1, CNY), PortfolioRef(2, CNY), PortfolioRef(3, USDT)),
        listOf(
            ScanSecurity(10, 1, "示例简称", "510000"),
            ScanSecurity(12, 1, "示例基金", "159002"),
            ScanSecurity(14, 1, "另一标的", "600009"),
        ),
    )

    private fun trade(name: String?, code: String?, currency: InvestCurrency = CNY) =
        RecognizedTrade(name, code, BUY, 300 * e8, 250_000_000, 75_000, null, currency, LocalDate.of(2026, 4, 7), LocalTime.of(10, 11))

    private val a = trade("示例ETF", "159000")

    private fun base(trades: List<RecognizedTrade>, lib: ScanLibrary = library) = trades.map { ReviewRules.draft(it, lib) }

    private fun applied(trades: List<RecognizedTrade>, lib: ScanLibrary = library, id: Long = s) = trades.map {
        ReviewRules.draft(it, lib).copy(
            security = SecurityPick.Existing(id),
            rememberAlias = ReviewRules.match(it.name, it.code, it.currency, lib) == SecurityMatch.NotFound,
        )
    }

    private fun drafts(trades: List<RecognizedTrade>, selected: Long? = s, lib: ScanLibrary = library) =
        ReviewRules.drafts(trades, lib, selected)

    private fun assertApplied(trades: List<RecognizedTrade>, lib: ScanLibrary = library) =
        assertEquals("$trades", applied(trades, lib), drafts(trades, lib = lib))

    private fun assertBase(trades: List<RecognizedTrade>, selected: Long? = s, lib: ScanLibrary = library) =
        assertEquals("$trades", base(trades, lib), drafts(trades, selected, lib))

    @Test
    fun `D1 different wording and unnamed rows are recorded to the selected security`() {
        val got = drafts(listOf(a, trade(null, null)))
        assertEquals(listOf(SecurityPick.Existing(10), SecurityPick.Existing(10)), got.map { it.security })
        assertEquals(listOf(true, true), got.map { it.rememberAlias })
        assertEquals(listOf("示例ETF" to "159000", null to null), got.map { it.recognizedName to it.recognizedCode })
        assertApplied(listOf(a, trade(null, null)))
    }

    @Test
    fun `D2 a match to another security is overridden and not remembered`() {
        val got = drafts(listOf(trade("示例基金", "159002"))).single()
        assertEquals(SecurityPick.Existing(10) to false, got.security to got.rememberAlias)
    }

    @Test
    fun `D3 an ambiguous match is not remembered`() {
        val lib = library.copy(securities = library.securities + ScanSecurity(20, 1, "重名", null) + ScanSecurity(21, 2, "重名", null))
        val got = drafts(listOf(trade("重名", null)), lib = lib).single()
        assertEquals(SecurityPick.Existing(10) to false, got.security to got.rememberAlias)
    }

    @Test
    fun `D4 nothing selected or a deleted selection changes nothing`() {
        assertBase(listOf(a), selected = null)
        assertBase(listOf(a), selected = 999)
    }

    @Test
    fun `D5 one row of another currency turns the whole batch off`() {
        val rows = listOf(a, a.copy(currency = USDT))
        assertBase(rows)
        assertBase(rows.reversed())
    }

    @Test
    fun `D6 rows that match one existing security are the same`() {
        assertApplied(listOf(trade("示例基金", null), trade(null, "159002")))
        val lib = library.copy(aliases = mapOf("别称" to 12L))
        assertApplied(listOf(trade("别称", null), trade("又一个名", "159002")), lib)
    }

    @Test
    fun `D7 equal codes are the same security`() = assertApplied(listOf(trade("甲", "abc1"), trade("乙", "ABC1")))

    @Test
    fun `D8 the same name with one code missing is the same security`() =
        assertApplied(listOf(trade("甲", null), trade("甲", "111111")))

    @Test
    fun `D9 the same name with conflicting codes is not`() = assertBase(listOf(trade("甲", "111111"), trade("甲", "222222")))

    @Test
    fun `D10 different names without a common code are not`() {
        assertBase(listOf(trade("甲", null), trade("乙", null)))
        assertBase(listOf(trade("甲", "111111"), trade("乙", null)))
    }

    @Test
    fun `D11 every pair is compared`() = assertBase(listOf(trade("甲", null), trade("甲", "111111"), trade("甲", "222222")))

    @Test
    fun `D12 unnamed rows do not count`() {
        val unnamed = trade(null, null)
        assertApplied(listOf(unnamed, a, unnamed))
        assertBase(listOf(unnamed, trade("甲", null), trade("乙", null)))
        assertEquals(emptyList<ReviewDraft>(), drafts(emptyList()))
    }

    // ---------- 性质 ----------

    private val generated = library.copy(aliases = mapOf("甲" to 14L))

    private fun randomRow(rnd: Random) = trade(
        listOf("甲", "乙", "示例基金", null).random(rnd),
        listOf("111111", "222222", "159002", null).random(rnd),
        listOf(CNY, USDT).random(rnd),
    )

    private fun randomRows(rnd: Random) = List(rnd.nextInt(0, 6)) { randomRow(rnd) }

    @Test
    fun `D13 all or nothing`(): Unit = runBlocking {
        checkAll(500, Arb.int()) { seed ->
            val rnd = Random(seed)
            val rows = randomRows(rnd)
            val selected = listOf(10L, 12L, 999L, null).random(rnd)
            val got = drafts(rows, selected, generated)
            val base = base(rows, generated)
            if (selected == null || selected == 999L || rows.any { it.currency != CNY }) {
                assertEquals(base, got)
            } else {
                assertTrue("$rows $selected $got", got == base || got == applied(rows, generated, selected))
            }
        }
    }

    @Test
    fun `D14 order and repetition do not change the branch`(): Unit = runBlocking {
        checkAll(500, Arb.int()) { seed ->
            val rows = randomRows(Random(seed))
            fun on(list: List<RecognizedTrade>) = drafts(list, lib = generated) == applied(list, generated)
            // 空批和已经等于逐行结果的批分不出两条路，下面的比较对它们同样成立
            if (base(rows, generated) != applied(rows, generated)) {
                assertEquals("$rows", on(rows), on(rows.reversed()))
                assertEquals("$rows", on(rows), on(rows + rows))
            }
        }
    }

    @Test
    fun `D15 copies of one row apply and two distinct unknown securities never do`(): Unit = runBlocking {
        checkAll(500, Arb.int()) { seed ->
            val rnd = Random(seed)
            val one = randomRow(rnd).copy(currency = CNY)
            assertApplied(List(rnd.nextInt(1, 6)) { one })
            val others = List(rnd.nextInt(0, 4)) { randomRow(rnd).copy(currency = CNY) }
            assertBase((others + trade("丙", "333333") + trade("丁", "444444")).shuffled(rnd))
        }
    }

    @Test
    fun `G1 two different existing securities are not overridden`() {
        assertBase(listOf(trade("示例简称", null), trade("示例基金", null)))
        assertBase(listOf(trade("示例基金", "159002"), trade("另一标的", null)))
    }

    @Test
    fun `G2 a name only row and a code only row are not the same`() = assertBase(listOf(trade("甲", null), trade(null, "222222")))

    // ---------- 核对页：图上写的是 ----------

    private fun row(
        name: String?,
        code: String?,
        security: SecurityPick = SecurityPick.Existing(10),
    ) = ReviewDraft(name, code, CNY, security, BUY, "300", "2.500", null, LocalDate.of(2026, 4, 7), LocalTime.of(10, 11), 75_000)

    private fun review(vararg drafts: ReviewDraft, lib: ScanLibrary = library) = ReviewRules.review(drafts.toList(), lib, now, zone)

    private fun onImage(draft: ReviewDraft) = review(draft).single().onImageName

    @Test
    fun `R1 and R2 image wording shown when both differ`() {
        assertEquals("示例ETF", onImage(row("示例ETF", "159000")))
        assertEquals("159000", onImage(row(null, "159000")))
    }

    @Test
    fun `R3 and R4 nothing shown when one agrees, nothing was read or the row has no existing pick`() {
        assertEquals(
            List(5) { null },
            listOf(
                row("示例简称", "159000"),
                row("别名", "510000"),
                row(null, null),
                row("示例ETF", "159000", SecurityPick.New(null, "示例ETF", "159000")),
                row("示例ETF", "159000", SecurityPick.Unpicked),
            ).map(::onImage),
        )
    }

    @Test
    fun `R5 the law of the image wording`(): Unit = runBlocking {
        checkAll(500, Arb.int()) { seed ->
            val rnd = Random(seed)
            val words = listOf("ab", "AB", "cd", null)
            val name = words.random(rnd)
            val code = words.random(rnd)
            val security = ScanSecurity(10, 1, listOf("ab", "AB", "cd").random(rnd), words.random(rnd))
            val lib = library.copy(securities = listOf(security))
            for (pick in listOf(SecurityPick.Existing(10), SecurityPick.New(null, "x", null), SecurityPick.Unpicked)) {
                val differs = pick is SecurityPick.Existing && (name != null || code != null) &&
                    !InvestNames.same(name, security.name) && !InvestNames.same(code, security.code)
                val got = review(row(name, code, pick), lib = lib).single().onImageName
                assertEquals("$name $code $security $pick", if (differs) name ?: code else null, got)
            }
        }
    }

    // ---------- 默认值、查重、期初按选中的标的 ----------

    @Test
    fun `R6 default fee and time follow the selected security, not the image`() {
        fun shown(selected: ScanSecurity, image: RecognizedTrade): Pair<String, Long?> {
            val lib = library.copy(
                securities = listOf(selected),
                defaults = mapOf(1L to ScanDefaults(20, LocalTime.of(10, 10))),
            )
            val got = ReviewRules.review(ReviewRules.drafts(listOf(image.copy(time = null)), lib, selected.id), lib, now, zone).single()
            return got.fee to got.occurredAt
        }
        assertEquals("0.20" to at("2026-04-07 10:10"), shown(ScanSecurity(10, 1, "示例ETF简称", "510300"), trade("示例股票", "600001")))
        assertEquals("" to at("2026-04-07 12:00"), shown(ScanSecurity(10, 2, "示例股简称", "600001"), a))
    }

    @Test
    fun `R7 duplicate and opening are checked against the selected security`() {
        fun flags(stored: Trade): Set<ReviewFlag> {
            val lib = library.copy(trades = listOf(stored))
            return ReviewRules.review(drafts(listOf(a), lib = lib), lib, now, zone).single().flags
        }
        assertEquals(
            setOf(ReviewFlag.POSSIBLE_DUPLICATE),
            flags(Trade(1, 10, BUY, at("2026-04-07 10:11"), 300 * e8, 250_000_000, 0)),
        )
        assertEquals(setOf(ReviewFlag.BEFORE_OPENING), flags(Trade(1, 10, OPENING, at("2026-05-01 10:00"), e8, 0, 0, 100)))
    }
}
