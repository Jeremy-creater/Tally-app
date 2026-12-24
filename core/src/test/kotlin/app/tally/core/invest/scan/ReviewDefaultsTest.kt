package app.tally.core.invest.scan

import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.PortfolioRef
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.orNull
import io.kotest.property.checkAll
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** F20-23：图片识别的默认手续费和时间按标的所在组合取。全部假数据。 */
class ReviewDefaultsTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(text: String) = LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-20 18:00")
    private val e8 = 100_000_000L

    private val stock = SecurityPick.Existing(10)
    private val etf = SecurityPick.Existing(11)
    private val other = SecurityPick.Existing(20)
    private val coin = SecurityPick.Existing(30)

    private val base = ScanLibrary(
        listOf(PortfolioRef(1, CNY), PortfolioRef(2, CNY), PortfolioRef(3, USDT)),
        listOf(
            ScanSecurity(10, 1, "示例股票", "600001"),
            ScanSecurity(11, 1, "示例ETF", "159000"),
            ScanSecurity(20, 2, "另一股票", "600009"),
            ScanSecurity(30, 3, "示例ETF币", null),
        ),
    )

    private val usual = ScanDefaults(37, LocalTime.of(9, 45))
    private val second = ScanDefaults(5, LocalTime.of(14, 0))

    private fun with(p1: ScanDefaults? = null, p2: ScanDefaults? = null, p3: ScanDefaults? = null) =
        base.copy(defaults = listOfNotNull(p1?.let { 1L to it }, p2?.let { 2L to it }, p3?.let { 3L to it }).toMap())

    private fun row(
        security: SecurityPick = stock,
        type: TradeType? = BUY,
        fee: String? = null,
        time: String? = null,
        date: String = "2026-04-07",
        currency: InvestCurrency = CNY,
    ) = ReviewDraft(
        "示例标的", null, currency, security, type, "300", "2.500", fee,
        LocalDate.parse(date), time?.let(LocalTime::parse), 75_000,
    )

    private fun review(draft: ReviewDraft, lib: ScanLibrary, at: Long = now) =
        ReviewRules.review(listOf(draft), lib, at, zone).single()

    private fun seen(r: ReviewRow) = r.fee to r.occurredAt

    @Test
    fun `V1 nothing set means no fee and noon for every kind of security`() {
        val drafts = listOf(
            row(stock), row(etf), row(SecurityPick.New(1, "示例新", null)), row(coin, currency = USDT),
        ).flatMap { listOf(it, it.copy(type = SELL)) }
        for (draft in drafts) {
            val r = review(draft, base)
            assertEquals("$draft", listOf("", "", 75_000L), listOf(r.fee, r.batch?.fee, r.totalMinor))
            assertEquals("$draft", at("2026-04-07 12:00"), r.occurredAt)
            assertEquals("$draft", listOf(true, false), listOf(r.timeAssumed, r.feeDefaulted))
            assertEquals("$draft", LocalTime.NOON, r.dateOnlyTime)
        }
    }

    @Test
    fun `V2 a stock and a USDT coin take their portfolio's defaults`() {
        val buy = review(row(), with(p1 = usual))
        assertEquals(listOf("0.37", 75_037L, true), listOf(buy.fee, buy.totalMinor, buy.feeDefaulted))
        assertEquals(at("2026-04-07 09:45"), buy.occurredAt)
        assertEquals(74_963L, review(row(type = SELL), with(p1 = usual)).totalMinor)
        val usdt = review(row(coin, currency = USDT), with(p3 = usual))
        assertEquals("0.37" to at("2026-04-07 09:45"), seen(usdt))
    }

    @Test
    fun `V3 each of the two works alone`() {
        assertEquals("0.37" to at("2026-04-07 12:00"), seen(review(row(), with(p1 = ScanDefaults(feeMinor = 37)))))
        val timeOnly = review(row(), with(p1 = ScanDefaults(time = LocalTime.of(9, 45))))
        assertEquals("" to at("2026-04-07 09:45"), seen(timeOnly))
        assertEquals(false, timeOnly.feeDefaulted)
    }

    @Test
    fun `V4 a default of zero is still a default`() {
        val r = review(row(), with(p1 = ScanDefaults(feeMinor = 0)))
        assertEquals(listOf("0.00", 75_000L, true), listOf(r.fee, r.totalMinor, r.feeDefaulted))
    }

    @Test
    fun `V5 what is on the image or typed wins`() {
        val lib = with(p1 = usual)
        val got = listOf("0.00", "5.00", "").map { review(row(fee = it), lib) }
        assertEquals(listOf("0.00", "5.00", ""), got.map { it.fee })
        assertEquals(List(3) { false }, got.map { it.feeDefaulted })
        val timed = review(row(time = "14:05"), lib)
        assertEquals(listOf(at("2026-04-07 14:05"), false), listOf(timed.occurredAt, timed.timeAssumed))
    }

    @Test
    fun `V6 a dividend has no fee`() {
        val lib = with(p1 = usual)
        val dividend = review(row(type = DIVIDEND), lib)
        assertEquals(listOf("", true, at("2026-04-07 09:45")), listOf(dividend.fee, dividend.saveable, dividend.occurredAt))
        assertEquals("0.37", review(row(type = DIVIDEND).copy(type = BUY), lib).fee)
        assertEquals("0.37", review(row(type = null), lib).fee)
    }

    @Test
    fun `V7 the portfolio of the picked security decides`() {
        val lib = with(p1 = usual, p2 = second)
        val first = "0.37" to at("2026-04-07 09:45")
        val later = "0.05" to at("2026-04-07 14:00")
        val none = "" to at("2026-04-07 12:00")
        val picks = listOf(
            stock, other, SecurityPick.New(1, "示例新", null), SecurityPick.New(2, "示例新", null),
            SecurityPick.New(null, "示例新", null), SecurityPick.Unpicked,
        )
        assertEquals(listOf(first, later, first, later, none, none), picks.map { seen(review(row(it), lib)) })
        assertEquals("", review(row(fee = "").copy(security = other), lib).fee)
        assertEquals(at("2026-04-07 15:00"), review(row(time = "15:00").copy(security = other), lib).occurredAt)
    }

    @Test
    fun `V8 recording to the selected security uses its portfolio`() {
        val image = RecognizedTrade(
            "示例股票", "600001", BUY, 300 * e8, 250_000_000, 75_000, null, CNY, LocalDate.of(2026, 4, 7), null,
        )
        val lib = with(p1 = usual, p2 = second)
        val got = ReviewRules.review(ReviewRules.drafts(listOf(image), lib, 20), lib, now, zone).single()
        assertEquals("0.05" to at("2026-04-07 14:00"), seen(got))
    }

    @Test
    fun `V9 today before the default time takes the current minute`() {
        fun time(default: LocalTime?, clock: String, date: String = "2026-12-20"): Long? {
            val r = review(row(date = date), with(p1 = ScanDefaults(time = default)), at("2026-12-20 $clock"))
            assertEquals(emptyList<ReviewProblem>(), r.problems)
            return r.occurredAt
        }
        val late = LocalTime.of(14, 30)
        assertEquals(
            listOf("13:00", "14:29", "14:30", "14:30").map { at("2026-12-20 $it") },
            listOf("13:00:30", "14:29", "14:30", "15:00").map { time(late, it) },
        )
        assertEquals(at("2026-12-20 09:00"), time(LocalTime.of(9, 0), "10:00"))
        assertEquals(at("2026-12-20 11:00"), time(null, "11:00"))
        assertEquals(at("2026-12-20 12:00"), time(null, "13:00"))
        assertEquals(at("2026-12-19 23:59"), time(LocalTime.of(23, 59), "10:00", date = "2026-12-19"))
    }

    @Test
    fun `V10 a default fee above the sale proceeds blocks a sell only`() {
        val all = review(row(type = SELL), with(p1 = ScanDefaults(feeMinor = 75_000)))
        assertEquals(listOf(true, 0L), listOf(all.saveable, all.totalMinor))
        val tooMuch = with(p1 = ScanDefaults(feeMinor = 75_001))
        val over = review(row(type = SELL), tooMuch)
        assertEquals(null, over.batch)
        assertEquals(listOf(ReviewProblem(ReviewField.FEE, "手续费不能超过成交额")), over.problems)
        assertEquals(true, review(row(), tooMuch).saveable)
    }

    private val defaultsArb = arbitrary {
        ScanDefaults(
            Arb.long(0L..75_000L).orNull().bind(),
            Arb.int(0..1439).orNull().bind()?.let { LocalTime.of(it / 60, it % 60) },
        )
    }

    @Test
    fun `V11 the identity of the security never matters`(): Unit = runBlocking {
        checkAll(
            300,
            defaultsArb,
            Arb.element("示例ETF", "示例股票", "示例etf联接", "示例标的"),
            Arb.element("159000", "510300", "600001", null),
            Arb.element(CNY, USDT),
            Arb.element(BUY, SELL, DIVIDEND),
        ) { d, name, code, currency, type ->
            val portfolio = if (currency == CNY) 1L else 3L
            fun result(name: String, code: String?, pick: SecurityPick): List<Any?> {
                val lib = base.copy(securities = listOf(ScanSecurity(99, portfolio, name, code)), defaults = mapOf(portfolio to d))
                val r = review(row(pick, type, currency = currency).copy(recognizedName = name, recognizedCode = code), lib)
                return listOf(r.fee, r.totalMinor, r.occurredAt, r.dateOnlyTime, r.feeDefaulted)
            }
            val reference = result("甲", null, SecurityPick.Existing(99))
            assertEquals(reference, result(name, code, SecurityPick.Existing(99)))
            assertEquals(reference, result(name, code, SecurityPick.New(portfolio, "新$name", null)))
        }
    }

    @Test
    fun `V12 other portfolios do not leak in and image values ignore defaults`(): Unit = runBlocking {
        checkAll(300, defaultsArb, defaultsArb, defaultsArb) { a, b, c ->
            assertEquals(review(row(), with(p1 = a)), review(row(), with(p1 = a, p2 = b, p3 = c)))
            val full = row(fee = "1.5", time = "09:31")
            val plain = review(full, base)
            val got = review(full, with(p1 = a, p2 = b, p3 = c))
            assertEquals(plain.copy(dateOnlyTime = got.dateOnlyTime, flags = got.flags), got)
        }
    }

    @Test
    fun `V13 what is saved is what the row shows`(): Unit = runBlocking {
        checkAll(
            500,
            defaultsArb,
            Arb.element(BUY, SELL, DIVIDEND),
            Arb.element(null, "", "1.5"),
            Arb.element(null, "09:31"),
            Arb.element(stock, other),
        ) { d, type, fee, time, security ->
            val lib = with(p1 = d, p2 = second)
            val setting = if (security == stock) d else second
            val r = review(row(security, type, fee, time), lib)
            val expected = if (type == DIVIDEND) "" else fee ?: setting.feeMinor?.let(FeeParser::formatPlain).orEmpty()
            assertEquals(expected, r.fee)
            val minor = if (expected.isEmpty()) 0L else (FeeParser.parse(expected) as MoneyResult.Ok).value
            // 默认手续费可能超过卖出所得，那时整行不能保存（V10）
            if (type == SELL && minor > 75_000) return@checkAll
            val batch = r.batch!!
            assertEquals(r.fee, batch.fee)
            assertEquals(r.occurredAt, batch.occurredAt)
            if (type != DIVIDEND) assertEquals(if (type == SELL) 75_000 - minor else 75_000 + minor, r.totalMinor)
        }
    }

    // ---------- 查重（F20-13） ----------

    private val clocks = listOf("09:45", "10:10", "12:00", "14:00")

    private fun dup(lib: ScanLibrary, security: SecurityPick.Existing, stored: String, date: String = "2026-04-07", type: TradeType = BUY): Boolean {
        val trade = Trade(1, security.securityId, type, at("$date $stored"), 300 * e8, 250_000_000, 0)
        return ReviewFlag.POSSIBLE_DUPLICATE in review(row(security, time = "09:31"), lib.copy(trades = listOf(trade))).flags
    }

    @Test
    fun `Q1 with nothing set only a stored noon is date only`() {
        for (security in listOf(etf, stock)) {
            assertEquals(listOf(false, false, true, false), clocks.map { dup(base, security, it) })
        }
    }

    @Test
    fun `Q2 the portfolio's default time counts as date only too`() {
        assertEquals(listOf(true, false, true, false), clocks.map { dup(with(p1 = usual), stock, it) })
    }

    @Test
    fun `Q3 the default time of the row's own portfolio is used`() {
        val lib = with(p1 = usual, p2 = second)
        assertEquals(listOf(true, false, true, false), clocks.map { dup(lib, stock, it) })
        assertEquals(listOf(false, false, true, true), clocks.map { dup(lib, other, it) })
    }

    @Test
    fun `Q4 another day or an opening is never a duplicate`() {
        val lib = with(p1 = usual)
        assertEquals(listOf(false, false), listOf("09:45", "12:00").map { dup(lib, stock, it, date = "2026-04-06") })
        assertEquals(false, dup(lib, stock, "09:45", type = OPENING))
    }

    @Test
    fun `Q5 flagged exactly when the stored clock is noon or the default time`(): Unit = runBlocking {
        checkAll(500, Arb.int(0..1439).orNull(), Arb.int(0..1439), Arb.element(true, false)) { s, random, same ->
            val minute = if (same && s != null) s else random
            if (minute == 9 * 60 + 31) return@checkAll
            fun clock(m: Int) = LocalTime.of(m / 60, m % 60)
            val lib = with(p1 = ScanDefaults(time = s?.let(::clock)))
            assertEquals("$s $minute", minute == 720 || minute == s, dup(lib, stock, clock(minute).toString()))
        }
    }
}
