package app.tally.core.invest

import app.tally.core.invest.InvestTradeGen.NOW
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeDraftField.FEE
import app.tally.core.invest.TradeDraftField.GROSS
import app.tally.core.invest.TradeDraftField.QUANTITY
import app.tally.core.invest.TradeDraftField.SECURITY
import app.tally.core.invest.TradeDraftField.TIME
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.OPENING
import app.tally.core.invest.TradeDraftField.PRICE
import java.math.BigInteger
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** WI-3 V01-V10: the OPENING branch of TradeDraftValidator. */
class OpeningValidatorTest {
    private val day = at("2026-12-10 10:00") + 30_000
    private val base = TradeDraft(OPENING, 7L, "100", "", "5", day, gross = "1000")

    private fun validate(d: TradeDraft, now: Long = NOW) = TradeDraftValidator.validate(d, now)

    private fun valid(d: TradeDraft): TradeDraftResult.Valid =
        validate(d) as? TradeDraftResult.Valid ?: throw AssertionError("expected Valid for $d, got ${validate(d)}")

    private fun errors(d: TradeDraft): Map<TradeDraftField, TradeDraftProblem> =
        (validate(d) as? TradeDraftResult.Invalid)?.errors ?: fail("expected Invalid for $d").let { emptyMap() }

    private fun errorOf(d: TradeDraft, f: TradeDraftField): TradeDraftError? = errors(d)[f]?.error

    private fun input(e: InvestInputError) = TradeDraftError.Input(e)

    @Test
    fun `WI-3-V01 valid opening`() {
        assertEquals(
            TradeDraftResult.Valid(
                type = OPENING, securityId = 7, qtyE8 = 10_000_000_000, priceE8 = 1_000_000_000, feeMinor = 500,
                amounts = TradeAmounts(100_000, 100_500, 0), occurredAt = at("2026-12-10 10:00"), note = null,
            ),
            validate(base),
        )
    }

    @Test
    fun `WI-3-V02 blank fee equals zero fee`() {
        val a = validate(base.copy(fee = ""))
        assertEquals(a, validate(base.copy(fee = "0")))
        assertEquals(a, validate(base.copy(fee = "0.00")))
        assertEquals(0L, (a as TradeDraftResult.Valid).feeMinor)
        // The matrix says a blank BUY fee is an error today; FeeParser already treats blank as 0, so pin that unchanged behavior.
        assertEquals(0L, valid(TradeDraft(BUY, 7, "100", "10", "", day)).feeMinor)
    }

    @Test
    fun `WI-3-V03 price text is not parsed`() {
        for (p in listOf("abc", "-1")) {
            val v = valid(base.copy(price = p))
            assertEquals(1_000_000_000L, v.priceE8)
        }
    }

    @Test
    fun `WI-3-V04 quantity errors`() {
        assertEquals(input(InvestInputError.NotPositive), errorOf(base.copy(quantity = "0"), QUANTITY))
        assertEquals(input(InvestInputError.TooManyDecimals), errorOf(base.copy(quantity = "1.123456789"), QUANTITY))
        assertEquals(112_345_678L, valid(base.copy(quantity = "1.12345678", gross = "1000")).qtyE8)
        assertEquals(input(InvestInputError.Empty), errorOf(base.copy(quantity = ""), QUANTITY))
        assertEquals(input(InvestInputError.OverCap), errorOf(base.copy(quantity = "1000000000.00000001"), QUANTITY))
    }

    @Test
    fun `WI-3-V05 cost errors`() {
        assertEquals(input(InvestInputError.NotPositive), errorOf(base.copy(gross = "0"), GROSS))
        assertEquals(input(InvestInputError.Empty), errorOf(base.copy(gross = ""), GROSS))
        assertEquals(input(InvestInputError.Negative), errorOf(base.copy(gross = "-1"), GROSS))
        assertEquals(input(InvestInputError.TooManyDecimals), errorOf(base.copy(gross = "10.001"), GROSS))
        assertEquals(input(InvestInputError.OverCap), errorOf(base.copy(gross = "100000000000.01"), GROSS))
        assertEquals(TradeMath.GROSS_MAX, valid(base.copy(gross = "100000000000.00")).amounts.gross)
    }

