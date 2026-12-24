package app.tally.ui.report

import app.tally.core.entry.EntryType
import app.tally.core.money.AmountFormatter
import app.tally.core.stats.Comparison
import app.tally.core.stats.DrillDown
import app.tally.core.stats.Period
import app.tally.core.stats.PeriodTotal
import app.tally.core.stats.StatCategory
import app.tally.core.stats.TrendBucket
import app.tally.core.stats.TrendUnit
import app.tally.core.stats.CategoryBreakdown
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 报表页上的文字。 */
internal object ReportText {
    fun money(cents: Long) = AmountFormatter.formatGrouped(cents)

    fun type(t: EntryType) = if (t == EntryType.EXPENSE) "支出" else "收入"

    /** 结余带正负号；正好是 0 不带。 */
    fun balance(cents: Long) = if (cents > 0) "+${money(cents)}" else money(cents)

    fun date(d: LocalDate) = "${d.year}年${d.monthValue}月${d.dayOfMonth}日"

    /** 列表里的日期：今年的不写年份。 */
    fun rowDate(d: LocalDate, today: LocalDate) =
        if (d.year == today.year) "${d.monthValue}月${d.dayOfMonth}日" else date(d)

    private fun slash(d: LocalDate, withYear: Boolean) =
        (if (withYear) "${d.year}/" else "") + "${d.monthValue}/${d.dayOfMonth}"

    /** 时间段切换处的文字。 */
    fun period(p: Period, today: LocalDate): String = when (p) {
        is Period.Month -> "${p.month.year}年${p.month.monthValue}月"
        is Period.Year -> "${p.year}年"
        is Period.Week, is Period.Custom -> {
            val withYear = p.start.year != today.year || p.endInclusive.year != today.year
            val range = "${slash(p.start, withYear)} — ${slash(p.endInclusive, withYear)}"
            if (p == Period.Week.of(today)) "$range 本周" else range
        }
    }

    fun title(p: Period, type: EntryType, today: LocalDate): String = when (p) {
        is Period.Week -> (if (p == Period.Week.of(today)) "本周" else "这周") + type(type)
        is Period.Month -> "${p.month.monthValue}月${type(type)}"
        is Period.Year -> "全年${type(type)}"
        is Period.Custom -> "这 ${ChronoUnit.DAYS.between(p.start, p.endInclusive) + 1} 天${type(type)}"
    }

    fun averageLabel(p: Period, type: EntryType) = (if (p is Period.Year) "月均" else "日均") + type(type)

    /** 本期还没过完时只比同样长的一段，标题写明“同期”。 */
    fun comparisonLabel(p: Period.Stepped, today: LocalDate): String {
        val previous = when (p) {
            is Period.Week -> "比上周"
            is Period.Month -> "比上月"
            is Period.Year -> "比上年"
        }
        return if (today <= p.endInclusive) "${previous}同期" else previous
    }

    fun comparison(c: Comparison): String = when (c) {
        is Comparison.Up -> "↑ ${money(c.diffCents)}"
        is Comparison.Down -> "↓ ${money(c.diffCents)}"
        Comparison.Same -> "持平"
        Comparison.None -> "—"
    }

    /** 读屏时把箭头说成字。 */
    fun spoken(c: Comparison): String? = when (c) {
        is Comparison.Up -> "比上期多 ${money(c.diffCents)}"
        is Comparison.Down -> "比上期少 ${money(c.diffCents)}"
        else -> null
    }

    fun empty(p: Period, type: EntryType): String {
        val span = when (p) {
            is Period.Week -> "这一周"
            is Period.Month -> "这个月"
            is Period.Year -> "这一年"
            is Period.Custom -> "这段时间"
        }
        return "${span}还没有${type(type)}"
    }

    fun trendTitle(unit: TrendUnit, type: EntryType) = (if (unit == TrendUnit.DAY) "每日" else "每月") + type(type)

    /** 一根柱子读屏时的日期。 */
    fun bucketSpoken(b: TrendBucket, unit: TrendUnit, p: Period): String {
        val withYear = p.start.year != p.endInclusive.year
        val d = b.start
        return when {
            unit == TrendUnit.DAY -> (if (withYear) "${d.year}年" else "") + "${d.monthValue}月${d.dayOfMonth}日"
            p is Period.Year -> "${d.monthValue}月"
            else -> "${d.year}年${d.monthValue}月"
        }
    }

    /** 柱子上方标出来的日期。 */
    fun bucketLabel(b: TrendBucket, unit: TrendUnit, p: Period): String {
        val d = b.start
        return when {
            p is Period.Month -> "${d.dayOfMonth}日"
            unit == TrendUnit.DAY -> slash(d, withYear = false)
            p is Period.Year -> "${d.monthValue}月"
            else -> "${d.year}年${d.monthValue}月"
        }
    }

    /** 横轴上标哪几根、写什么。 */
    fun axis(trend: List<TrendBucket>, unit: TrendUnit, p: Period): List<Pair<Int, String>> {
        val n = trend.size
        // 最多标 6 个左右，均匀分开
        fun spread(text: (LocalDate) -> String): List<Pair<Int, String>> {
            val step = (n + 4) / 5
            return (0 until n step step.coerceAtLeast(1)).map { it to text(trend[it].start) }
        }
        return when {
            p is Period.Week -> listOf("一", "二", "三", "四", "五", "六", "日").mapIndexed { i, s -> i to s }
            p is Period.Month -> listOf(1, 5, 10, 15, 20, 25, 30).filter { it <= n }.map { (it - 1) to "$it" }
            p is Period.Year -> trend.mapIndexed { i, b -> i to "${b.start.monthValue}" }
            unit == TrendUnit.DAY -> if (n <= 6) trend.mapIndexed { i, b -> i to slash(b.start, false) } else spread { slash(it, false) }
            else -> spread { "${it.year % 100}/${it.monthValue}" }
        }
    }

    fun historyTitle(p: Period.Stepped, type: EntryType): String {
        val unit = when (p) {
            is Period.Week -> "周"
            is Period.Month -> "个月"
            is Period.Year -> "年"
        }
        return "近 6 $unit${type(type)}"
    }

    fun historyLabel(t: PeriodTotal, today: LocalDate): String = when (val p = t.period) {
        is Period.Week -> if (p == Period.Week.of(today)) "本周" else slash(p.start, false)
        is Period.Month -> if (today in p.start..p.endInclusive) "本月" else "${p.month.monthValue}月"
        is Period.Year -> if (p.year == today.year) "今年" else "${p.year}"
    }

    fun historySpoken(t: PeriodTotal): String {
        val name = when (val p = t.period) {
            is Period.Week -> "${date(p.start)}起一周"
            is Period.Month -> "${p.month.year}年${p.month.monthValue}月"
            is Period.Year -> "${p.year}年"
        }
        return "$name ${AmountFormatter.formatWholeYuan(t.cents)}"
    }

    /** 记录列表页的标题。 */
    fun drillTitle(drill: DrillDown, categories: List<StatCategory>, type: EntryType): String {
        val byId = categories.associateBy { it.id }
        return when (drill) {
            DrillDown.All -> "全部${type(type)}"
            is DrillDown.Parent -> byId[drill.categoryId]?.name.orEmpty()
            is DrillDown.Direct -> {
                val c = byId[drill.categoryId]
                if (c != null && c.parentId == null) "${c.name}·${CategoryBreakdown.UNSPLIT_NAME}" else c?.name.orEmpty()
            }
        }
    }
}
