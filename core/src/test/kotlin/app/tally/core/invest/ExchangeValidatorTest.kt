package app.tally.core.invest

import app.tally.core.invest.ExchangeField.CHANNEL
import app.tally.core.invest.ExchangeField.CURRENCY
import app.tally.core.invest.ExchangeField.FROM_AMOUNT
import app.tally.core.invest.ExchangeField.RATE
import app.tally.core.invest.ExchangeField.TIME
import app.tally.core.invest.ExchangeField.TO_AMOUNT
import app.tally.core.invest.ExchangeTestData.X4
import app.tally.core.invest.ExchangeTestData.amountArb
import app.tally.core.invest.ExchangeTestData.cents
import app.tally.core.invest.ExchangeTestData.oracleRate
import app.tally.core.invest.ExchangeTestData.quoteBaseE8
import app.tally.core.invest.ExchangeTestData.text
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDC
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestTradeGen.NOW
import app.tally.core.invest.InvestTradeGen.at
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.math.BigInteger
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** M8 WI-1：兑换草稿校验、汇率推导和显示（D1–D5）。 */
class ExchangeValidatorTest {

    private val t0930 = at("2026-12-11 09:30")
    private val base = ExchangeDraft(CNY, USDT, "10000", "1389.47", t0930)

    private fun validate(d: ExchangeDraft, now: Long = NOW): ExchangeResult = ExchangeValidator.validate(d, now)

    private fun valid(d: ExchangeDraft, now: Long = NOW): Exchange {
        val r = validate(d, now)
        return (r as? ExchangeResult.Valid)?.exchange ?: throw AssertionError("expected Valid for $d, got $r")
    }

    private fun errors(d: ExchangeDraft, now: Long = NOW): Map<ExchangeField, ExchangeError> {
        val r = validate(d, now)
        return (r as? ExchangeResult.Invalid)?.errors ?: throw AssertionError("expected Invalid for $d, got $r")
    }

    private fun input(e: InvestInputError) = ExchangeError.Input(e)

    @Test
    fun `M8-1_01 the four fake records give their pairs, rates and texts`() {
        val expected = listOf(
            listOf(CurrencyPair(USDT, CNY), 7_196_989L, "7.197", "7.196989"),
            listOf(CurrencyPair(USDT, CNY), 7_179_988L, "7.180", "7.179988"),
            listOf(CurrencyPair(USDT, CNY), 7_225_000L, "7.225", "7.225000"),
            listOf(CurrencyPair(USD, USDT), 998_600L, "0.9986", "0.998600"),
        )
        assertEquals(
            expected,
            X4.map {
                val rate = ExchangeRate.of(it)
                listOf(CurrencyPair.of(it.from, it.to), rate, ExchangeRate.display(rate), ExchangeRate.full(rate))
            },
        )
    }

    @Test
    fun `M8-1_02 entering the same two amounts the other way round keeps pair and rate`() {
        val forward = valid(base)
        val back = valid(ExchangeDraft(USDT, CNY, "1389.47", "10000", t0930))
        assertEquals(7_196_989L, ExchangeRate.of(forward))
        assertEquals(7_196_989L, ExchangeRate.of(back))
        assertEquals(CurrencyPair(USDT, CNY), CurrencyPair.of(back.from, back.to))
        assertEquals(CurrencyPair.of(forward.from, forward.to), CurrencyPair.of(back.from, back.to))
    }

    @Test
    fun `M8-1_03 the quote currency of all ten pairs, in either argument order`() {
        // (higher priority = quote, base): CNY > HKD > USDC > USDT > USD
        val table = listOf(
            CNY to HKD, CNY to USDC, CNY to USDT, CNY to USD,
            HKD to USDC, HKD to USDT, HKD to USD,
            USDC to USDT, USDC to USD,
            USDT to USD,
        )
        assertEquals(10, table.map { setOf(it.first, it.second) }.toSet().size)
        for ((quote, baseCurrency) in table) {
            val want = CurrencyPair(base = baseCurrency, quote = quote)
            assertEquals(want, CurrencyPair.of(quote, baseCurrency))
            assertEquals(want, CurrencyPair.of(baseCurrency, quote))
        }
    }

