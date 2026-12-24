package app.tally.core.recurring

import app.tally.core.entry.EntryError
import app.tally.core.entry.EntryResult
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.core.money.RateTable
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** M27-01/02/03 的纯逻辑部分：一个到期日变成一笔什么账。 */
class RecurringEntryFactoryTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val usd = RecurringTemplate(EntryType.EXPENSE, 5, Currency.USD, 1050, "订阅")

    private fun noon(day: String, zone: ZoneId) = LocalDateTime.parse("${day}T12:00").atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `entry is dated noon of the due day and converted at the given rate`() {
        for (zone in listOf(shanghai, ZoneId.of("America/Los_Angeles"))) {
            assertEquals(
                EntryResult.Ok(ValidEntry(EntryType.EXPENSE, 7480, Currency.USD, 1050, 7_123_400, 5, noon("2026-09-15", zone), "订阅", emptySet())),
                RecurringEntryFactory.create(usd, d("2026-09-15"), RateTable(usd = 7_123_400), zone),
            )
        }
    }

    @Test
    fun `CNY needs no rate setting and USDT without its own rate follows USD`() {
        val cny = usd.copy(currency = Currency.CNY, type = EntryType.INCOME)
        assertEquals(
            EntryResult.Ok(ValidEntry(EntryType.INCOME, 1050, Currency.CNY, 1050, 1_000_000, 5, noon("2026-09-15", shanghai), "订阅", emptySet())),
            RecurringEntryFactory.create(cny, d("2026-09-15"), RateTable(usd = null), shanghai),
        )
        val usdt = RecurringEntryFactory.create(usd.copy(currency = Currency.USDT), d("2026-09-15"), RateTable(usd = 7_000_000), shanghai)
        assertEquals(7350L, (usdt as EntryResult.Ok).entry.cnyCents)
    }

    @Test
    fun `no rate or a result of zero cents gives no entry`() {
        assertEquals(
            EntryResult.Err(EntryError.MissingRate(Currency.USD)),
            RecurringEntryFactory.create(usd, d("2026-09-15"), RateTable(usd = null), shanghai),
        )
        assertEquals(
            EntryResult.Err(EntryError.RoundsToZero),
            RecurringEntryFactory.create(usd.copy(originalCents = 1), d("2026-09-15"), RateTable(usd = 1), shanghai),
        )
    }
}