    @Test
    fun `WI-3-V06 fee time and security errors`() {
        assertEquals(input(InvestInputError.Negative), errorOf(base.copy(fee = "-1"), FEE))
        assertEquals(TradeDraftError.FutureTime, errorOf(base.copy(occurredAt = NOW + 60_000), TIME))
        valid(base.copy(occurredAt = NOW))
        assertEquals(TradeDraftError.NoSecurity, errorOf(base.copy(securityId = null), SECURITY))
    }

    @Test
    fun `WI-3-V07 all errors at once`() {
        val e = errors(base.copy(securityId = null, quantity = "0", gross = "0", fee = "-1", occurredAt = NOW + 60_000))
        assertEquals(setOf(SECURITY, QUANTITY, GROSS, FEE, TIME), e.keys)
    }

    @Test
    fun `WI-3-V08 fee may exceed the cost`() {
        assertEquals(100L + 500L, valid(base.copy(gross = "1.00", fee = "5.00")).amounts.cost)
    }

    @Test
    fun `WI-3-V09 existing types ignore the gross text`() {
        val buy = TradeDraft(BUY, 3L, "5000", "4.080", "0.20", at("2026-12-11 09:30"))
        assertEquals(validate(buy), validate(buy.copy(gross = "9999")))
        assertEquals(2_040_020L, valid(buy).amounts.cost)
    }

    @Test
    fun `WI-3-V10 display price overflow is refused on the cost field`() {
        val tiny = base.copy(quantity = "0.00000001", fee = "0")
        val overflow = validate(tiny.copy(gross = "100000000000.00"))
        assertEquals(setOf(GROSS), (overflow as TradeDraftResult.Invalid).errors.keys)
        assertEquals(TradeDraftError.Amount(TradeAmountError.DisplayPriceOverflow), overflow.errors.getValue(GROSS).error)
        assertEquals(9_223_300_000_000_000_000L, valid(tiny.copy(gross = "922.33")).priceE8)
        val over2 = validate(tiny.copy(gross = "922.34")) as TradeDraftResult.Invalid
        assertEquals(TradeDraftError.Amount(TradeAmountError.DisplayPriceOverflow), over2.errors.getValue(GROSS).error)
        assertEquals(100_000_000_000_000_000L, valid(base.copy(quantity = "100", gross = "100000000000.00", fee = "0")).priceE8)
    }

    // ---- F14-7 WI-2: opening by unit price ----
    private val unit = TradeDraft(OPENING, 1L, "100", "30", "5", day, openingByUnitPrice = true)
    private fun grossOf(d: TradeDraft) = valid(d).amounts.gross

    @Test
    fun `WI2-01 unit price times quantity`() {
        assertEquals(
            TradeDraftResult.Valid(
                type = OPENING, securityId = 1, qtyE8 = 10_000_000_000, priceE8 = 3_000_000_000, feeMinor = 500,
                amounts = TradeAmounts(300_000, 300_500, 0), occurredAt = at("2026-12-10 10:00"), note = null,
            ),
            validate(unit),
        )
    }

    @Test
    fun `WI2-02 default flag is false and total mode ignores the price text`() {
        val d = TradeDraft(OPENING, 1L, "100", price = "abc", fee = "5", occurredAt = day, gross = "3000")
        assertEquals(false, d.openingByUnitPrice)
        assertEquals(TradeAmounts(300_000, 300_500, 0), valid(d).amounts)
    }

    @Test
    fun `WI2-03 unit mode ignores the total cost text`() {
        for (g in listOf("999999", "abc")) assertEquals(300_000L, grossOf(unit.copy(gross = g)))
    }

