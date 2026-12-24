package app.tally.core.stats

import app.tally.core.entry.EntryType
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 报表测试共用：造账、造时间段、以及按 LocalDate 直接过滤的对照算法。 */
object ReportFixtures {
    val TODAY: LocalDate = day("2026-12-08")
    val NEW_YORK: ZoneId = ZoneId.of("America/New_York")
    val IDS: List<Long> = FDec.categories.map { it.id }
    val ZONES: Arb<ZoneId> = Arb.element(FDec.SHANGHAI, FDec.UTC, NEW_YORK, ZoneId.of("Pacific/Auckland"))
    val TYPES: Arb<EntryType> = Arb.element(EntryType.EXPENSE, EntryType.INCOME)
    val TIMES_2024_2028: LongRange = FDec.at(2024, 1, 1, 0, 0) until FDec.at(2029, 1, 1, 0, 0)

    fun day(text: String): LocalDate = LocalDate.parse(text)

    fun week(text: String): Period.Week = Period.Week.of(day(text))

    fun month(y: Int, m: Int): Period.Month = Period.Month(YearMonth.of(y, m))

    fun custom(from: String, to: String): Period.Custom = Period.Custom(day(from), day(to))

    fun entry(
        id: Long,
        cents: Long,
        date: String,
        cat: String = "三餐",
        type: EntryType = EntryType.EXPENSE,
        time: String = "12:00",
        zone: ZoneId = FDec.SHANGHAI,
    ) = StatEntry(id, type, cents, FDec.id(cat), LocalDateTime.parse("${date}T$time").atZone(zone).toInstant().toEpochMilli())

    fun report(
        entries: List<StatEntry>,
        period: Period,
        today: LocalDate = TODAY,
        type: EntryType = EntryType.EXPENSE,
        zone: ZoneId = FDec.SHANGHAI,
        categories: List<StatCategory> = FDec.categories,
    ) = Report.of(entries, categories, period, type, today, zone)

    fun dateOf(e: StatEntry, zone: ZoneId): LocalDate = Instant.ofEpochMilli(e.occurredAt).atZone(zone).toLocalDate()

    /** 2025–2027 里的任意周、月、年。 */
    val stepped: Arb<Period.Stepped> = arbitrary {
        val date = day("2025-01-01").plusDays(Arb.int(0..1094).bind().toLong())
        when (Arb.int(0..2).bind()) {
            0 -> Period.Week.of(date)
            1 -> Period.Month(YearMonth.from(date))
            else -> Period.Year(date.year)
        }
    }

    /** 周、月、年、自定义都有。 */
    val periods: Arb<Period> = arbitrary {
        if (Arb.int(0..3).bind() == 0) {
            val from = day("2025-01-01").plusDays(Arb.int(0..1000).bind().toLong())
            Period.Custom(from, from.plusDays(Arb.int(0..200).bind().toLong()))
        } else {
            stepped.bind()
        }
    }

    /** 时间段附近的“今天”：有时在之前，有时在中间，有时在之后。 */
    fun todayNear(p: Period, offsetPercent: Int): LocalDate =
        p.start.plusDays((ChronoUnit.DAYS.between(p.start, p.endInclusive) + 1) * offsetPercent / 100)

    fun within(entries: List<StatEntry>, from: LocalDate, to: LocalDate, type: EntryType, zone: ZoneId): List<StatEntry> =
        entries.filter { it.type == type && dateOf(it, zone) >= from && dateOf(it, zone) <= to }

    fun oracleAverage(entries: List<StatEntry>, p: Period, type: EntryType, today: LocalDate, zone: ZoneId): Long? {
        if (today < p.start) return null
        val last = minOf(today, p.endInclusive)
        val sum = within(entries, p.start, last, type, zone).sumOf { it.cnyCents }
        val n = if (p is Period.Year) {
            ChronoUnit.MONTHS.between(p.start, last.withDayOfMonth(1)) + 1
        } else {
            ChronoUnit.DAYS.between(p.start, last) + 1
        }
        return BigDecimal.valueOf(sum).divide(BigDecimal.valueOf(n), 0, RoundingMode.HALF_UP).toLong()
    }

    fun oracleComparison(entries: List<StatEntry>, p: Period, type: EntryType, today: LocalDate, zone: ZoneId): Comparison? {
        val (prevStart, prevEnd) = when (p) {
            is Period.Custom -> return null
            is Period.Week -> p.start.minusDays(7) to p.start.minusDays(1)
            is Period.Month -> p.start.minusMonths(1) to p.start.minusDays(1)
            is Period.Year -> p.start.minusYears(1) to p.start.minusDays(1)
        }
        if (today < p.start) return Comparison.None
        var currentEnd = p.endInclusive
        var spanEnd = prevEnd
        if (today <= p.endInclusive) {
            currentEnd = today
            spanEnd = minOf(prevStart.plusDays(ChronoUnit.DAYS.between(p.start, today)), prevEnd)
        }
        val before = within(entries, prevStart, spanEnd, type, zone)
        if (before.isEmpty()) return Comparison.None
        val diff = within(entries, p.start, currentEnd, type, zone).sumOf { it.cnyCents } - before.sumOf { it.cnyCents }
        return when {
            diff > 0 -> Comparison.Up(diff)
            diff < 0 -> Comparison.Down(-diff)
            else -> Comparison.Same
        }
    }
}
