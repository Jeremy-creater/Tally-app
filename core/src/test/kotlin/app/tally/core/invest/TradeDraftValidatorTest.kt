package app.tally.core.invest

import app.tally.core.invest.InvestTradeGen.NOW
import app.tally.core.invest.InvestTradeGen.at
import app.tally.core.invest.TradeDraftField.FEE
import app.tally.core.invest.TradeDraftField.GROSS
import app.tally.core.invest.TradeDraftField.PRICE
import app.tally.core.invest.TradeDraftField.QUANTITY
import app.tally.core.invest.TradeDraftField.SECURITY
import app.tally.core.invest.TradeDraftField.TIME
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TradeDraftValidatorTest {
    private val t0930 = at("2026-12-11 09:30")
    private val base = TradeDraft(BUY, 3L, "5000", "4.080", "0.20", t0930)

    private fun validate(d: TradeDraft, now: Long = NOW): TradeDraftResult = TradeDraftValidator.validate(d, now)

    private fun errors(d: TradeDraft): Map<TradeDraftField, TradeDraftProblem> = when (val r = validate(d)) {
        is TradeDraftResult.Invalid -> r.errors
        is TradeDraftResult.Valid -> fail("expected Invalid for $d, got $r").let { emptyMap() }
    }

    private fun valid(r: TradeDraftResult): TradeDraftResult.Valid =
        r as? TradeDraftResult.Valid ?: throw AssertionError("expected Valid, got $r")

    private fun problem(d: TradeDraft, field: TradeDraftField): TradeDraftProblem =
        errors(d)[field] ?: throw AssertionError("expected an error on $field for $d, got ${errors(d)}")

    private fun input(e: InvestInputError) = TradeDraftError.Input(e)
    private fun amount(e: TradeAmountError) = TradeDraftError.Amount(e)
    private fun isChinese(s: String) = s.isNotBlank() && s.any { it in '一'..'鿿' }

    @Test
    fun `M7-7_09 valid drafts`() {
        assertEquals(
            TradeDraftResult.Valid(BUY, 3, 500_000_000_000, 408_000_000, 20, TradeAmounts(2_040_000, 2_040_020, 0), t0930),
            validate(base),
        )
        assertEquals(
            TradeDraftResult.Valid(DIVIDEND, 3, 10_000_000_000, 0, 0, TradeAmounts(0, 0, 0), t0930),
            validate(base.copy(type = DIVIDEND, quantity = "100", price = "", fee = "")),
        )
        // 0.015 × 91,200 = 1,368.00; − 1.20 = 1,366.80
        assertEquals(
            TradeDraftResult.Valid(SELL, 3, 1_500_000, 9_120_000_000_000, 120, TradeAmounts(136_800, 0, 136_680), t0930),
            validate(base.copy(type = SELL, quantity = "0.015", price = "91200", fee = "1.20")),
        )
    }

    private val table: List<Triple<String, TradeDraft, Pair<TradeDraftField, TradeDraftError>>> = listOf(
        Triple("no security", base.copy(securityId = null), SECURITY to TradeDraftError.NoSecurity),
        Triple("qty empty", base.copy(quantity = ""), QUANTITY to input(InvestInputError.Empty)),
        Triple("qty 0", base.copy(quantity = "0"), QUANTITY to input(InvestInputError.NotPositive)),
        Triple("qty 9 decimals", base.copy(quantity = "0.000000001"), QUANTITY to input(InvestInputError.TooManyDecimals)),
        Triple("qty over cap", base.copy(quantity = "999999999999"), QUANTITY to input(InvestInputError.OverCap)),
        Triple("qty not a number", base.copy(quantity = "abc"), QUANTITY to input(InvestInputError.NotANumber)),
        Triple("BUY price empty", base.copy(price = ""), PRICE to input(InvestInputError.Empty)),
        Triple("price 0", base.copy(price = "0"), PRICE to input(InvestInputError.NotPositive)),
        Triple("price 9 decimals", base.copy(price = "0.000000001"), PRICE to input(InvestInputError.TooManyDecimals)),
        Triple("price over cap", base.copy(price = "100000000.000001"), PRICE to input(InvestInputError.OverCap)),
        Triple("price not a number", base.copy(price = "x"), PRICE to input(InvestInputError.NotANumber)),
        Triple("fee -1", base.copy(fee = "-1"), FEE to input(InvestInputError.Negative)),
        Triple("fee 3 decimals", base.copy(fee = "0.001"), FEE to input(InvestInputError.TooManyDecimals)),
        Triple("fee over cap", base.copy(fee = "100000000000.01"), FEE to input(InvestInputError.OverCap)),
        Triple("fee not a number", base.copy(fee = "x"), FEE to input(InvestInputError.NotANumber)),
        Triple("time now + 1 min", base.copy(occurredAt = NOW + 60_000), TIME to TradeDraftError.FutureTime),
        Triple("gross too small", base.copy(quantity = "1", price = "0.004999"), GROSS to amount(TradeAmountError.GrossTooSmall)),
        Triple("gross over cap", base.copy(quantity = "10000", price = "10000000.000001"), GROSS to amount(TradeAmountError.GrossOverCap)),
        Triple(
            "SELL fee over gross",
            base.copy(type = SELL, quantity = "1", price = "0.01", fee = "0.02"),
            FEE to amount(TradeAmountError.FeeExceedsGross),
        ),
    )

    @Test
    fun `M7-7_10 one error per field, typed, with a Chinese message`() {
        for ((label, draft, expected) in table) {
            val (field, error) = expected
            val errs = runCatching { errors(draft) }.getOrElse { fail("$label threw $it"); return }
            assertEquals(label, setOf(field), errs.keys)
            val got = errs[field] ?: throw AssertionError("$label: no error on $field")
            assertEquals(label, error, got.error)
            assertTrue("$label message '${got.message}'", isChinese(got.message))
        }
    }

    @Test
    fun `M7-7_10 messages within one field are pairwise distinct and stable`() {
        val byField = mutableMapOf<TradeDraftField, MutableMap<TradeDraftError, String>>()
        for ((label, draft, expected) in table) {
            val problem = problem(draft, expected.first)
            val seen = byField.getOrPut(expected.first) { mutableMapOf() }
            val previous = seen.put(problem.error, problem.message)
            if (previous != null) assertEquals(label, previous, problem.message)
        }
        for ((field, messages) in byField) {
            assertEquals("$field messages $messages", messages.size, messages.values.toSet().size)
        }
        // The proposed literals from the matrix.
        assertEquals("请填数量", problem(base.copy(quantity = ""), QUANTITY).message)
        assertEquals("数量要大于 0", problem(base.copy(quantity = "0"), QUANTITY).message)
        assertEquals("数量最多 8 位小数", problem(base.copy(quantity = "0.000000001"), QUANTITY).message)
        assertEquals("数量太大", problem(base.copy(quantity = "999999999999"), QUANTITY).message)
        assertEquals("时间不能晚于现在", problem(base.copy(occurredAt = NOW + 60_000), TIME).message)
    }

    @Test
    fun `M7-7_10 a dividend ignores its price`() {
        val r = validate(base.copy(type = DIVIDEND, quantity = "100", price = "abc", fee = ""))
        assertEquals(TradeDraftResult.Valid(DIVIDEND, 3, 10_000_000_000, 0, 0, TradeAmounts(0, 0, 0), t0930), r)
    }

    @Test
    fun `M7-7_10 every wrong field is reported`() {
        val all = errors(TradeDraft(BUY, null, "", "x", "-1", NOW + 60_000))
        assertEquals(
            mapOf(
                SECURITY to TradeDraftError.NoSecurity,
                QUANTITY to input(InvestInputError.Empty),
                PRICE to input(InvestInputError.NotANumber),
                FEE to input(InvestInputError.Negative),
                TIME to TradeDraftError.FutureTime,
            ),
            all.mapValues { it.value.error },
        )
        // Gross is checked when quantity and price parse, even if other fields are wrong.
        val grossAndOthers = errors(TradeDraft(SELL, null, "1", "0.004999", "abc", NOW + 1))
        assertEquals(
            mapOf(
                SECURITY to TradeDraftError.NoSecurity,
                GROSS to amount(TradeAmountError.GrossTooSmall),
                FEE to input(InvestInputError.NotANumber),
                TIME to TradeDraftError.FutureTime,
            ),
            grossAndOthers.mapValues { it.value.error },
        )
        // No gross-level error unless both quantity and price parse.
        assertEquals(setOf(QUANTITY), errors(base.copy(quantity = "", price = "0.000001")).keys)
        assertEquals(setOf(PRICE), errors(base.copy(quantity = "1", price = "")).keys)
    }

    @Test
    fun `M7-7_11 nothing throws for any field text`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 2000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val d = randomDraft(rnd, numericBias = false)
            val r = runCatching { TradeDraftValidator.validate(d, NOW) }
            assertNull("threw for $d", r.exceptionOrNull())
            assertTrue(r.getOrNull() is TradeDraftResult.Valid || r.getOrNull() is TradeDraftResult.Invalid)
        }
    }

    @Test
    fun `M7-7_12 Valid iff every component parses and TradeMath accepts`(): Unit = runBlocking {
        var valid = 0
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val d = randomDraft(Random(seed), numericBias = true)
            val r = TradeDraftValidator.validate(d, NOW)
            val ctx = "$d → $r"

            val q = QuantityParser.parse(d.quantity)
            val p = if (d.type == DIVIDEND) null else PriceParser.parse(d.price)
            val f = FeeParser.parse(d.fee)
            val qv = (q as? MoneyResult.Ok)?.value
            val pv = if (d.type == DIVIDEND) 0L else (p as? MoneyResult.Ok)?.value
            val fv = (f as? MoneyResult.Ok)?.value
            val gross = if (d.type != DIVIDEND && qv != null && pv != null) TradeMath.gross(qv, pv) else null
            val amounts = if (qv != null && pv != null && fv != null) TradeMath.amounts(d.type, qv, pv, fv) else null

            val expectValid = qv != null && pv != null && fv != null && d.occurredAt <= NOW && d.securityId != null &&
                amounts is TradeAmountsResult.Ok
            if (expectValid) {
                valid++
                val ok = (amounts as TradeAmountsResult.Ok).amounts
                val minute = d.occurredAt - Math.floorMod(d.occurredAt, 60_000L)
                val fee = if (d.type == DIVIDEND) 0L else fv!!
                assertEquals(ctx, TradeDraftResult.Valid(d.type, d.securityId!!, qv!!, pv!!, fee, ok, minute), r)
            } else {
                assertTrue(ctx, r is TradeDraftResult.Invalid)
                val keys = (r as TradeDraftResult.Invalid).errors.keys
                val expectedKeys = buildSet {
                    if (d.securityId == null) add(SECURITY)
                    if (qv == null) add(QUANTITY)
                    if (p is MoneyResult.Err) add(PRICE)
                    if (fv == null) add(FEE)
                    if (d.occurredAt > NOW) add(TIME)
                    if (gross is MoneyResult.Err) add(GROSS)
                    if (amounts is TradeAmountsResult.Err && amounts.error == TradeAmountError.FeeExceedsGross) add(FEE)
                }
                assertEquals(ctx, expectedKeys, keys)
                assertTrue(ctx, keys.isNotEmpty())
            }
        }
        assertTrue("generator reached only $valid valid drafts", valid >= 100)
    }

    @Test
    fun `M7-7_13 the stored time is truncated to the minute`() {
        val t = at("2026-12-11 09:30") + 45_123
        val r = validate(base.copy(occurredAt = t))
        assertEquals(t0930, valid(r).occurredAt)
        // now itself is allowed; one millisecond later is not.
        assertEquals(NOW, valid(validate(base.copy(occurredAt = NOW))).occurredAt)
        assertEquals(setOf(TIME), errors(base.copy(occurredAt = NOW + 1)).keys)
        // A time before 1970 still truncates down to its minute.
        assertEquals(-60_000L, valid(validate(base.copy(occurredAt = -1))).occurredAt)
    }

    // ---- generator (M7-1.14 alphabet, biased toward numeric text for M7-7.12) ----

    private val alphabet = "0123456789.-０９．  　,e"

    private fun junk(rnd: Random): String = buildString { repeat(rnd.nextInt(0, 25)) { append(alphabet[rnd.nextInt(alphabet.length)]) } }

    private fun digits(rnd: Random, n: Int): String = buildString { repeat(n) { append('0' + rnd.nextInt(10)) } }

    private fun numeric(rnd: Random, maxInt: Int, maxFrac: Int): String {
        val intPart = digits(rnd, rnd.nextInt(0, maxInt + 1)).ifEmpty { "0" }
        val frac = rnd.nextInt(0, maxFrac + 1)
        val sign = if (rnd.nextInt(20) == 0) "-" else ""
        return sign + intPart + (if (frac > 0) "." + digits(rnd, frac) else "")
    }

    private fun field(rnd: Random, numericBias: Boolean, maxInt: Int, maxFrac: Int): String = when {
        rnd.nextInt(30) == 0 -> ""
        numericBias && rnd.nextInt(10) != 0 -> numeric(rnd, maxInt, maxFrac)
        else -> junk(rnd)
    }

    private fun randomDraft(rnd: Random, numericBias: Boolean): TradeDraft {
        val type = TradeType.entries[rnd.nextInt(3)]
        val sec = if (rnd.nextInt(15) == 0) null else rnd.nextLong(1, 50)
        val time = when (rnd.nextInt(10)) {
            0 -> NOW
            1 -> NOW + 1
            else -> NOW + rnd.nextLong(-2 * 86_400_000L, 2 * 86_400_000L + 1)
        }
        return TradeDraft(
            type,
            sec,
            field(rnd, numericBias, maxInt = 5, maxFrac = 9),
            field(rnd, numericBias, maxInt = 6, maxFrac = 7),
            field(rnd, numericBias, maxInt = 3, maxFrac = 3),
            // Bias time toward the past so enough drafts are valid.
            if (numericBias && rnd.nextInt(4) != 0) NOW - rnd.nextLong(0, 2 * 86_400_000L + 1) else time,
        )
    }
}
