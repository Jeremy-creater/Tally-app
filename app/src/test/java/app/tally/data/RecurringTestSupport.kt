package app.tally.data

import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.data.entity.EntryEntity
import app.tally.data.entity.RecurringRuleEntity
import app.tally.ui.UiFixture
import java.time.Instant
import java.time.LocalDate

/** 周期账测试共用（假数据）。时间一律按上海时区。 */
fun epochDay(date: String): Long = LocalDate.parse(date).toEpochDay()

fun clockAt(date: String): Long = LocalDate.parse(date).atTime(10, 0).atZone(UiFixture.zone).toInstant().toEpochMilli()

fun noonOf(date: String): Long = LocalDate.parse(date).atTime(12, 0).atZone(UiFixture.zone).toInstant().toEpochMilli()

val EntryEntity.day: String get() = Instant.ofEpochMilli(occurredAt).atZone(UiFixture.zone).toLocalDate().toString()

/** 直接写一行周期账（可以是过去的首次日期）。 */
suspend fun TallyDatabase.insertRule(
    start: String,
    frequency: Frequency = Frequency.MONTHLY,
    cents: Long = 300_000,
    currency: Currency = Currency.CNY,
    handled: String? = null,
    generated: String? = handled,
    paused: Boolean = false,
    note: String = "",
    category: String = "三餐",
): Long = recurringDao().insert(
    RecurringRuleEntity(
        type = EntryType.EXPENSE,
        categoryId = category(category).id,
        currency = currency,
        originalCents = cents,
        note = note,
        frequency = frequency,
        startDay = epochDay(start),
        handledThroughDay = handled?.let(::epochDay),
        lastGeneratedDay = generated?.let(::epochDay),
        paused = paused,
        createdAt = 1,
    ),
)

suspend fun TallyDatabase.rule(id: Long): RecurringRuleEntity = requireNotNull(recurringDao().getById(id))

/** 全部账的日期，从早到晚。 */
suspend fun TallyDatabase.entryDays(): List<String> = entryDao().getAll().map { it.day }.sorted()

fun TallyDatabase.sql(statement: String) = openHelper.writableDatabase.execSQL(statement)