    @Test
    fun `M8-1_04 a valid draft becomes minor units, a whole minute and trimmed texts`() {
        val d = ExchangeDraft(CNY, USDT, "10000", "1389.47", at("2026-12-11 10:00") + 45_000, " 银行 ", " 备注 ")
        assertEquals(
            Exchange(0, at("2026-12-11 10:00"), CNY, 1_000_000, USDT, 138_947_000_000, "银行", "备注", fromExternal = false, toExternal = false),
            valid(d, at("2026-12-11 10:01")),
        )
    }

    @Test
    fun `M8-1_05 amounts go from the smallest step to the cap, each side on its own`() {
        val max = "1000000000.00"
        val atCap = valid(base.copy(fromAmount = max, toAmount = max))
        assertEquals(100_000_000_000L to 100_000_000_000_000_000L, atCap.fromMinor to atCap.toE8)
        val over = "1000000000.01"
        assertEquals(mapOf(FROM_AMOUNT to input(InvestInputError.OverCap)), errors(base.copy(fromAmount = over, toAmount = max)))
        assertEquals(mapOf(TO_AMOUNT to input(InvestInputError.OverCap)), errors(base.copy(fromAmount = max, toAmount = over)))
        assertEquals(1L, valid(base.copy(fromAmount = "0.01", toAmount = "1")).fromMinor)
        assertEquals(1_000_000L, valid(base.copy(fromAmount = "1", toAmount = "0.01")).toE8)
    }

    @Test
    fun `the amount received keeps up to 8 decimals exactly, the amount paid still only 2`() {
        val e = valid(base.copy(fromAmount = "7230.5", toAmount = "1003.12345678"))
        assertEquals(723_050L to 100_312_345_678L, e.fromMinor to e.toE8)
        assertEquals(1L, valid(base.copy(fromAmount = "100", toAmount = "0.00000001")).toE8)
        assertEquals(mapOf(TO_AMOUNT to input(InvestInputError.TooManyDecimals)), errors(base.copy(toAmount = "1.123456789")))
        assertEquals(mapOf(FROM_AMOUNT to input(InvestInputError.TooManyDecimals)), errors(base.copy(fromAmount = "1.001")))
        // 独立算法：BigDecimal 直接除再取 6 位
        val want = java.math.BigDecimal("7230.50").divide(java.math.BigDecimal("1003.12345678"), 6, java.math.RoundingMode.HALF_UP).unscaledValue().toLong()
        assertEquals(want, ExchangeRate.of(e))
        assertEquals("1003.12345678", ExchangeRate.plainTo(e.toE8))
        assertEquals("1003.10", ExchangeRate.plainTo(100_310_000_000L))
    }

    @Test
    fun `M8-1_06 each bad amount is returned as a typed error on its own side`() {
        val cases = mapOf(
            "" to InvestInputError.Empty,
            "0" to InvestInputError.NotPositive,
            "-5" to InvestInputError.NotPositive,
            "abc" to InvestInputError.NotANumber,
        )
        for ((amount, error) in cases) {
            assertEquals(amount, mapOf(FROM_AMOUNT to input(error)), errors(base.copy(fromAmount = amount)))
            assertEquals(amount, mapOf(TO_AMOUNT to input(error)), errors(base.copy(toAmount = amount)))
        }
        // 小数位数两边不一样：换出最多 2 位，换入最多 8 位
        assertEquals(mapOf(FROM_AMOUNT to input(InvestInputError.TooManyDecimals)), errors(base.copy(fromAmount = "1.001")))
        assertEquals(mapOf(TO_AMOUNT to input(InvestInputError.TooManyDecimals)), errors(base.copy(toAmount = "1.123456789")))
    }

