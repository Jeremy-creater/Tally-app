package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryDraft
import app.tally.core.entry.EntryResult
import app.tally.core.entry.EntryType
import app.tally.core.entry.EntryValidator
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.core.stats.CategoryBreakdown
import app.tally.core.stats.DailyGroups
import app.tally.core.stats.MonthRange
import app.tally.core.stats.MonthlySummary
import app.tally.core.stats.StatCategory
import app.tally.core.stats.StatEntry
import app.tally.core.stats.TagSummary
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.set
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** 统计从数据库读账：结果和直接拿同一批账给 core 算的一样；隐藏分类照样算，月边界不出错。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class StatsRepositoryTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val dec = YearMonth.of(2026, 12)
    private val db = inMemoryDb()
    private val entries = EntryRepository(db, clock = { 1_796_000_000_000 })
    private val stats = StatsRepository(db)

    @After
    fun close() = db.close()

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(shanghai).toInstant().toEpochMilli()

    private suspend fun add(db: TallyDatabase, type: EntryType, cat: String, cents: Long, at: Long, tags: Set<String> = emptySet()): Long =
        EntryRepository(db).add(ValidEntry(type, cents, Currency.CNY, cents, 1_000_000, db.category(cat).id, at, "", tags))

    /** F-DEC（假数据）：10 笔账，含月边界上的三笔；娱乐设成隐藏。 */
    private suspend fun seedFDec() {
        val x = EntryType.EXPENSE
        val i = EntryType.INCOME
        add(db, x, "三餐", 3000, 1_796_081_400_000)
        add(db, x, "餐饮", 2500, at(2026, 12, 1, 12, 0))
        add(db, x, "打车", 2550, at(2026, 12, 3, 9, 0), setOf("旅行"))
        add(db, x, "房贷", 500000, at(2026, 12, 15, 10, 0))
        add(db, x, "买菜做饭", 1999, at(2026, 12, 3, 18, 0), setOf("旅行", "日本"))
        add(db, i, "工资", 1200000, at(2026, 12, 10, 9, 0))
        add(db, i, "副业", 30001, 1_798_732_799_999)
        add(db, x, "日用品", 100, 1_796_054_399_999)
        add(db, x, "日用品", 777, 1_798_732_800_000)
        add(db, x, "游戏", 4000, at(2026, 12, 20, 20, 0))
        val fun_ = db.category("娱乐")
        db.categoryDao().update(fun_.copy(hidden = true))
    }

    // W5-20
    @Test
    fun `December figures from the database match the hand-checked fixture`(): Unit = runBlocking {
        seedFDec()
        assertEquals(MonthlySummary(514049, 1230001, 715952), stats.monthly(dec, shanghai))
        assertEquals(
            listOf(Triple("居住", 500000L, 9727), Triple("餐饮", 7499L, 146), Triple("娱乐", 4000L, 78), Triple("交通", 2550L, 49)),
            stats.breakdown(dec, shanghai).map { Triple(it.parent.name, it.parent.cents, it.parent.basisPoints) },
        )
        val trip = stats.tagSummary("旅行")
        assertEquals(4549L, trip.expenseCents)
        assertEquals(listOf(5L, 3L), trip.entries.map { it.id })
        assertEquals(listOf(31, 20, 15, 10, 3, 1), stats.daily(dec, shanghai).map { it.date.dayOfMonth })
        assertEquals(MonthlySummary(100, 0, -100), stats.monthly(YearMonth.of(2026, 11), shanghai))
    }

    @Test
    fun `note search reads notes from the database`(): Unit = runBlocking {
        val cat = db.category("三餐").id
        val a = entries.add(ValidEntry(EntryType.EXPENSE, 100, Currency.CNY, 100, 1_000_000, cat, 3, "Starbucks 拿铁", emptySet()))
        entries.add(ValidEntry(EntryType.EXPENSE, 100, Currency.CNY, 100, 1_000_000, cat, 2, "星巴克", emptySet()))
        val c = entries.add(ValidEntry(EntryType.EXPENSE, 100, Currency.CNY, 100, 1_000_000, cat, 1, "starbucks", emptySet()))
        assertEquals(listOf(a, c), stats.search("STAR").map { it.id })
        assertEquals(emptyList<StatEntry>(), stats.search(" "))
    }

    // W4-14 (stats half): a foreign entry's month expense stays at the rate it was recorded with.
    @Test
    fun `month expense of a foreign entry ignores later rate changes`(): Unit = runBlocking {
        val settings = SettingsRepository(db)
        settings.setRate(Currency.USD, 7_000_000)
        val refs = db.categoryDao().getAll().map { it.toRef() }
        val d = EntryDraft(EntryType.EXPENSE, 1000, Currency.USD, db.category("三餐").id, 1_796_097_600_000)
        val e = when (val r = EntryValidator.validate(d, refs, settings.rateTable())) {
            is EntryResult.Ok -> r.entry
            is EntryResult.Err -> { fail("expected Ok, got $r"); error("unreachable") }
        }
        entries.add(e)
        settings.setRate(Currency.USD, 7_500_000)
        assertEquals(7000L, stats.monthly(dec, shanghai).expenseCents)
    }

    // W5-21
    @Test
    fun `repository agrees with core on generated entries near month edges`(): Unit = runBlocking {
        val range = MonthRange.of(dec, shanghai)
        val all = db.categoryDao().getAll()
        val idsByType = EntryType.entries.associateWith { t -> all.filter { it.type == t }.map { it.id } }
        val time = Arb.bind(Arb.element(range.start, range.endExclusive), Arb.long(-3L..3L), Arb.element(1L, 60_000L, 32_400_000L)) { e, k, unit ->
            e + k * unit
        }
        val one = Arb.enum<EntryType>().flatMap { type ->
            Arb.bind(Arb.long(1L..1_000_000_000L), Arb.element(idsByType.getValue(type)), time, Arb.set(Arb.element("旅行", "日本"), 0..2)) { c, cat, at, tags ->
                StatEntry(0, type, c, cat, at, "", tags)
            }
        }
        checkAll(PropTestConfig(iterations = 10), Arb.list(one, 0..50)) { list ->
            val fresh = inMemoryDb()
            try {
                val repo = StatsRepository(fresh)
                val inserted = list.map { e ->
                    val id = EntryRepository(fresh).add(
                        ValidEntry(e.type, e.cnyCents, Currency.CNY, e.cnyCents, 1_000_000, e.categoryId, e.occurredAt, "", e.tags),
                    )
                    e.copy(id = id)
                }
                val statCats = fresh.categoryDao().getAll().map { StatCategory(it.id, it.parentId, it.name, it.sortOrder) }
                assertEquals(MonthlySummary.of(inserted, dec, shanghai), repo.monthly(dec, shanghai))
                assertEquals(CategoryBreakdown.of(inserted, statCats, dec, shanghai), repo.breakdown(dec, shanghai))
                assertEquals(DailyGroups.of(inserted, dec, shanghai), repo.daily(dec, shanghai))
                assertEquals(TagSummary.of(inserted, "旅行"), repo.tagSummary("旅行"))
            } finally {
                fresh.close()
            }
        }
    }
}
