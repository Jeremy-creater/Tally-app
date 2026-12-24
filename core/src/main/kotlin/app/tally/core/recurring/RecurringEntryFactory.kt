package app.tally.core.recurring

import app.tally.core.entry.EntryError
import app.tally.core.entry.EntryResult
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.core.money.FxConverter
import app.tally.core.money.MoneyResult
import app.tally.core.money.RateTable
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 周期账里要照抄到每一笔账上的内容。 */
data class RecurringTemplate(
    val type: EntryType,
    val categoryId: Long,
    val currency: Currency,
    val originalCents: Long,
    val note: String,
)

/**
 * 一个到期日变成一笔账：日期是到期日 12:00，汇率用传进来的（生成当时的）设置。
 * 不看分类是否隐藏：隐藏只影响手动记账时能不能选。缺汇率或折成 0 分时不出账。
 */
object RecurringEntryFactory {
    fun create(template: RecurringTemplate, due: LocalDate, rates: RateTable, zone: ZoneId): EntryResult {
        val rate = when (val r = rates.rate(template.currency)) {
            is MoneyResult.Ok -> r.value
            is MoneyResult.Err -> return EntryResult.Err(EntryError.MissingRate(template.currency))
        }
        val cnyCents = FxConverter.toCnyCents(template.originalCents, rate)
        if (cnyCents <= 0) return EntryResult.Err(EntryError.RoundsToZero)
        return EntryResult.Ok(
            ValidEntry(
                type = template.type,
                cnyCents = cnyCents,
                currency = template.currency,
                originalCents = template.originalCents,
                rateMicros = rate,
                categoryId = template.categoryId,
                occurredAt = due.atTime(NOON).atZone(zone).toInstant().toEpochMilli(),
                note = template.note,
                tags = emptySet(),
            ),
        )
    }

    private val NOON = LocalTime.of(12, 0)
}
