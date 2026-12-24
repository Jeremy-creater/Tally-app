package app.tally.core.stats

import app.tally.core.entry.EntryType
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 比上一期。[Up]/[Down] 的 diffCents 是正的差额；[None] 显示“—”。 */
sealed interface Comparison {
    data class Up(val diffCents: Long) : Comparison
    data class Down(val diffCents: Long) : Comparison
    data object Same : Comparison
    data object None : Comparison
}

/** 趋势图一根柱子代表一天还是一个月。 */
enum class TrendUnit { DAY, MONTH }

/** 趋势图的一根柱子。按月时，自定义时间段首尾的月份只含选中的那些天。 */
data class TrendBucket(val start: LocalDate, val endInclusive: LocalDate, val cents: Long)

/** “最近 6 期”里的一期。柱子上的文字用 AmountFormatter.formatWholeYuan。 */
data class PeriodTotal(val period: Period.Stepped, val cents: Long)

/** 一行分类占比：金额等（[share]）、笔数、整数百分比（二级分类是占它一级分类的百分比）。 */
data class ReportShare(val share: CategoryShare, val count: Int, val percent: Int) {
    val percentText: String get() = PercentText.ofWhole(percent, share.cents)
}

data class ReportParent(val parent: ReportShare, val children: List<ReportShare>)

/** 点进去看哪些记录。 */
sealed interface DrillDown {
    /** 查看全部。 */
    data object All : DrillDown

    /** 一个一级分类的全部明细（含它的二级分类）。 */
    data class Parent(val categoryId: Long) : DrillDown

    /** 直接记在这个分类上的：某个二级分类，或（传一级分类 id）它的“未细分”。 */
    data class Direct(val categoryId: Long) : DrillDown

    /** 从 [entries]（通常是 [Report.ranked]）里挑出来，顺序不变。 */
    fun select(entries: List<StatEntry>, categories: List<StatCategory>): List<StatEntry> = when (this) {
        All -> entries
        is Direct -> entries.filter { it.categoryId == categoryId }
        is Parent -> {
            val ids = categories.filter { it.id == categoryId || it.parentId == categoryId }.map { it.id }.toSet()
            entries.filter { it.categoryId in ids }
        }
    }
}

/**
 * 一页报表要的全部数字。金额都是分；[type] 决定看支出还是收入，[balanceCents] 总是收入减支出。
 * 记在今天以后的账计入合计、占比、结余、趋势和排行，不计入日均和比上一期。
 */
