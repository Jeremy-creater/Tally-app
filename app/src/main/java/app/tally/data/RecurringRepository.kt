package app.tally.data

import android.database.SQLException
import androidx.room.withTransaction
import app.tally.core.entry.EntryError
import app.tally.core.entry.EntryResult
import app.tally.core.entry.ValidEntry
import app.tally.core.recurring.CatchUpPlanner
import app.tally.core.recurring.RecurrenceState
import app.tally.core.recurring.RecurringEntryFactory
import app.tally.core.recurring.RecurringTemplate
import app.tally.core.recurring.RuleDraft
import app.tally.core.recurring.RuleEdits
import app.tally.core.recurring.RuleError
import app.tally.core.recurring.RuleValidator
import app.tally.data.entity.EntryEntity
import app.tally.data.entity.RecurringRuleEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 一次补记的结果：记了几笔；哪些周期账因为缺汇率挂着；哪些没记成（已整条撤销，下次再试）。 */
data class CatchUpReport(val generated: Int = 0, val missingRate: Set<Long> = emptySet(), val failed: Set<Long> = emptySet())

/** 保存、暂停、恢复周期账的结果。不是 [Ok] 时数据库不变。 */
sealed interface RuleSaveResult {
    data class Ok(val id: Long) : RuleSaveResult
    data class Rejected(val error: RuleError) : RuleSaveResult
    data object NotFound : RuleSaveResult
    data object Failed : RuleSaveResult
}

/**
 * 周期账的读写和生成。规则和日期计算都在 core 的 recurring 包里。
 *
 * 一条周期账生成的账和它的游标总在同一个事务里写，事务里重新读这条周期账，所以同时调用几次也不会重复记。
 * 生成的账直接写表：不改“上次用的分类”。缺汇率（或折成 0 分）时一笔不记、游标不动，周期账列表里写明原因。
 */
