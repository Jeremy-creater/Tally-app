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
import app.tally.core.invest.TradeType.SELL
import app.tally.core.money.MoneyResult
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.checkAll
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** F20-23：组合设了默认手续费 0.20、默认时间 10:10 时的识别结果。全部假数据。 */
class EtfDefaultsTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(text: String) = LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-20 18:00")
    private val e8 = 100_000_000L

    private val etf = SecurityPick.Existing(10)
    private val stock = SecurityPick.Existing(20)
    private val library = ScanLibrary(
        listOf(PortfolioRef(1, CNY), PortfolioRef(2, CNY), PortfolioRef(3, USDT)),
        listOf(
            ScanSecurity(10, 1, "示例ETF", "159000"),
            ScanSecurity(20, 2, "示例股票", "600001"),
            ScanSecurity(21, 1, "示例指数基金", "513100"),
            ScanSecurity(22, 1, "示例etf联接", null),
            ScanSecurity(30, 3, "示例ETF币", null),
        ),
        defaults = mapOf(1L to ScanDefaults(20, LocalTime.of(10, 10))),
    )

    private fun row(
        security: SecurityPick = etf,
        type: TradeType? = BUY,
        fee: String? = null,
        time: String? = null,
        date: String = "2026-04-07",
        currency: InvestCurrency = CNY,
    ) = ReviewDraft(
        "示例标的", null, currency, security, type, "300", "2.500", fee,
        LocalDate.parse(date), time?.let(LocalTime::parse), 75_000,
    )

    private fun review(draft: ReviewDraft, lib: ScanLibrary = library, at: Long = now) =
        ReviewRules.review(listOf(draft), lib, at, zone).single()

    private fun feeMinor(text: String) = (FeeParser.parse(text) as MoneyResult.Ok).value

    @Test
    fun `E1 an ETF buy without fee or time gets 0_20 and ten past ten`() {
        val r = review(row())
        assertEquals("0.20", r.fee)
        assertEquals(75_020L, r.totalMinor)
        assertEquals(at("2026-04-07 10:10"), r.occurredAt)
        assertEquals(true, r.timeAssumed)
    }

    @Test
    fun `E2 an ETF sell without fee takes 0_20 off`() {
        assertEquals(74_980L, review(row(type = SELL)).totalMinor)
    }

    @Test
    fun `E2b the default is there before the side is picked`() {
        assertEquals("0.20", review(row(type = null)).fee)
    }

    @Test
    fun `E3 a fee on the image wins, zero included`() {
        val got = listOf("0.00", "5.00").map { review(row(fee = it)) }
        assertEquals(listOf("0.00", "5.00"), got.map { it.fee })
        assertEquals(listOf(75_000L, 75_500L), got.map { it.totalMinor })
    }

    @Test
    fun `E4 a cleared fee stays empty and a typed one is used`() {
        val cleared = review(row(fee = ""))
        assertEquals(listOf("", "", 75_000L), listOf(cleared.fee, cleared.batch?.fee, cleared.totalMinor))
        val typed = review(row(fee = "1.5"))
        assertEquals(listOf("1.5", 75_150L), listOf(typed.fee, typed.totalMinor))
    }

    @Test
    fun `E5 a dividend has no fee and can be saved, buy again gets the default back`() {
        val draft = row()
        val dividend = review(draft.copy(type = DIVIDEND))
        assertEquals(listOf("", "", true), listOf(dividend.fee, dividend.batch?.fee, dividend.saveable))
        assertEquals("0.20", review(draft.copy(type = DIVIDEND).copy(type = BUY)).fee)
    }

    @Test
    fun `E6 a non ETF stock and a USDT coin get no default fee and noon`() {
        for (draft in listOf(row(security = stock), row(security = SecurityPick.Existing(30), currency = USDT))) {
            val r = review(draft)
            assertEquals("", r.fee)
            assertEquals(75_000L, r.totalMinor)
            assertEquals(at("2026-04-07 12:00"), r.occurredAt)
        }
    }

    @Test
    fun `E8 untouched defaults follow the security, typed values do not`() {
        fun seen(d: ReviewDraft) = review(d).let { it.fee to it.occurredAt }
        val untouched = row()
        assertEquals("" to at("2026-04-07 12:00"), seen(untouched.copy(security = stock)))
        assertEquals("0.20" to at("2026-04-07 10:10"), seen(untouched.copy(security = stock).copy(security = etf)))
        val typed = row(fee = "3", time = "14:00")
        for (pick in listOf(etf, stock)) assertEquals("3" to at("2026-04-07 14:00"), seen(typed.copy(security = pick)))
    }

    @Test
    fun `E9 a time on the image is used for an ETF`() {
        val r = review(row(time = "14:05"))
        assertEquals(listOf(at("2026-04-07 14:05"), false, "0.20"), listOf(r.occurredAt, r.timeAssumed, r.fee))
    }

    @Test
    fun `E10 today before ten past ten takes the current minute`() {
        fun time(clock: String) = review(row(date = "2026-12-20"), at = at("2026-12-20 $clock")).occurredAt
        assertEquals(
            listOf("09:00", "10:09", "10:10", "10:10").map { at("2026-12-20 $it") },
            listOf("09:00:30", "10:09", "10:10", "10:30").map(::time),
        )
    }

    private fun dup(d: ReviewDraft, stored: String, security: Long): Boolean {
        val trade = Trade(1, security, BUY, at("2026-04-07 $stored"), 300 * e8, 250_000_000, 0)
        return ReviewFlag.POSSIBLE_DUPLICATE in review(d, library.copy(trades = listOf(trade))).flags
    }

    @Test
    fun `E11 a stored ten past ten counts as date only for an ETF`() {
        val stored = listOf("10:10", "12:00", "14:00")
        assertEquals(listOf(true, true, true), stored.map { dup(row(), it, 10) })
        assertEquals(listOf(true, true, false), stored.map { dup(row(time = "09:31"), it, 10) })
        assertEquals(listOf(false, true, false), stored.map { dup(row(security = stock, time = "09:31"), it, 20) })
    }

    @Test
    fun `E12 the second of two identical dateless-time ETF rows is flagged`() {
        val got = ReviewRules.review(listOf(row(), row()), library, now, zone)
        assertEquals(listOf(false, true), got.map { ReviewFlag.POSSIBLE_DUPLICATE in it.flags })
    }

    @Test
    fun `E13 what is saved is what the row shows`(): Unit = runBlocking {
        checkAll(
            300,
            Arb.element(BUY, SELL, DIVIDEND),
            Arb.element(null, "", "0.00", "1.5"),
            Arb.element(null, "09:31", "14:00"),
            Arb.element(etf, stock),
        ) { type, fee, time, security ->
            val r = review(row(security, type, fee, time))
            val batch = r.batch!!
            assertEquals(r.fee, batch.fee)
            assertEquals(r.occurredAt, batch.occurredAt)
            if (type != DIVIDEND) {
                val cost = feeMinor(batch.fee)
                assertEquals(if (type == SELL) 75_000 - cost else 75_000 + cost, r.totalMinor)
            }
        }
    }

    @Test
    fun `R1 only a defaulted fee is marked as default`() {
        val got = listOf(row(), row(fee = "5.00"), row(fee = ""), row(security = stock), row(type = DIVIDEND))
            .map { review(it).feeDefaulted }
        assertEquals(listOf(true, false, false, false, false), got)
    }

    @Test
    fun `R2 a dividend ignores the kept fee and buying again brings it back`() {
        val draft = row(fee = "5.00")
        val asDividend = review(draft.copy(type = DIVIDEND))
        assertEquals("", asDividend.fee)
        assertEquals("", asDividend.batch!!.fee)
        assertEquals("5.00", review(draft.copy(type = DIVIDEND).copy(type = BUY)).fee)
    }

    /** 金额 ÷ 数量 = 0.0100004950…：以前一次舍到 6 位记成 0.010000，现在先舍到 8 位得 0.01000050。 */
    @Test
    fun `R3 a computed price still finds the record saved with six decimals`() {
        val qty = 9_999_505L * e8 / 100
        val computed = row(security = stock).copy(quantity = "99995.05", price = null, shownAmountMinor = 100_000)
        val old = Trade(1, 20, BUY, at("2026-04-07 12:00"), qty, 1_000_000, 0, 0)
        val r = review(computed, library.copy(trades = listOf(old)))
        assertEquals("0.0100005", r.price)
        assertEquals(true, ReviewFlag.POSSIBLE_DUPLICATE in r.flags)
    }
}