    @Test
    fun `M8-1_07 currency errors, and two bad fields are both reported`() {
        assertEquals(mapOf(CURRENCY to ExchangeError.SameCurrency), errors(base.copy(to = CNY)))
        assertEquals(mapOf(CURRENCY to ExchangeError.NoCurrency), errors(base.copy(from = null)))
        assertEquals(mapOf(CURRENCY to ExchangeError.NoCurrency), errors(base.copy(to = null)))
        assertEquals(mapOf(CURRENCY to ExchangeError.NoCurrency), errors(base.copy(from = null, to = null)))
        assertEquals(
            mapOf(FROM_AMOUNT to input(InvestInputError.Empty), TO_AMOUNT to input(InvestInputError.NotPositive)),
            errors(base.copy(fromAmount = "", toAmount = "0")),
        )
    }

    @Test
    fun `M8-1_08 the time may be now but not later`() {
        assertEquals(at("2026-12-11 10:00"), valid(base.copy(occurredAt = NOW)).occurredAt)
        assertEquals(mapOf(TIME to ExchangeError.FutureTime), errors(base.copy(occurredAt = NOW + 1)))
        assertEquals(at("2026-12-10 10:00"), valid(base.copy(occurredAt = at("2026-12-10 10:00"))).occurredAt)
    }

    @Test
    fun `M8-1_09 the channel holds twenty code points`() {
        val twenty = "银".repeat(19) + "💰"
        assertEquals(twenty, valid(base.copy(channel = twenty)).channel)
        assertEquals(mapOf(CHANNEL to ExchangeError.ChannelTooLong), errors(base.copy(channel = twenty + "行")))
        assertEquals("", valid(base.copy(channel = "  　 ")).channel)
    }

    @Test
    fun `M8-1_10 a rate that rounds to zero is refused and a half rounds up`() {
        val d = ExchangeDraft(CNY, USD, "0.01", "20000.00", t0930)
        // CNY is the quote: 0.01 / 20,000.00 = 0.0000005 → 1e-6
        assertEquals(1L, ExchangeRate.of(valid(d)))
        assertEquals(mapOf(RATE to ExchangeError.RateOutOfRange), errors(d.copy(toAmount = "20000.01")))
    }

    @Test
    fun `M8-1_11 a rate too large for a whole number is refused, not wrapped`() {
        // 换出最少 0.01、换入最多 10 亿：汇率最大 1e17（× 1e6 之前的 10 亿 ÷ 0.01），放得进整数
        val d = ExchangeDraft(USD, CNY, "0.01", "1000000000", t0930)
        assertEquals(100_000_000_000_000_000L, ExchangeRate.of(valid(d)))
        assertEquals(50_000_000_000_000_000L, ExchangeRate.of(valid(d.copy(fromAmount = "0.02"))))
        // 汇率算出来是 0 的不让存
        assertEquals(mapOf(RATE to ExchangeError.RateOutOfRange), errors(ExchangeDraft(CNY, USD, "0.01", "1000000000", t0930)))
    }

    @Test
    fun `M8-1_12 three decimals from 2 up, four below, six in full`() {
        assertEquals("2.000", ExchangeRate.display(2_000_000))
        assertEquals("2.0000", ExchangeRate.display(1_999_999))
        assertEquals("1.9999", ExchangeRate.display(1_999_949))
        assertEquals("7.197", ExchangeRate.display(7_196_500))
        assertEquals("0.0000", ExchangeRate.display(1))
        assertEquals("0.000001", ExchangeRate.full(1))
        assertEquals("9223372036854.775807", ExchangeRate.full(Long.MAX_VALUE))
        assertEquals("9223372036854.776", ExchangeRate.display(Long.MAX_VALUE))
    }

