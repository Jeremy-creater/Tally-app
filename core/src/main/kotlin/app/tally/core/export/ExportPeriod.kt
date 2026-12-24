package app.tally.core.export

import java.time.LocalDate
import java.time.YearMonth

/** 导出页的范围选项。[dates] 给出起止日期（都含），“全部”没有限制返回 null；[fileName] 是保存时的默认文件名。 */
sealed interface ExportPeriod {
    fun dates(today: LocalDate): Pair<LocalDate, LocalDate>?
    fun fileName(today: LocalDate): String

    data object ThisMonth : ExportPeriod {
        override fun dates(today: LocalDate) = month(YearMonth.from(today))
        override fun fileName(today: LocalDate) = "tally-${YearMonth.from(today)}.csv"
    }

    data object LastMonth : ExportPeriod {
        override fun dates(today: LocalDate) = month(YearMonth.from(today).minusMonths(1))
        override fun fileName(today: LocalDate) = "tally-${YearMonth.from(today).minusMonths(1)}.csv"
    }

    data object All : ExportPeriod {
        override fun dates(today: LocalDate): Pair<LocalDate, LocalDate>? = null
        override fun fileName(today: LocalDate) = "tally-all-$today.csv"
    }

    data class Custom(val from: LocalDate, val to: LocalDate) : ExportPeriod {
        override fun dates(today: LocalDate) = from to to
        override fun fileName(today: LocalDate) = "tally-${from}_$to.csv"
    }
}

private fun month(m: YearMonth): Pair<LocalDate, LocalDate> = m.atDay(1) to m.atEndOfMonth()
