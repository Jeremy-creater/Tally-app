package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryDraft
import app.tally.core.entry.EntryResult
import app.tally.core.entry.EntryType
import app.tally.core.entry.EntryValidator
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.core.money.FxConverter
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.set
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

/** 存一笔账、改、删、读回来：每个字段和标签都原样保存，外币账的人民币金额不随汇率设置变化。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class EntryRepositoryTest {
    private val db = inMemoryDb()
    private val entries = EntryRepository(db, clock = { 1_796_000_000_000 })
    private val settings = SettingsRepository(db)
    private val t0 = 1_796_097_600_000

    @After
    fun close() = db.close()

    private suspend fun refs() = db.categoryDao().getAll().map { it.toRef() }

    private fun ok(r: EntryResult): ValidEntry = when (r) {
        is EntryResult.Ok -> r.entry
        is EntryResult.Err -> { fail("expected Ok, got $r"); error("unreachable") }
    }

    private suspend fun cny(category: String, cents: Long = 1000, at: Long = t0, tags: Set<String> = emptySet()) =
        ValidEntry(EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, db.category(category).id, at, "", tags)

    private fun monthRange(year: Int, month: Int): Pair<Long, Long> {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = LocalDate.of(year, month, 1)
        return start.atStartOfDay(zone).toInstant().toEpochMilli() to
            start.plusMonths(1).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    // W4-13
    @Test
    fun `an added entry reads back unchanged`(): Unit = runBlocking {
        val all = db.categoryDao().getAll()
        val noteChars = listOf('a', ' ', '饭', '　', '\n', '"', '\'', ',').map { Codepoint(it.code) } + Codepoint(0x1F35C)
        val arb = Arb.enum<EntryType>().flatMap { type ->
            Arb.bind(
                Arb.long(1L..1_000_000_000L),
                Arb.enum<Currency>(),
                Arb.long(1L..1_000_000_000L),
                Arb.element(all.filter { it.type == type }.map { it.id }),
                Arb.long(0L..4_000_000_000_000L),
                Arb.string(0..20, Arb.element(noteChars)),
                Arb.set(Arb.element("旅行", "日本", "学习", "日本 旅行"), 0..3),
            ) { amount, cur, rate, cat, at, note, tags ->
                val r = if (cur == Currency.CNY) 1_000_000L else rate
                ValidEntry(type, FxConverter.toCnyCents(amount, r), cur, amount, r, cat, at, note, tags)
            }
        }
        checkAll(PropTestConfig(iterations = 20), arb) { e ->
            val id = entries.add(e)
            val back = entries.getById(id)
            assertEquals(StoredEntry(id, e), back)
        }
    }

    // W4-14 — the stats half (StatsRepository month expense) belongs to WI-5; here the month's
    // stored expense is summed straight from the rows in the month.
    @Test
    fun `a foreign entry keeps its amounts when the rate setting changes`(): Unit = runBlocking {
        settings.setRate(Currency.USD, 7_000_000)
        val d = EntryDraft(EntryType.EXPENSE, 1000, Currency.USD, db.category("三餐").id, t0)
        val id = entries.add(ok(EntryValidator.validate(d, refs(), settings.rateTable())))
        assertEquals(7000L, entries.getById(id)!!.entry.cnyCents)

        settings.setRate(Currency.USD, 7_500_000)
        val stored = entries.getById(id)!!.entry
        assertEquals(7000L, stored.cnyCents)
        assertEquals(7_000_000L, stored.rateMicros)
        assertEquals(1000L, stored.originalCents)
        val (from, to) = monthRange(2026, 12)
        assertEquals(7000L, entries.between(from, to).filter { it.entry.type == EntryType.EXPENSE }.sumOf { it.entry.cnyCents })
    }

    // W4-15
    @Test
    fun `editing the amount of a foreign entry uses its stored rate`(): Unit = runBlocking {
        settings.setRate(Currency.USD, 7_000_000)
        val d = EntryDraft(EntryType.EXPENSE, 1000, Currency.USD, db.category("三餐").id, t0)
        val id = entries.add(ok(EntryValidator.validate(d, refs(), settings.rateTable())))
        settings.setRate(Currency.USD, 7_500_000)

        val stored = entries.getById(id)!!.entry
        val edited = ok(EntryValidator.revalidateEdit(stored, EntryDraft.from(stored).copy(amountCents = 2000), refs(), settings.rateTable()))
        entries.update(id, edited)

        val row = db.entryDao().getById(id)!!
        assertEquals(14000L, row.cnyCents)
        assertEquals(7_000_000L, row.rateMicros)
        assertEquals(2000L, row.originalCents)
        assertEquals(1, db.entryDao().count())
    }

    // W4-16
    @Test
    fun `a backdated time is stored to the millisecond and falls in its own month`(): Unit = runBlocking {
        val at = 1_738_339_199_999 // 2025-01-31 23:59:59.999 +08:00
        val id = entries.add(cny("三餐", at = at))
        assertEquals(at, entries.getById(id)!!.entry.occurredAt)
        val (janFrom, janTo) = monthRange(2025, 1)
        val (febFrom, febTo) = monthRange(2025, 2)
        assertEquals(listOf(id), entries.between(janFrom, janTo).map { it.id })
        assertEquals(emptyList<Long>(), entries.between(febFrom, febTo).map { it.id })
    }

    // W4-17
    @Test
    fun `deleting an entry removes it and its tag marks but keeps the tags`(): Unit = runBlocking {
        val id = entries.add(cny("三餐", tags = setOf("旅行", "日本")))
        assertEquals(2, db.tagDao().entryTagCount())
        entries.delete(id)
        assertEquals(0, db.entryDao().count())
        assertEquals(0, db.tagDao().entryTagCount())
        assertEquals(2, db.tagDao().count())
        assertNull(entries.getById(id))
    }

    // W4-18
    @Test
    fun `updating tags replaces them`(): Unit = runBlocking {
        val id = entries.add(cny("三餐", tags = setOf("旅行", "日本")))
        entries.update(id, cny("三餐", tags = setOf("日本", "学习")))
        assertEquals(setOf("日本", "学习"), db.tagDao().tagsOf(id).map { it.name }.toSet())
        assertEquals(2, db.tagDao().entryTagCount())
        assertNotNull(db.tagDao().findByName("旅行"))
        assertEquals(listOf(id), db.entryDao().getAll().map { it.id })
        assertEquals(setOf("日本", "学习"), entries.getById(id)!!.entry.tags)
    }

    @Test
    fun `add stamps createdAt from the clock and update keeps it`(): Unit = runBlocking {
        val id = entries.add(cny("三餐"))
        assertEquals(1_796_000_000_000, db.entryDao().getById(id)!!.createdAt)
        EntryRepository(db, clock = { 42 }).update(id, cny("三餐", cents = 2000))
        assertEquals(1_796_000_000_000, db.entryDao().getById(id)!!.createdAt)
    }

    @Test
    fun `editing an entry does not change the last-used category`(): Unit = runBlocking {
        val id = entries.add(cny("三餐"))
        entries.update(id, cny("打车"))
        assertEquals(db.category("三餐").id, settings.lastUsedCategory(EntryType.EXPENSE))
    }
}