    @Test
    fun `M8-1_13 the rate is within half a millionth and the direction does not matter`(): Unit = runBlocking {
        val currencies = Arb.element(InvestCurrency.entries)
        checkAll(PropTestConfig(iterations = 2000), currencies, currencies, amountArb, amountArb) { a, b, x, y ->
            if (a == b) return@checkAll
            val forward = ExchangeDraft(a, b, text(x), text(y), t0930)
            val back = ExchangeDraft(b, a, text(y), text(x), t0930)
            val (quote, baseMinor) = quoteBaseE8(a, x, b, cents(y))
            val want = oracleRate(quote, baseMinor)
            if (want.signum() == 0 || want > BigInteger.valueOf(Long.MAX_VALUE)) {
                assertEquals(mapOf(RATE to ExchangeError.RateOutOfRange), errors(forward))
                assertEquals(mapOf(RATE to ExchangeError.RateOutOfRange), errors(back))
            } else {
                val f = valid(forward)
                val r = valid(back)
                val rate = ExchangeRate.of(f)
                assertEquals(want.toLong(), rate)
                // |rate × base − quote × 1e6| ≤ base / 2
                val diff = BigInteger.valueOf(rate) * BigInteger.valueOf(baseMinor) -
                    BigInteger.valueOf(quote) * BigInteger.valueOf(1_000_000)
                assertTrue(diff.abs().shiftLeft(1) <= BigInteger.valueOf(baseMinor))
                assertEquals(rate, ExchangeRate.of(r))
                assertEquals(CurrencyPair.of(f.from, f.to), CurrencyPair.of(r.from, r.to))
            }
        }
    }

    @Test
    fun `M8-1_14 a record's rate depends only on its own two currencies and amounts`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 500), Arb.long()) { seed ->
            val rnd = Random(seed)
            val e = ExchangeTestData.record(rnd, 1)
            val changed = e.copy(id = rnd.nextLong(), occurredAt = rnd.nextLong(), channel = "c$seed", note = "n$seed")
            val (quote, baseMinor) = quoteBaseE8(e.from, e.fromMinor, e.to, e.toE8)
            val want = oracleRate(quote, baseMinor).toLong()
            assertNotEquals("seed $seed", 0L, want)
            assertEquals("seed $seed", want, ExchangeRate.of(e))
            assertEquals("seed $seed", want, ExchangeRate.of(changed))
        }
    }

    @Test
    fun `M8-1_15 validation never throws and what it accepts is within the rules`(): Unit = runBlocking {
        val currency = Arb.element(InvestCurrency.entries).orNull(0.2)
        val amount = Arb.element("", "0", "0.01", "1", "-1", "1.234", "１２．５", "100000000000.00", "99999999999999999999", "1e5", ".")
        var accepted = 0
        checkAll(PropTestConfig(iterations = 2000, seed = 815L), currency, currency, amount, Arb.string(0, 30), Arb.long()) { a, b, x, s, time ->
            val drafts = listOf(
                ExchangeDraft(a, b, x, s, time, s, s),
                ExchangeDraft(a, b, s, x, time, x, x),
                ExchangeDraft(a, b, x, x, t0930, s.take(10), s),
            )
            for (d in drafts) {
                when (val r = validate(d)) {
                    is ExchangeResult.Valid -> {
                        accepted++
                        val e = r.exchange
                        assertTrue(e.from != e.to)
                        assertTrue(e.fromMinor in 1..ExchangeRate.FROM_MAX_MINOR)
                        assertTrue(e.toE8 in 1..ExchangeRate.TO_MAX_E8)
                        assertTrue(ExchangeRate.of(e) >= 1)
                    }
                    is ExchangeResult.Invalid -> assertTrue("no reason given for $d", r.errors.isNotEmpty())
                }
            }
        }
        assertTrue("the generator never produced a valid draft", accepted > 0)
    }

    @Test
    fun `M8-1 the five currencies of D1 are the ones on offer`() {
        assertEquals(setOf(CNY, USD, USDT, USDC, HKD), InvestCurrency.entries.toSet())
    }
}