class RecurringRepository(
    private val db: TallyDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** 周期账或游标可能变了（事务提交之后调用），用来重定闹钟。 */
    private val onRulesChanged: suspend () -> Unit = {},
) {
    private val dao get() = db.recurringDao()

    /** 把到期的记上。每条周期账一次最多 [CatchUpPlanner.MAX_PER_RUN] 期，各自独立：一条没记成不影响别的。 */
    suspend fun runCatchUp(): CatchUpReport {
        var generated = 0
        val missingRate = mutableSetOf<Long>()
        val failed = mutableSetOf<Long>()
        for (id in dao.getAll().map { it.id }) {
            try {
                val pass = db.withTransaction { dao.getById(id)?.let { recordDue(it) } } ?: continue
                generated += pass.generated
                when (pass.blocked) {
                    null -> Unit
                    is EntryError.MissingRate -> missingRate += id
                    else -> failed += id
                }
            } catch (e: SQLException) {
                failed += id
            }
        }
        onRulesChanged()
        return CatchUpReport(generated, missingRate, failed)
    }

    /**
     * 新建或修改。修改时先按旧内容把到期的全部记完，再换成新内容；暂停与否不变。
     * 存好后马上记新内容下已到期的（例如首次日期就是今天）。整件事在一个事务里。
     */
    suspend fun save(draft: RuleDraft): RuleSaveResult = write {
        val old = draft.id?.let { dao.getById(it) ?: return@write RuleSaveResult.NotFound }
        val today = today(clock, zone)
        val categories = db.categoryDao().getAll().map { it.toRef() }
        val previousStart = old?.let { LocalDate.ofEpochDay(it.startDay) }
        RuleValidator.check(draft, previousStart, today, categories)?.let { return@write RuleSaveResult.Rejected(it) }

        val id = if (old == null) {
            dao.insert(newRule(draft))
        } else {
            val caughtUp = recordAllDue(old)
            val state = RuleEdits.reschedule(caughtUp.state(), draft.frequency, draft.start, today)
            dao.update(caughtUp.with(draft.template).with(state))
            old.id
        }
        recordAllDue(requireNotNull(dao.getById(id)))
        RuleSaveResult.Ok(id)
    }

    /** 暂停。先把到期的全部记完，免得恢复时被当成暂停期间的跳过。 */
    suspend fun pause(id: Long): RuleSaveResult = write {
        val rule = dao.getById(id) ?: return@write RuleSaveResult.NotFound
        val caughtUp = recordAllDue(rule)
        dao.update(caughtUp.with(RuleEdits.pause(caughtUp.state())))
        RuleSaveResult.Ok(id)
    }

    /** 恢复：暂停期间的不补，今天到期的马上记。 */
    suspend fun resume(id: Long): RuleSaveResult = write {
        val rule = dao.getById(id) ?: return@write RuleSaveResult.NotFound
        val resumed = rule.with(RuleEdits.resume(rule.state(), today(clock, zone)))
        dao.update(resumed)
        recordAllDue(resumed)
        RuleSaveResult.Ok(id)
    }

    /** 删掉周期账；已经生成的账保留。 */
    suspend fun delete(id: Long) {
        dao.deleteById(id)
        onRulesChanged()
    }

    private suspend fun write(block: suspend () -> RuleSaveResult): RuleSaveResult {
        val result = try {
            db.withTransaction { block() }
        } catch (e: SQLException) {
            RuleSaveResult.Failed
        }
        if (result is RuleSaveResult.Ok) onRulesChanged()
        return result
    }

    private class Pass(val rule: RecurringRuleEntity, val generated: Int, val blocked: EntryError? = null)

    /** 记一批到期的账并前移游标。只在事务里调用。 */
    private suspend fun recordDue(rule: RecurringRuleEntity): Pass {
        val plan = CatchUpPlanner.plan(rule.state(), today(clock, zone))
        if (plan.due.isEmpty()) return Pass(rule, 0)
        val rates = SettingsRepository(db).rateTable()
        val entries = mutableListOf<ValidEntry>()
        for (day in plan.due) {
            when (val r = RecurringEntryFactory.create(rule.template(), day, rates, zone)) {
                is EntryResult.Ok -> entries += r.entry
                is EntryResult.Err -> return Pass(rule, 0, r.error)
            }
        }
        val createdAt = clock()
        for (e in entries) {
            db.entryDao().insert(
                EntryEntity(0, e.type, e.cnyCents, e.currency, e.originalCents, e.rateMicros, e.categoryId, e.occurredAt, e.note, createdAt),
            )
        }
        val updated = rule.with(plan.state)
        dao.update(updated)
        return Pass(updated, entries.size)
    }

    /** 一批一批记到没有到期的为止（或者缺汇率记不了），返回记完后的周期账。只在事务里调用。 */
    private suspend fun recordAllDue(rule: RecurringRuleEntity): RecurringRuleEntity {
        var pass = recordDue(rule)
        while (pass.generated > 0) pass = recordDue(pass.rule)
        return pass.rule
    }

    private fun newRule(draft: RuleDraft) = RecurringRuleEntity(
        type = draft.template.type,
        categoryId = draft.template.categoryId,
        currency = draft.template.currency,
        originalCents = draft.template.originalCents,
        note = draft.template.note,
        frequency = draft.frequency,
        startDay = draft.start.toEpochDay(),
        handledThroughDay = null,
        lastGeneratedDay = null,
        paused = false,
        createdAt = clock(),
    )
}

internal fun today(clock: () -> Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()

/** 数据库里的周期账 → 纯逻辑用的“什么时候记”。 */
internal fun RecurringRuleEntity.state() = RecurrenceState(
    frequency = frequency,
    start = LocalDate.ofEpochDay(startDay),
    handledThrough = handledThroughDay?.let(LocalDate::ofEpochDay),
    lastGenerated = lastGeneratedDay?.let(LocalDate::ofEpochDay),
    paused = paused,
)

internal fun RecurringRuleEntity.with(state: RecurrenceState) = copy(
    frequency = state.frequency,
    startDay = state.start.toEpochDay(),
    handledThroughDay = state.handledThrough?.toEpochDay(),
    lastGeneratedDay = state.lastGenerated?.toEpochDay(),
    paused = state.paused,
)

internal fun RecurringRuleEntity.template() = RecurringTemplate(type, categoryId, currency, originalCents, note)

private fun RecurringRuleEntity.with(template: RecurringTemplate) = copy(
    type = template.type,
    categoryId = template.categoryId,
    currency = template.currency,
    originalCents = template.originalCents,
    note = template.note,
)
