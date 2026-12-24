package app.tally.data

import androidx.room.withTransaction
import app.tally.core.category.CategoryNode
import app.tally.core.category.FrequentCategories
import app.tally.core.entry.EntryType
import app.tally.core.stats.CategoryBreakdown
import app.tally.core.stats.DailyGroups
import app.tally.core.stats.DayGroup
import app.tally.core.stats.MonthRange
import app.tally.core.stats.MonthlySummary
import app.tally.core.stats.Period
import app.tally.core.stats.Report
import app.tally.core.stats.NoteSearch
import app.tally.core.stats.ParentShare
import app.tally.core.stats.StatCategory
import app.tally.core.stats.StatEntry
import app.tally.core.stats.TagSummary
import app.tally.core.stats.TodayExpense
import app.tally.data.entity.CategoryEntity
import app.tally.data.entity.EntryEntity
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 统计：从数据库读出这段时间的账（含标签）和全部分类，交给 core 的统计函数算。
 * 这里不做任何过滤或计算（隐藏分类照样算），算法只在 core 里一份。
 * 报表要把全部账过一遍，放在 [compute] 上算，不占界面线程。
 */
class StatsRepository(private val db: TallyDatabase, val compute: CoroutineDispatcher = Dispatchers.Default) {
    private val entries = EntryRepository(db)

    suspend fun monthly(month: YearMonth, zone: ZoneId): MonthlySummary =
        MonthlySummary.of(inMonth(month, zone), month, zone)

    suspend fun breakdown(month: YearMonth, zone: ZoneId): List<ParentShare> =
        CategoryBreakdown.of(inMonth(month, zone), categories(), month, zone)

    suspend fun daily(month: YearMonth, zone: ZoneId): List<DayGroup> =
        DailyGroups.of(inMonth(month, zone), month, zone)

    /** 一页报表要的全部数字。 */
    suspend fun report(period: Period, type: EntryType, today: LocalDate, zone: ZoneId): Report =
        reportData(period, type, today, zone).report

    /** 报表的数字，加上列记录要用的原始行和分类。一次读出全部账（报表不看标签，所以不逐笔读标签）。 */
    suspend fun reportData(period: Period, type: EntryType, today: LocalDate, zone: ZoneId): ReportData {
        val (stored, categories) = db.withTransaction { db.entryDao().getAll() to db.categoryDao().getAll() }
        return withContext(compute) {
            val stats = stored.map { StatEntry(it.id, it.type, it.cnyCents, it.categoryId, it.occurredAt, it.note) }
            val report = Report.of(stats, categories.map { it.toStatCategory() }, period, type, today, zone)
            ReportData(report, stored.associateBy { it.id }, categories)
        }
    }

    /** [now] 那一天的支出。 */
    suspend fun today(now: Long, zone: ZoneId): Long =
        TodayExpense.of(inMonth(YearMonth.from(Instant.ofEpochMilli(now).atZone(zone)), zone), now, zone)

    /** 一个标签在所有时间里的合计。 */
    suspend fun tagSummary(tag: String): TagSummary = TagSummary.of(everything(), tag)

    /** 在所有账的备注里搜。 */
    suspend fun search(query: String): List<StatEntry> = NoteSearch.search(everything(), query)

    /** 首页常用分类。 */
    suspend fun frequentCategories(now: Long): List<CategoryNode> = FrequentCategories.of(
        entries.between(FrequentCategories.since(now), Long.MAX_VALUE).map { it.toStat() },
        db.categoryDao().getAll().map { it.toNode() },
        now,
    )

    private suspend fun inMonth(month: YearMonth, zone: ZoneId): List<StatEntry> {
        val r = MonthRange.of(month, zone)
        return entries.between(r.start, r.endExclusive).map { it.toStat() }
    }

    private suspend fun everything(): List<StatEntry> = entries.between(Long.MIN_VALUE, Long.MAX_VALUE).map { it.toStat() }

    private suspend fun categories(): List<StatCategory> =
        db.categoryDao().getAll().map { it.toStatCategory() }
}

/** 报表的结果和它用到的原始行。 */
data class ReportData(val report: Report, val entries: Map<Long, EntryEntity>, val categories: List<CategoryEntity>)

fun CategoryEntity.toStatCategory(): StatCategory = StatCategory(id, parentId, name, sortOrder)

/** 存着的账 → 统计用的账。 */
fun StoredEntry.toStat(): StatEntry =
    StatEntry(id, entry.type, entry.cnyCents, entry.categoryId, entry.occurredAt, entry.note, entry.tags)