    @Test
    fun `WI2-04 sub-cent rounding half up and stored price is the display price`() {
        fun g(q: String, p: String) = grossOf(unit.copy(quantity = q, price = p, fee = "0"))
        assertEquals(2L, g("0.5", "0.03"))
        assertEquals(1L, g("0.49", "0.03"))
        assertEquals(10_000L, g("3", "33.333333"))
        assertEquals(9_000L, g("3", "30.001"))
        assertEquals(3_000_000_000L, valid(unit.copy(quantity = "3", price = "30.001", fee = "0")).priceE8)
    }

    @Test
    fun `WI2-05 gross under one cent reports on price`() {
        val r = validate(unit.copy(quantity = "0.001", price = "0.01", fee = "0")) as TradeDraftResult.Invalid
        assertEquals(setOf(PRICE), r.errors.keys)
        assertEquals(TradeDraftError.Amount(TradeAmountError.GrossTooSmall), r.errors.getValue(PRICE).error)
        assertEquals("成交额不到 0.01", r.errors.getValue(PRICE).message)
    }

    @Test
    fun `WI2-06 gross cap boundary on price`() {
        assertEquals(TradeMath.GROSS_MAX, grossOf(unit.copy(quantity = "100000", price = "1000000", fee = "0")))
        val r = validate(unit.copy(quantity = "100000", price = "1000000.00001", fee = "0")) as TradeDraftResult.Invalid
        assertEquals(setOf(PRICE), r.errors.keys)
        assertEquals(TradeDraftError.Amount(TradeAmountError.GrossOverCap), r.errors.getValue(PRICE).error)
    }

    @Test
    fun `WI2-07 price text errors only on price`() {
        val cases = listOf(
            Triple("", InvestInputError.Empty, "请填价格"),
            Triple("0", InvestInputError.NotPositive, "价格要大于 0"),
            Triple("-1", InvestInputError.Negative, "价格不能是负数"),
            Triple("1.123456789", InvestInputError.TooManyDecimals, "价格最多 8 位小数"),
            Triple("abc", InvestInputError.NotANumber, "价格要填数字"),
            Triple("100000001", InvestInputError.OverCap, "价格太大"),
        )
        for ((text, err, msg) in cases) {
            val e = errors(unit.copy(price = text))
            assertEquals("keys for '$text'", setOf(PRICE), e.keys)
            assertEquals(input(err), e.getValue(PRICE).error)
            assertEquals(msg, e.getValue(PRICE).message)
        }
    }

    @Test
    fun `WI2-08 every wrong field reported at once in unit mode`() {
        val e = errors(unit.copy(securityId = null, quantity = "", price = "-1", fee = "x", occurredAt = NOW + 60_000, gross = "garbage"))
        assertEquals(setOf(SECURITY, QUANTITY, PRICE, FEE, TIME), e.keys)
    }

    @Test
    fun `WI2-09 flag does nothing for other types`() {
        val buy = TradeDraft(BUY, 1L, "100", "30", "5", day)
        assertEquals(validate(buy), validate(buy.copy(openingByUnitPrice = true)))
        assertEquals(TradeAmounts(300_000, 300_500, 0), valid(buy.copy(openingByUnitPrice = true)).amounts)
        val div = valid(TradeDraft(TradeType.DIVIDEND, 1L, "100", "", "", day, openingByUnitPrice = true))
        assertEquals(TradeAmounts(0, 0, 0), div.amounts)
    }

    @Test
    fun `WI2-10 future time still rejected in unit mode`() {
        valid(unit.copy(occurredAt = NOW))
        assertEquals(TradeDraftError.FutureTime, errorOf(unit.copy(occurredAt = NOW + 1), TIME))
        assertEquals(setOf(TIME), errors(unit.copy(occurredAt = NOW + 1)).keys)
    }

