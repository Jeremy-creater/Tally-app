package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.Exchange
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.ExchangeError
import app.tally.core.invest.ExchangeField
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 投资仓库：货币兑换的增、改、删、读。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestExchangeRepositoryTest {
    private var now = at("2026-12-11 10:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private fun exchangeRows(): List<String> = db.rawRows(
        "SELECT id, occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note FROM invest_exchange ORDER BY id",
    )

    /** 兑换表、其他投资表、投资设置：被拒绝的写入之后要一点没变。 */
    private fun everything(): List<String> = exchangeRows() + investDump(db)

    private fun savedExchange(result: ExchangeSaveResult): Long {
        if (result !is ExchangeSaveResult.Saved) fail("expected Saved, got $result")
        return (result as ExchangeSaveResult.Saved).id
    }

    private fun draft(from: InvestCurrency, to: InvestCurrency, fromAmount: String, toAmount: String, time: String) =
        ExchangeDraft(from, to, fromAmount, toAmount, at(time))

    // 5.4
    @Test
    fun `a saved exchange reads back with every field, in cents, to the minute, trimmed`() = runBlocking {
        val id = savedExchange(
            repo.saveExchange(ExchangeDraft(CNY, USDT, "10000", "1389.47", at("2026-12-10 09:30") + 45_123, " 银行 ", " 假的备注 ")),
        )

        assertTrue("id $id", id > 0)
        assertEquals(listOf(Exchange(id, at("2026-12-10 09:30"), CNY, 1_000_000, USDT, 138_947_000_000, "银行", "假的备注", fromExternal = false, toExternal = false)), repo.exchanges())
        assertEquals(listOf("$id|${at("2026-12-10 09:30")}|CNY|1000000|USDT|138947000000|银行|假的备注"), exchangeRows())
    }

    @Test
    fun `an update changes every field of that row only`() = runBlocking {
        val other = savedExchange(repo.saveExchange(draft(CNY, USDT, "20000", "2785.52", "2026-11-01 08:00")))
        val id = savedExchange(repo.saveExchange(draft(CNY, USDT, "10000", "1389.47", "2026-12-10 09:30")))
        val otherRow = exchangeRows().first()

        val result = repo.updateExchange(id, ExchangeDraft(USD, HKD, "1000", "7801.5", at("2026-12-09 21:15"), "柜台", "改过"))

        assertEquals(ExchangeSaveResult.Saved(id), result)
        assertEquals(listOf(otherRow, "$id|${at("2026-12-09 21:15")}|USD|100000|HKD|780150000000|柜台|改过"), exchangeRows())
        assertEquals(listOf(other, id), repo.exchanges().map { it.id })
    }

    @Test
    fun `deleting one of two leaves the other`() = runBlocking {
        val first = savedExchange(repo.saveExchange(draft(CNY, USDT, "10000", "1389.47", "2026-12-01 09:00")))
        val second = savedExchange(repo.saveExchange(draft(USDT, CNY, "500", "3612.5", "2026-12-02 09:00")))

        repo.deleteExchange(first)

        assertEquals(listOf(Exchange(second, at("2026-12-02 09:00"), USDT, 50_000, CNY, 361_250_000_000, "", "", fromExternal = false, toExternal = false)), repo.exchanges())
    }

    @Test
    fun `exchanges are listed by time then id`() = runBlocking {
        val late = savedExchange(repo.saveExchange(draft(CNY, USDT, "3", "1", "2026-12-03 09:00")))
        val early = savedExchange(repo.saveExchange(draft(CNY, USDT, "1", "1", "2026-12-01 09:00")))
        val lateAgain = savedExchange(repo.saveExchange(draft(CNY, USDT, "2", "1", "2026-12-03 09:00")))

        assertEquals(listOf(early, late, lateAgain), repo.exchanges().map { it.id })
    }

    // 5.5
    @Test
    fun `an invalid save or update is refused with its reasons and changes nothing`() = runBlocking {
        val id = savedExchange(repo.saveExchange(draft(CNY, USDT, "10000", "1389.47", "2026-12-10 09:30")))
        val before = everything()
        val same = draft(CNY, CNY, "100", "100", "2026-12-10 09:30")
        val future = ExchangeDraft(CNY, USDT, "100", "13.89", now + 1)
        val sameRefused = ExchangeSaveResult.Invalid(mapOf(ExchangeField.CURRENCY to ExchangeError.SameCurrency))
        val futureRefused = ExchangeSaveResult.Invalid(mapOf(ExchangeField.TIME to ExchangeError.FutureTime))

        assertEquals(sameRefused, repo.saveExchange(same))
        assertEquals(futureRefused, repo.saveExchange(future))
        assertEquals(sameRefused, repo.updateExchange(id, same))
        assertEquals(futureRefused, repo.updateExchange(id, future))

        assertEquals(before, everything())
    }

    @Test
    fun `the time limit is the ledger clock, and now itself is allowed`() = runBlocking {
        val later = ExchangeDraft(CNY, USDT, "100", "13.89", at("2026-12-11 10:01"))
        assertEquals(ExchangeSaveResult.Invalid(mapOf(ExchangeField.TIME to ExchangeError.FutureTime)), repo.saveExchange(later))

        now = at("2026-12-11 10:01")
        val id = savedExchange(repo.saveExchange(later))
        assertEquals(listOf(at("2026-12-11 10:01")), repo.exchanges().map { it.occurredAt })
        assertEquals(listOf(id), repo.exchanges().map { it.id })
    }

    @Test
    fun `updating or deleting an unknown id throws and changes nothing`() = runBlocking {
        savedExchange(repo.saveExchange(draft(CNY, USDT, "10000", "1389.47", "2026-12-10 09:30")))
        val before = everything()

        assertIllegalArgument { repo.updateExchange(9_999, draft(CNY, USDT, "1", "1", "2026-12-10 09:30")) }
        assertIllegalArgument { repo.deleteExchange(9_999) }

        assertEquals(before, everything())
    }

    private suspend fun assertIllegalArgument(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        fail("expected IllegalArgumentException")
    }

    // 5.6
    @Test
    fun `changing a reference rate does not touch any exchange`() = runBlocking {
        setBase(db, "CNY")
        savedExchange(repo.saveExchange(draft(CNY, USDT, "10000", "1389.47", "2026-12-01 09:00")))
        savedExchange(repo.saveExchange(draft(USD, CNY, "100", "712.34", "2026-12-02 09:00")))
        val rows = exchangeRows()
        assertEquals(2, rows.size)
        val read = repo.exchanges()

        assertEquals(RateResult.Ok, repo.setRate(USDT, 6_900_000))
        assertEquals(RateResult.Ok, repo.setRate(USD, 7_500_000))

        assertEquals(rows, exchangeRows())
        assertEquals(read, repo.exchanges())
    }

    // 5.7
    private class Fields(
        val from: InvestCurrency,
        val to: InvestCurrency,
        val fromMinor: Long,
        val toMinor: Long,
        val minute: Int,
        val extraMs: Long,
        val channel: String,
        val note: String,
    ) {
        private val base = at("2026-11-01 00:00")

        private fun amount(minor: Long) = String.format(Locale.ROOT, "%d.%02d", minor / 100, minor % 100)

        fun draft() = ExchangeDraft(
            from, to, amount(fromMinor), amount(toMinor), base + minute * 60_000L + extraMs, " $channel ", "$note  ",
        )

        fun stored(id: Long) = Exchange(id, base + minute * 60_000L, from, fromMinor, to, toMinor * 1_000_000L, channel, note, fromExternal = false, toExternal = false)

        override fun toString() = "$from $fromMinor->$to $toMinor @$minute"
    }

    /** kind 0 = save，1 = update，2 = delete；[pick] 选要改、要删的那一条。 */
    private class Step(val kind: Int, val pick: Int, val fields: Fields) {
        override fun toString() = "${listOf("save", "update", "delete")[kind]}#$pick($fields)"
    }

    private val steps: Arb<Step> = arbitrary {
        val currencies = InvestCurrency.entries
        val from = Arb.int(0, currencies.size - 1).bind()
        val shift = Arb.int(1, currencies.size - 1).bind()
        val kind = listOf(0, 0, 1, 2)[Arb.int(0, 3).bind()]
        Step(
            kind = kind,
            pick = Arb.int(0, 1_000).bind(),
            fields = Fields(
                from = currencies[from],
                to = currencies[(from + shift) % currencies.size],
                fromMinor = Arb.long(100L, 10_000_000L).bind(),
                toMinor = Arb.long(100L, 10_000_000L).bind(),
                // 少量不同的分钟，让同一时间的记录经常出现。
                minute = Arb.int(0, 5).bind(),
                extraMs = Arb.long(0L, 59_999L).bind(),
                channel = listOf("", "银行", "柜台")[Arb.int(0, 2).bind()],
                note = listOf("", "假的备注")[Arb.int(0, 1).bind()],
            ),
        )
    }

    @Test
    fun `any sequence of saves, updates and deletes matches the model, and deleting all restores the start`(): Unit = runBlocking {
        assertEquals(listOf("invest_exchange"), db.rawRows("SELECT name FROM sqlite_master WHERE name = 'invest_exchange'"))
        setBase(db, "CNY")
        val start = everything()
        var lastId = 0L
        checkAll(PropTestConfig(seed = 20261213L, iterations = 25), Arb.list(steps, 1..20)) { sequence ->
            val model = mutableMapOf<Long, Exchange>()
            for (step in sequence) {
                val ids = model.keys.sorted()
                when {
                    step.kind == 0 || ids.isEmpty() -> {
                        val id = savedExchange(repo.saveExchange(step.fields.draft()))
                        assertTrue("id $id reused (last $lastId)", id > lastId)
                        lastId = id
                        model[id] = step.fields.stored(id)
                    }
                    step.kind == 1 -> {
                        val id = ids[step.pick % ids.size]
                        assertEquals(ExchangeSaveResult.Saved(id), repo.updateExchange(id, step.fields.draft()))
                        model[id] = step.fields.stored(id)
                    }
                    else -> {
                        val id = ids[step.pick % ids.size]
                        repo.deleteExchange(id)
                        model.remove(id)
                    }
                }
                assertEquals(
                    "$sequence",
                    model.values.sortedWith(compareBy<Exchange> { it.occurredAt }.thenBy { it.id }),
                    repo.exchanges(),
                )
            }
            for (id in model.keys) repo.deleteExchange(id)
            assertEquals(start, everything())
        }
    }
}