data class Report(
    val period: Period,
    val type: EntryType,
    val totalCents: Long,
    /** 这段时间这一类型的笔数。 */
    val count: Int,
    /** 日均（“年”是月均）；整段还没开始时为 null。 */
    val averageCents: Long?,
    /** 比上一期；自定义时间段没有，为 null。 */
    val comparison: Comparison?,
    val balanceCents: Long,
    val trendUnit: TrendUnit,
    val trend: List<TrendBucket>,
    /** 最高那根柱子在 [trend] 里的位置；一样高取最早的，全是 0 为 null。 */
    val highestIndex: Int?,
    val shares: List<ReportParent>,
    /** 以所选时间段结尾的最近 6 期，旧的在前；自定义为空。 */
    val history: List<PeriodTotal>,
    /** 这段时间这一类型的全部记录：金额大的在前，再按时间新的、id 大的。 */
    val ranked: List<StatEntry>,
) {
    /** 单笔最高。 */
    val top: List<StatEntry> get() = ranked.take(TOP_SIZE)

    companion object {
        const val TOP_SIZE = 10
        const val HISTORY_SIZE = 6

        /** 自定义时间段不超过这么多天时按天画趋势，更长按月。 */
        const val MAX_DAY_BUCKETS = 62

        private val LARGEST_FIRST: Comparator<StatEntry> =
            compareByDescending<StatEntry> { it.cnyCents }.then(NEWEST_FIRST)

        /** [entries] 可以包含时间段以外的账；按 [zone] 里的日期归属。 */
        fun of(
            entries: List<StatEntry>,
            categories: List<StatCategory>,
            period: Period,
            type: EntryType,
            today: LocalDate,
            zone: ZoneId,
        ): Report {
            val dated = entries.map { Dated(it, Instant.ofEpochMilli(it.occurredAt).atZone(zone).toLocalDate()) }
            val inPeriod = dated.between(period.start, period.endInclusive)
            val ranked = inPeriod.filter { it.entry.type == type }.map { it.entry }.sortedWith(LARGEST_FIRST)
            val total = ranked.sumOf { it.cnyCents }
            val all = inPeriod.map { it.entry }
            val mine = dated.filter { it.entry.type == type }

            val (unit, trend) = trend(mine, period)
            val highest = trend.maxOf { it.cents }
            val history = if (period is Period.Stepped) {
                generateSequence(period) { it.previous() }.take(HISTORY_SIZE).toList().reversed()
                    .map { PeriodTotal(it, mine.sum(it.start, it.endInclusive)) }
            } else {
                emptyList()
            }

            return Report(
                period = period,
                type = type,
                totalCents = total,
                count = ranked.size,
                averageCents = average(mine, period, today),
                comparison = if (period is Period.Stepped) compare(mine, period, today) else null,
                balanceCents = all.sumOf(EntryType.INCOME) - all.sumOf(EntryType.EXPENSE),
                trendUnit = unit,
                trend = trend,
                highestIndex = if (highest > 0) trend.indexOfFirst { it.cents == highest } else null,
                shares = shares(ranked, categories),
                history = history,
                ranked = ranked,
            )
        }

        private class Dated(val entry: StatEntry, val date: LocalDate)

        private fun List<Dated>.between(from: LocalDate, to: LocalDate) = filter { it.date >= from && it.date <= to }

        private fun List<Dated>.sum(from: LocalDate, to: LocalDate): Long = between(from, to).sumOf { it.entry.cnyCents }

        private fun average(mine: List<Dated>, period: Period, today: LocalDate): Long? {
            if (today < period.start) return null
            val last = minOf(today, period.endInclusive)
            val unit = if (period is Period.Year) ChronoUnit.MONTHS else ChronoUnit.DAYS
            val elapsed = unit.between(period.start, last) + 1
            // 四舍五入（.5 进位），金额不为负，全程整数
            return (mine.sum(period.start, last) * 2 + elapsed) / (elapsed * 2)
        }

        private fun compare(mine: List<Dated>, period: Period.Stepped, today: LocalDate): Comparison {
            if (today < period.start) return Comparison.None
            val previous = period.previous()
            var currentEnd = period.endInclusive
            var previousEnd = previous.endInclusive
            // 最后一天也算没过完：两边只比同样靠前的天数
            if (today <= period.endInclusive) {
                currentEnd = today
                previousEnd = minOf(previous.start.plusDays(ChronoUnit.DAYS.between(period.start, today)), previousEnd)
            }
            val before = mine.between(previous.start, previousEnd)
            if (before.isEmpty()) return Comparison.None
            val diff = mine.sum(period.start, currentEnd) - before.sumOf { it.entry.cnyCents }
            return when {
                diff > 0 -> Comparison.Up(diff)
                diff < 0 -> Comparison.Down(-diff)
                else -> Comparison.Same
            }
        }

        private fun trend(mine: List<Dated>, period: Period): Pair<TrendUnit, List<TrendBucket>> {
            val days = ChronoUnit.DAYS.between(period.start, period.endInclusive) + 1
            val byMonth = period is Period.Year || days > MAX_DAY_BUCKETS
            val spans = if (byMonth) {
                generateSequence(YearMonth.from(period.start)) { it.plusMonths(1) }
                    .takeWhile { it <= YearMonth.from(period.endInclusive) }
                    .map { maxOf(it.atDay(1), period.start) to minOf(it.atEndOfMonth(), period.endInclusive) }
                    .toList()
            } else {
                (0 until days).map { period.start.plusDays(it).let { day -> day to day } }
            }
            val unit = if (byMonth) TrendUnit.MONTH else TrendUnit.DAY
            return unit to spans.map { (from, to) -> TrendBucket(from, to, mine.sum(from, to)) }
        }

        private fun shares(ranked: List<StatEntry>, categories: List<StatCategory>): List<ReportParent> {
            val rows = CategoryBreakdown.ofEntries(ranked, categories)
            fun percents(list: List<CategoryShare>) = BasisPoints.split(list.map { it.cents }, 100)
            val parentPercents = percents(rows.map { it.parent })
            return rows.mapIndexed { i, row ->
                val childPercents = percents(row.children)
                ReportParent(
                    ReportShare(
                        row.parent,
                        DrillDown.Parent(row.parent.categoryId).select(ranked, categories).size,
                        parentPercents[i],
                    ),
                    row.children.mapIndexed { j, child ->
                        ReportShare(child, DrillDown.Direct(child.categoryId).select(ranked, categories).size, childPercents[j])
                    },
                )
            }
        }
    }
}