    private fun bi(n: Long) = BigInteger.valueOf(n)
    private fun unitDraft(q: Long, p: Long, fee: Long) = unit.copy(
        quantity = QuantityParser.formatPlain(q), price = PriceParser.formatPlain(p), fee = FeeParser.formatPlain(fee),
    )

    @Test
    fun `WI2-11 unit mode converges to total mode with the rounded gross`() {
        val rnd = Random(20261218)
        var checked = 0
        repeat(600) { i ->
            val q = rnd.nextLong(1, 10_000_000_000_001L)
            val p = rnd.nextLong(1, 100_000_000_000_001L)
            val fee = rnd.nextLong(0, 1_000_001L)
            val feeText = if (i % 5 == 0 && fee == 0L) "" else FeeParser.formatPlain(fee)
            val ud = unitDraft(q, p, fee).copy(fee = feeText)
            val u = validate(ud) as? TradeDraftResult.Valid ?: return@repeat
            checked++
            val expected = bi(q).multiply(bi(p)).add(bi(50_000_000_000_000)).divide(bi(100_000_000_000_000))
            assertEquals(expected.toLong(), u.amounts.gross)
            assertEquals(u.amounts.gross + fee, u.amounts.cost)
            val t = validate(ud.copy(openingByUnitPrice = false, price = "", gross = FeeParser.formatPlain(u.amounts.gross)))
            assertEquals("q=$q p=$p fee=$fee", u, t)
        }
        assert(checked > 100) { "too few valid samples: $checked" }
    }

    @Test
    fun `WI2-12 rounding error bound and monotonic in price`() {
        val rnd = Random(20261219)
        var checked = 0
        repeat(600) {
            val q = rnd.nextLong(1, 10_000_000_000_001L)
            val p1 = rnd.nextLong(1, 100_000_000_000_001L)
            val p2 = p1 + rnd.nextLong(0, 100_000_000_000L)
            val g1 = (validate(unitDraft(q, p1, 0)) as? TradeDraftResult.Valid)?.amounts?.gross ?: return@repeat
            val g2 = (validate(unitDraft(q, p2, 0)) as? TradeDraftResult.Valid)?.amounts?.gross ?: return@repeat
            checked++
            val diff = bi(g1).multiply(bi(100_000_000_000_000)).subtract(bi(q).multiply(bi(p1))).abs()
            assert(diff <= bi(50_000_000_000_000)) { "q=$q p=$p1" }
            assert(g2 >= g1) { "q=$q p1=$p1 p2=$p2" }
        }
        assert(checked > 100)
    }

    @Test
    fun `WI2-13 reopening a stored opening in total mode returns the stored cost`() {
        val rnd = Random(20261220)
        val samples = mutableListOf(Triple(300_000_000L, 100_001L, 0L))
        repeat(400) {
            samples += Triple(rnd.nextLong(1, 10_000_000_000_001L), rnd.nextLong(1, TradeMath.GROSS_MAX + 1), rnd.nextLong(0, FeeParser.MAX_MINOR + 1))
        }
        var checked = 0
        for ((q, g, fee) in samples) {
            val d = TradeDraft(OPENING, 1L, QuantityParser.formatPlain(q), "", FeeParser.formatPlain(fee), day, gross = FeeParser.formatPlain(g))
            val v = validate(d) as? TradeDraftResult.Valid ?: continue
            checked++
            assertEquals(q, v.qtyE8)
            assertEquals(g, v.amounts.gross)
            assertEquals(fee, v.feeMinor)
        }
        assert(checked > 100)
        assertEquals(100_001L, valid(TradeDraft(OPENING, 1L, "3", "", "0", day, gross = "1000.01")).amounts.gross)
    }

    @Test
    fun `WI2-16 blank fee in unit mode is zero`() {
        for (f in listOf("", "   ")) {
            val v = valid(unit.copy(quantity = "100", price = "30", fee = f))
            assertEquals(0L, v.feeMinor)
            assertEquals(TradeAmounts(300_000, 300_000, 0), v.amounts)
        }
    }
}
