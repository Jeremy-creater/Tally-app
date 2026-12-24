package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.core.stats.Comparison
import app.tally.core.stats.Period
import app.tally.core.stats.Report
import app.tally.core.stats.StatCategory
import app.tally.ui.UiFixture
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 报表从数据库读账：结果和拿全部账直接给 core 算的一样。假数据。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class StatsReportTest {
    private val db = inMemoryDb()
    private val stats = StatsRepository(db)
    private val shanghai = UiFixture.zone
    private val today = LocalDate.parse("2026-12-08")
    private val dec = Period.Month(YearMonth.of(2026, 12))

    @After
    fun close() = db.close()

    private suspend fun categories(from: TallyDatabase) =
        from.categoryDao().getAll().map { StatCategory(it.id, it.parentId, it.name, it.sortOrder) }

    private suspend fun everything(from: TallyDatabase) =
        EntryRepository(from).between(Long.MIN_VALUE, Long.MAX_VALUE).map { it.toStat().copy(tags = emptySet()) }

    private suspend fun add(cents: Long, at: Long, cat: String = "三餐") =
        EntryRepository(db).add(ValidEntry(EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, db.category(cat).id, at, "", emptySet()))

    // R6-01
    @Test
    fun `December from the database, hidden categories included`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val r = stats.report(dec, EntryType.EXPENSE, today, shanghai)
        assertEquals(514049L, r.totalCents)
        assertEquals(715952L, r.balanceCents)
        assertEquals(1256L, r.averageCents)
        assertEquals(
            listOf("居住 500000 1 97", "餐饮 7499 3 1", "娱乐 4000 1 1", "交通 2550 1 1"),
            r.shares.map { "${it.parent.share.name} ${it.parent.share.cents} ${it.parent.count} ${it.parent.percent}" },
        )
        assertEquals(listOf(4L, 10L, 1L, 3L, 2L, 5L), r.ranked.map { it.id })
    }

    // 原年度页的数据库用例
    @Test
    fun `year figures from the database match core in two zones`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        for (zone in listOf(shanghai, ZoneId.of("UTC"))) {
            for (year in 2025..2027) {
                assertEquals(
                    Report.of(everything(db), categories(db), Period.Year(year), EntryType.EXPENSE, today, zone),
                    stats.report(Period.Year(year), EntryType.EXPENSE, today, zone),
                )
            }
        }
        val y = stats.report(Period.Year(2026), EntryType.EXPENSE, today, shanghai)
        val income = stats.report(Period.Year(2026), EntryType.INCOME, today, shanghai)
        assertEquals(Triple(514149L, 1230001L, 715852L), Triple(y.totalCents, income.totalCents, y.balanceCents))
        assertEquals(777L, stats.report(Period.Year(2027), EntryType.EXPENSE, today, shanghai).totalCents)
    }

    // R6-02
    @Test
    fun `comparison, history and range ends reach outside the current period`(): Unit = runBlocking {
        add(300, UiFixture.at(2026, 11, 8, 23, 59))
        add(9_999, UiFixture.at(2026, 11, 9, 0, 0))
        add(700, UiFixture.at(2026, 7, 1, 0, 0))
        add(11, UiFixture.at(2021, 1, 1, 0, 0))
        add(1_000, UiFixture.at(2026, 12, 2, 12, 0))

        val month = stats.report(dec, EntryType.EXPENSE, today, shanghai)
        assertEquals(Comparison.Up(700), month.comparison)
        assertEquals(listOf(700L, 0L, 0L, 0L, 10_299L, 1_000L), month.history.map { it.cents })
        val year = stats.report(Period.Year(2026), EntryType.EXPENSE, today, shanghai)
        assertEquals(listOf(11L, 0L, 0L, 0L, 0L, 11_999L), year.history.map { it.cents })

        val first = UiFixture.at(2026, 10, 1, 0, 0)
        val after = UiFixture.at(2026, 10, 4, 0, 0)
        add(1, first - 1)
        add(2, first)
        add(4, after - 1)
        add(8, after)
        val custom = Period.Custom(LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-03"))
        assertEquals(6L, stats.report(custom, EntryType.EXPENSE, today, shanghai).totalCents)
    }

    // R6-03（含外币：原币金额和人民币金额不同）
    @Test
    fun `repository equals core on all stored entries`(): Unit = runBlocking {
        val times = Arb.long(UiFixture.at(2020, 6, 1, 0, 0), UiFixture.at(2027, 6, 1, 0, 0))
        val nearNow = Arb.long(UiFixture.at(2026, 10, 1, 0, 0), UiFixture.at(2027, 1, 31, 0, 0))
        val cats = db.categoryDao().getAll()
        val one = Arb.bind(
            Arb.element(cats.map { it.id to it.type }),
            Arb.long(1L..1_000_000L),
            Arb.element(Currency.CNY, Currency.USD),
            Arb.element(times, nearNow),
            Arb.long(0L..Long.MAX_VALUE),
        ) { cat, cents, currency, range, seed ->
            val at = range.sample(io.kotest.property.RandomSource.seeded(seed)).value
            val original = if (currency == Currency.CNY) cents else cents * 3 + 1
            ValidEntry(cat.second, cents, currency, original, 7_000_000, cat.first, at, "", emptySet())
        }
        val periods = Arb.element(
            dec,
            Period.Month(YearMonth.of(2026, 11)),
            Period.Week(LocalDate.parse("2026-11-30")),
            Period.Week(LocalDate.parse("2026-12-07")),
            Period.Year(2026),
            Period.Year(2025),
            Period.Custom.default(today),
            Period.Custom(LocalDate.parse("2021-01-01"), LocalDate.parse("2026-12-31")),
        )
        val zones = Arb.element(shanghai, ZoneId.of("UTC"), ZoneId.of("America/New_York"))
        checkAll(PropTestConfig(iterations = 15), Arb.list(one, 0..40), periods, Arb.element(EntryType.EXPENSE, EntryType.INCOME), zones) { list, period, type, zone ->
            val fresh = inMemoryDb()
            try {
                // 新库的默认分类 id 和上面那个库一样
                for (e in list) EntryRepository(fresh).add(e)
                assertEquals(
                    Report.of(everything(fresh), categories(fresh), period, type, today, zone),
                    StatsRepository(fresh).report(period, type, today, zone),
                )
            } finally {
                fresh.close()
            }
        }
    }
}
