package app.tally.core.invest.scan

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.PortfolioRef
import app.tally.core.invest.PriceParser
import app.tally.core.invest.QuantityParser
import app.tally.core.invest.FeeParser
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeDraftResult
import app.tally.core.invest.TradeDraftValidator
import app.tally.core.invest.TradeMath
import app.tally.core.invest.TradeType
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeType.SELL
import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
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

class ReviewRulesTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(text: String) = LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-20 18:00")
    private val e8 = 100_000_000L

    private val portfolios = listOf(PortfolioRef(1, CNY), PortfolioRef(2, CNY), PortfolioRef(3, USDT))
    private val securities = listOf(
        ScanSecurity(10, 1, "示例ETF", "159000"),
        ScanSecurity(11, 3, "AAAA", null),
        ScanSecurity(12, 1, "示例基金", "159002"),
    )
    private val library = ScanLibrary(portfolios, securities)

    private fun row(
        qty: String = "300",
        price: String? = "2.500",
        fee: String = "",
        type: TradeType? = BUY,
        date: String? = "2026-04-07",
        time: String? = "10:11",
        amount: Long? = 75_000,
        security: SecurityPick = SecurityPick.Existing(10),
        currency: InvestCurrency = CNY,
    ) = ReviewDraft(
        "示例ETF", "159000", currency, security, type, qty, price, fee,
        date?.let(LocalDate::parse), time?.let(LocalTime::parse), amount,
    )

    private fun review(draft: ReviewDraft, lib: ScanLibrary = library, at: Long = now) =
        ReviewRules.review(listOf(draft), lib, at, zone).single()

    private fun fields(r: ReviewRow) = r.problems.map { it.field }.toSet()

    // ---------- 价格、合计、金额核对 ----------

    @Test
    fun `R-01 computed price rounds half up`() {
        val r = review(row(qty = "128", price = null, amount = 100))
        assertEquals("0.0078125", r.price)
        assertTrue(r.priceComputed)
    }

    @Test
    fun `R-02 computed price that loses cents fails the check`() {
        val ok = review(row(qty = "30000", price = null, amount = 10_000))
        assertEquals(listOf("0.00333333", 10000L, AmountCheck.MATCH, true), listOf(ok.price, ok.totalMinor, ok.amountCheck, ok.checkedByDefault))
        val bad = review(row(qty = "30000000", price = null, amount = 10_000))
        assertEquals(listOf("0.00000333", 9990L, AmountCheck.MISMATCH, false), listOf(bad.price, bad.totalMinor, bad.amountCheck, bad.checkedByDefault))
        assertEquals(setOf(ReviewFlag.AMOUNT_MISMATCH), bad.flags)
    }

    @Test
    fun `R-03 impossible prices are a row problem, never a crash or a guess`() {
        val cases = listOf(
            row(qty = "300000000", price = null, amount = 100),
            row(qty = "0", price = null, amount = 100),
            row(qty = "0.00000001", price = null, amount = TradeMath.GROSS_MAX),
        )
        for (d in cases) {
            val r = review(d)
            assertEquals(null, r.batch)
            assertEquals("", r.price)
            assertEquals(null, r.totalMinor)
            assertTrue("$d ${r.problems}", ReviewField.PRICE in fields(r))
        }
    }

    @Test
    fun `R-04 one cent is tolerated, two are not`() {
        val got = listOf(74_998L, 74_999L, 75_000L, 75_001L, 75_002L).map { review(row(amount = it)).amountCheck }
        val m = AmountCheck.MATCH
        val x = AmountCheck.MISMATCH
        assertEquals(listOf(x, m, m, m, x), got)
        assertEquals(AmountCheck.NOT_CHECKED, review(row(amount = null)).amountCheck)
    }

    @Test
    fun `R-05 an 8 dp page price cut to 6 dp is flagged`() {
        val r = review(row(qty = "810372.77", price = "0.000012", amount = 1000))
        assertEquals(972L, r.totalMinor)
        assertEquals(AmountCheck.MISMATCH, r.amountCheck)
    }

    @Test
    fun `R-06 fee goes onto a buy and off a sell, and is left out of the check`() {
        val buy = review(row(fee = "0.20"))
        val sell = review(row(fee = "0.20", type = SELL))
        val none = review(row())
        assertEquals(listOf(75_020L, 74_980L, 75_000L), listOf(buy.totalMinor, sell.totalMinor, none.totalMinor))
        assertEquals(List(3) { AmountCheck.MATCH }, listOf(buy, sell, none).map { it.amountCheck })
    }

    @Test
    fun `R-07 total agrees with the validator used by manual entry`(): Unit = runBlocking {
        checkAll(
            300, Arb.element(BUY, SELL), Arb.long(1L, 1_000_000L * e8), Arb.long(1L, 100_000L * 1_000_000), Arb.long(0L, 10_000L),
        ) { type, q, p, fee ->
            val qty = QuantityParser.formatPlain(q)
            val price = PriceParser.formatPlain(p)
            val feeText = FeeParser.formatPlain(fee)
            val v = TradeDraftValidator.validate(TradeDraft(type, 10, qty, price, feeText, 0), Long.MAX_VALUE)
            val r = review(row(qty, price, feeText, type, amount = null))
            if (v is TradeDraftResult.Valid) {
                assertEquals(if (type == SELL) v.amounts.proceeds else v.amounts.cost, r.totalMinor)
                assertTrue(r.saveable)
            } else {
                assertEquals(null, r.batch)
            }
        }
    }

    @Test
    fun `R-08 an amount derived from qty and price passes, and fails from two cents off`(): Unit = runBlocking {
        checkAll(300, Arb.long(e8 / 100, 1_000L * e8), Arb.long(10_000L, 1_000L * 1_000_000), Arb.long(2L, 1000L), Arb.boolean()) { q, p, off, up ->
            val gross = (TradeMath.gross(q, p) as? MoneyResult.Ok)?.value ?: return@checkAll
            val d = row(QuantityParser.formatPlain(q), PriceParser.formatPlain(p))
            for (ok in listOf(-1L, 0L, 1L)) {
                assertEquals(AmountCheck.MATCH, review(d.copy(shownAmountMinor = gross + ok)).amountCheck)
            }
            assertEquals(AmountCheck.MISMATCH, review(d.copy(shownAmountMinor = gross + if (up) off else -off)).amountCheck)
        }
    }

    @Test
    fun `V-03 computed price follows the quantity until a price is typed`() {
        val d = row(qty = "0.15", price = null, amount = 600)
        assertEquals("40", review(d).price)
        assertEquals("20", review(d.copy(quantity = "0.3")).price)
        val typed = review(d.copy(quantity = "0.5", price = "30"))
        assertEquals(listOf("30", false), listOf(typed.price, typed.priceComputed))
    }

    // ---------- 时间 ----------

    // 非 ETF 的标的：ETF 只有日期时记 10:10（F20-23，见 EtfDefaultsTest）
    private fun timeOf(date: String, clock: String) =
        review(row(date = date, time = null, security = SecurityPick.New(2, "示例股票", "600001")), at = at(clock))

    @Test
    fun `T-01 today before noon takes the current minute`() {
        val a = timeOf("2026-12-20", "2026-12-20 10:30:45")
        assertEquals(at("2026-12-20 10:30"), a.occurredAt)
        assertTrue(a.timeAssumed)
        assertEquals(at("2026-12-20 11:59"), timeOf("2026-12-20", "2026-12-20 11:59").occurredAt)
    }

    @Test
    fun `T-02 otherwise date only means noon`() {
        assertEquals(at("2026-12-20 12:00"), timeOf("2026-12-20", "2026-12-20 12:00").occurredAt)
        assertEquals(at("2026-12-20 12:00"), timeOf("2026-12-20", "2026-12-20 18:00").occurredAt)
        assertEquals(at("2026-12-19 12:00"), timeOf("2026-12-19", "2026-12-20 09:00").occurredAt)
        val timed = review(row())
        assertEquals(listOf(at("2026-04-07 10:11"), false), listOf(timed.occurredAt, timed.timeAssumed))
    }

    @Test
    fun `T-03 a date-only time is never in the future and never leaves its date`(): Unit = runBlocking {
        checkAll(300, Arb.int(0, 1439), Arb.int(0, 3)) { minute, back ->
            val today = LocalDate.of(2026, 12, 20)
            val clock = today.atStartOfDay(zone).plusMinutes(minute.toLong()).plusSeconds(17).toInstant().toEpochMilli()
            val date = today.minusDays(back.toLong())
            val r = review(row(date = date.toString(), time = null), at = clock)
            val t = java.time.Instant.ofEpochMilli(r.occurredAt!!)
            assertTrue(r.occurredAt!! <= clock)
            assertEquals(date, t.atZone(zone).toLocalDate())
            assertTrue(r.saveable)
        }
    }

    @Test
    fun `T-04 a missing field blocks saving and is not filled in`() {
        fun blocked(d: ReviewDraft, field: ReviewField) {
            val r = review(d)
            assertEquals(null, r.batch)
            assertEquals("$d", setOf(field), fields(r))
        }
        blocked(row(date = null), ReviewField.DATE)
        assertEquals(null, review(row(date = null)).occurredAt)
        blocked(row(qty = "", amount = null), ReviewField.QUANTITY)
        blocked(row(price = null, amount = null), ReviewField.PRICE)
        blocked(row(security = SecurityPick.Unpicked), ReviewField.SECURITY)
        blocked(row(security = SecurityPick.New(null, "示例新", "159009")), ReviewField.PORTFOLIO)
        blocked(row(type = null), ReviewField.TYPE)
    }

    @Test
    fun `T-04b a new security is checked like a hand-made one`() {
        assertTrue(review(row(security = SecurityPick.New(2, "示例ETF", "159000"))).saveable)
        for (pick in listOf(
            SecurityPick.New(3, "示例新", null), // wrong currency
            SecurityPick.New(99, "示例新", null), // no such portfolio
            SecurityPick.New(1, "示例ETF", null), // name taken
            SecurityPick.New(1, "示例新", "159000"), // code taken
            SecurityPick.New(1, "示".repeat(21), null),
        )) {
            assertEquals("$pick", null, review(row(security = pick)).batch)
        }
        // An existing security in a portfolio of another currency, or a deleted one.
        assertEquals(setOf(ReviewField.SECURITY), fields(review(row(security = SecurityPick.Existing(11)))))
        assertEquals(setOf(ReviewField.SECURITY), fields(review(row(security = SecurityPick.Existing(99)))))
    }

    @Test
    fun `T-05 a date after now cannot be saved`() {
        val r = review(row(date = "2027-03-04", time = null))
        assertEquals(null, r.batch)
        assertEquals(listOf(ReviewProblem(ReviewField.TIME, "时间不能晚于现在")), r.problems)
        assertEquals(null, review(row(date = "2026-12-20", time = "18:01")).batch)
        assertTrue(review(row(date = "2026-12-20", time = "18:00")).saveable)
    }

    @Test
    fun `T-06 flags are exactly what applies and only the unchecking ones uncheck`(): Unit = runBlocking {
        checkAll(100, Arb.boolean(), Arb.boolean(), Arb.boolean(), Arb.boolean()) { mismatch, dup, opening, disagree ->
            val trades = buildList {
                if (dup) add(Trade(1, 10, BUY, at("2026-04-07 10:11"), 300 * e8, 250_000_000, 0))
                if (opening) add(Trade(2, 10, OPENING, at("2026-05-01 00:30"), e8, 0, 0, 100))
            }
            val d = row(amount = if (mismatch) 1L else 75_000L).copy(quantityDisagrees = disagree)
            val r = review(d, library.copy(trades = trades))
            val expected = buildSet {
                if (mismatch) add(ReviewFlag.AMOUNT_MISMATCH)
                if (dup) add(ReviewFlag.POSSIBLE_DUPLICATE)
                if (opening) add(ReviewFlag.BEFORE_OPENING)
                if (disagree) add(ReviewFlag.QUANTITY_DISAGREES)
            }
            assertEquals(expected, r.flags)
            assertEquals(!(mismatch || dup || opening), r.checkedByDefault)
            assertTrue(r.saveable)
        }
    }

    // ---------- 匹配标的 ----------

    private fun match(name: String?, code: String?, currency: InvestCurrency = CNY, lib: ScanLibrary = library) =
        ReviewRules.match(name, code, currency, lib)

    @Test
    fun `M-01 code, name ignoring case, alias`() {
        assertEquals(SecurityMatch.Found(10), match("别的名字", "159000"))
        assertEquals(SecurityMatch.Found(11), match("aaaa", null, USDT))
        val alias = library.copy(aliases = mapOf("示例科技" to 12L, "bbbb" to 11L))
        assertEquals(SecurityMatch.Found(12), match("示例科技", null, lib = alias))
        assertEquals(SecurityMatch.Found(11), match("BBBB", "BBBB", USDT, alias))
    }

    @Test
    fun `M-02 a real security beats a remembered alias`() {
        val lib = library.copy(
            securities = securities + ScanSecurity(7, 3, "别的", null) + ScanSecurity(3, 3, "CCCC币", "CCCC"),
            aliases = mapOf("CCCC" to 7L),
        )
        assertEquals(SecurityMatch.Found(3), match("CCCC", "CCCC", USDT, lib))
    }

    @Test
    fun `M-03 ambiguous, dangling and unknown pick nothing`() {
        val two = library.copy(securities = securities + ScanSecurity(13, 2, "示例ETF", "159000"))
        assertEquals(SecurityMatch.Ambiguous(listOf(10L, 13L)), match("示例ETF", "159000", lib = two))
        assertEquals(SecurityMatch.Ambiguous(listOf(10L, 13L)), match("示例ETF", null, lib = two))
        assertEquals(SecurityMatch.NotFound, match("示例科技", null, lib = library.copy(aliases = mapOf("示例科技" to 99L))))
        assertEquals(SecurityMatch.NotFound, match("无此标的", "000000"))
        assertEquals(SecurityMatch.NotFound, match(null, null))
    }

    @Test
    fun `M-04 only portfolios of the row currency`() {
        assertEquals(SecurityMatch.NotFound, match("AAAA", "AAAA", CNY))
        assertEquals(SecurityMatch.NotFound, match("示例ETF", "159000", USDT))
        assertEquals(SecurityMatch.NotFound, match("示例科技", null, USDT, library.copy(aliases = mapOf("示例科技" to 10L))))
    }

    @Test
    fun `M-05 a match has the row currency and unrelated securities change nothing`(): Unit = runBlocking {
        checkAll(200, Arb.int(), Arb.element(CNY, USDT)) { seed, currency ->
            val rnd = Random(seed)
            val names = listOf("甲", "乙", "丙", "a", "A")
            val list = List(rnd.nextInt(0, 6)) {
                ScanSecurity(it + 1L, portfolios.random(rnd).id, names.random(rnd), if (rnd.nextBoolean()) "c${rnd.nextInt(3)}" else null)
            }
            val lib = ScanLibrary(portfolios, list, mapOf("甲" to rnd.nextLong(1, 7)))
            val name = names.random(rnd)
            val code = if (rnd.nextBoolean()) "c${rnd.nextInt(3)}" else null
            val got = match(name, code, currency, lib)
            if (got is SecurityMatch.Found) {
                val pid = list.single { it.id == got.securityId }.portfolioId
                assertEquals(currency, portfolios.single { it.id == pid }.currency)
            }
            val more = lib.copy(securities = list + ScanSecurity(100, 1, "无关", "zzz") + ScanSecurity(101, 3, "无关2", null))
            assertEquals(got, match(name, code, currency, more))
        }
    }

    @Test
    fun `X-07 the code is matched before the name`() {
        val lib = ScanLibrary(portfolios, listOf(ScanSecurity(1, 1, "别的名字", "159001"), ScanSecurity(2, 1, "示例ETF", "159999")))
        assertEquals(SecurityMatch.Found(1), match("示例ETF", "159001", lib = lib))
    }

    // ---------- 从识别结果起草 ----------

    private val recognized = RecognizedTrade(
        "示例ETF", "159000", BUY, 300 * e8, 250_000_000, 75_000, 20, CNY, LocalDate.of(2026, 4, 7), LocalTime.of(10, 11),
    )

    @Test
    fun `draft carries the recognised values and the matched security`() {
        assertEquals(
            ReviewDraft(
                "示例ETF", "159000", CNY, SecurityPick.Existing(10), BUY, "300", "2.5", "0.20",
                LocalDate.of(2026, 4, 7), LocalTime.of(10, 11), 75_000,
            ),
            ReviewRules.draft(recognized, library),
        )
    }

    @Test
    fun `draft leaves unread values empty and computed prices open`() {
        val d = ReviewRules.draft(
            recognized.copy(type = null, qtyE8 = null, priceE8 = null, feeMinor = null, date = null, time = null, quantityDisagrees = true),
            library,
        )
        assertEquals(listOf(null, "", null, null, null, true), listOf(d.type, d.quantity, d.price, d.fee, d.date, d.quantityDisagrees))
        assertEquals(null, ReviewRules.draft(recognized.copy(priceComputed = true), library).price)
    }

    @Test
    fun `draft of an unknown or ambiguous security picks no portfolio`() {
        val unknown = recognized.copy(name = "示例新", code = "159009")
        assertEquals(SecurityPick.New(null, "示例新", "159009"), ReviewRules.draft(unknown, library).security)
        assertEquals(SecurityPick.New(null, "159009", "159009"), ReviewRules.draft(unknown.copy(name = null), library).security)
        assertEquals(SecurityPick.Unpicked, ReviewRules.draft(unknown.copy(name = null, code = null), library).security)
        val two = library.copy(securities = securities + ScanSecurity(13, 2, "示例ETF", "159000"))
        assertEquals(SecurityPick.Unpicked, ReviewRules.draft(recognized, two).security)
    }

    @Test
    fun `batch carries what was checked, and the alias only for a manual match`() {
        val d = row(fee = "0.20")
        assertEquals(
            BatchTrade(SecurityPick.Existing(10), CNY, BUY, "300", "2.500", "0.20", at("2026-04-07 10:11"), null),
            review(d).batch,
        )
        assertEquals("159000", review(d.copy(rememberAlias = true)).batch?.aliasKey)
        assertEquals("示例ETF", review(d.copy(rememberAlias = true, recognizedCode = null)).batch?.aliasKey)
    }

    // ---------- 可能记过、早于期初 ----------

    private fun stored(time: String, type: TradeType = BUY, qty: Long = 300 * e8, price: Long = 250_000_000, security: Long = 10, fee: Long = 0) =
        Trade(1, security, type, at(time), qty, price, fee)

    private fun dup(d: ReviewDraft, vararg trades: Trade) =
        ReviewFlag.POSSIBLE_DUPLICATE in review(d, library.copy(trades = trades.toList())).flags

    @Test
    fun `X-01 same minute, or same day when the row has no time`() {
        val db = stored("2026-04-07 10:11")
        assertEquals(
            listOf(true, false, true, false),
            listOf(row(time = "10:11:12"), row(time = "10:12"), row(time = null), row(date = "2026-04-08", time = null)).map { dup(it, db) },
        )
    }

    @Test
    fun `X-02 a stored noon counts as date only, and so does a date-only row`() {
        assertTrue(dup(row(), stored("2026-04-07 12:00")))
        assertTrue(dup(row(date = "2026-12-20", time = null), stored("2026-12-20 10:30")))
    }

    @Test
    fun `X-03 what is not a duplicate`() {
        val t = "2026-04-07 10:11"
        val others = listOf(
            stored(t, type = SELL), stored(t, qty = 300 * e8 + 1), stored(t, price = 250_000_001), stored(t, security = 12),
            stored(t, type = OPENING), stored(t, type = DIVIDEND),
        )
        assertEquals(List(others.size) { false }, others.map { dup(row(), it) })
        assertTrue(dup(row(fee = "9"), stored(t, fee = 5)))
    }

    @Test
    fun `X-04 the second of two identical rows in one batch is flagged`() {
        for (security in listOf(SecurityPick.Existing(10), SecurityPick.New(null, "示例ETF", "159000"))) {
            val a = row(security = security)
            val got = ReviewRules.review(listOf(a, a, a), library, now, zone).map { ReviewFlag.POSSIBLE_DUPLICATE in it.flags }
            assertEquals(listOf(false, true, true), got)
            val apart = ReviewRules.review(listOf(a, a.copy(time = LocalTime.of(10, 12))), library, now, zone)
            assertEquals(listOf(true, true), apart.map { it.checkedByDefault })
        }
    }

    @Test
    fun `X-05 the day is the ledger zone day`() {
        assertTrue(dup(row(time = null), stored("2026-04-07 00:30")))
    }

    @Test
    fun `X-06 a row on or before the latest opening day is unchecked`() {
        val trades = listOf(
            stored("2026-09-01 00:30", type = OPENING),
            stored("2026-10-01 00:30", type = OPENING),
            stored("2026-11-01 00:30", type = OPENING, security = 12),
        )
        val got = listOf("2026-09-30", "2026-10-01", "2026-10-02").map {
            review(row(date = it), library.copy(trades = trades))
        }
        assertEquals(listOf(false, false, true), got.map { it.checkedByDefault })
        assertEquals(setOf(ReviewFlag.BEFORE_OPENING), got[0].flags)
    }

    @Test
    fun `X-reimport every row already in the ledger is flagged`(): Unit = runBlocking {
        checkAll(200, Arb.int()) { seed ->
            val rnd = Random(seed)
            val drafts = List(rnd.nextInt(1, 8)) {
                row(
                    qty = rnd.nextInt(1, 500).toString(),
                    price = "${rnd.nextInt(1, 90)}.${rnd.nextInt(10)}",
                    fee = if (rnd.nextBoolean()) "1.00" else "",
                    type = if (rnd.nextBoolean()) BUY else SELL,
                    date = LocalDate.of(2026, 12, 20).minusDays(rnd.nextLong(0, 5)).toString(),
                    time = if (rnd.nextBoolean()) null else "%02d:%02d".format(rnd.nextInt(0, 18), rnd.nextInt(60)),
                    amount = null,
                )
            }
            val clock = at("2026-12-20 18:00")
            val first = ReviewRules.review(drafts, library, clock, zone)
            val saved = first.mapIndexed { i, r ->
                val b = r.batch!!
                Trade(
                    i + 1L, 10, b.type, b.occurredAt, (QuantityParser.parse(b.quantity) as MoneyResult.Ok).value,
                    (PriceParser.parse(b.price) as MoneyResult.Ok).value, rnd.nextLong(0, 500),
                )
            }.shuffled(rnd)
            val again = ReviewRules.review(drafts, library.copy(trades = saved), clock, zone)
            assertTrue(again.all { ReviewFlag.POSSIBLE_DUPLICATE in it.flags })
        }
    }


    @Test
    fun `two rows for a new security are matched by code or by name`() {
        fun second(a: ReviewDraft, b: ReviewDraft) =
            ReviewFlag.POSSIBLE_DUPLICATE in ReviewRules.review(listOf(a, b), library, now, zone)[1].flags
        fun fresh(name: String, code: String?, currency: InvestCurrency = CNY) =
            row(security = SecurityPick.New(null, name, code), currency = currency)
        val first = fresh("新标甲", "600001")
        assertTrue(second(first, fresh("另一个名字", "600001")))
        assertTrue(second(fresh("新标甲", null), fresh("新标甲", null)))
        assertEquals(false, second(first, fresh("新标乙", "600002")))
        assertEquals(false, second(first, fresh("新标甲", "600001", USDT)))
        assertEquals(false, second(first, row()))
    }

    // ---------- F20-8：以前按 6 位小数存下的记录 ----------

    private fun flaggedAt(storedE8: Long, newE8: Long) = dup(
        row(price = PriceParser.formatPlain(newE8), amount = null),
        stored("2026-04-07 10:11", price = storedE8),
    )

    @Test
    fun `Q1 a price saved at six decimals still matches the eight decimal one`() {
        val cases = listOf(1_234_600L, 1_234_567L, 1_234_601L, 1_234_500L, 1_234_700L)
        assertEquals(listOf(true, true, false, false, false), cases.map { flaggedAt(it, 1_234_567) })
    }

    @Test
    fun `Q2 the six decimal value rounds half up`() {
        assertEquals(
            listOf(true, false, true),
            listOf(flaggedAt(1_234_600, 1_234_550), flaggedAt(1_234_500, 1_234_550), flaggedAt(1_234_500, 1_234_549)),
        )
    }

    @Test
    fun `Q3 only the stored price may be the rounded one`() {
        assertEquals(listOf(false, false), listOf(flaggedAt(1_234_567, 1_234_600), flaggedAt(1_234_567, 1_234_571)))
    }

    @Test
    fun `Q4 the other conditions still apply to an old record`() {
        val d = row(price = "0.01234567", amount = null)
        val t = "2026-04-07 10:11"
        val old = 1_234_600L
        assertTrue(dup(d, stored(t, price = old)))
        val others = listOf(
            stored(t, price = old, qty = 300 * e8 + 1),
            stored(t, price = old, type = SELL),
            stored(t, price = old, security = 12),
            stored("2026-04-08 10:11", price = old),
            stored("2026-04-07 10:12", price = old),
            stored(t, price = old, type = OPENING),
        )
        assertEquals(List(others.size) { false }, others.map { dup(d, it) })
    }

    @Test
    fun `Q5 two rows of one batch are compared exactly`() {
        val rows = ReviewRules.review(
            listOf(row(price = "0.012346", amount = null), row(price = "0.01234567", amount = null)), library, now, zone,
        )
        assertEquals(listOf(false, false), rows.map { ReviewFlag.POSSIBLE_DUPLICATE in it.flags })
    }

    @Test
    fun `Q6 flagged exactly when the stored price is the new one or its six decimal rounding`(): Unit = runBlocking {
        checkAll(1000, Arb.long(1L, 10_000_000_000_000L), Arb.int(0, 5)) { p, pick ->
            val r = java.math.BigDecimal.valueOf(p, 8).setScale(6, java.math.RoundingMode.HALF_UP)
                .movePointRight(8).longValueExact()
            val saved = listOf(p, r, r - 100, r + 100, r + 1, p + 1)[pick]
            if (saved > 0) assertEquals("p=$p saved=$saved", saved == p || saved == r, flaggedAt(saved, p))
        }
    }
}
