package app.tally.data

import android.database.SQLException
import androidx.room.withTransaction
import app.tally.core.entry.EntryDraft
import app.tally.core.entry.EntryError
import app.tally.core.entry.EntryResult
import app.tally.core.entry.EntryType
import app.tally.core.entry.EntryValidator
import app.tally.core.entry.ValidEntry
import app.tally.core.notify.CategoryGuess
import app.tally.core.notify.EntrySource
import app.tally.core.notify.Handling
import app.tally.core.notify.MerchantMemory
import app.tally.core.notify.NotificationIdentity
import app.tally.core.notify.Observation
import app.tally.core.notify.PaymentHandling
import app.tally.core.notify.PaymentRecognizer
import app.tally.core.notify.PossibleDuplicate
import app.tally.core.notify.Recognition
import app.tally.core.notify.RecordedEntry
import app.tally.core.notify.ScreenMemory
import app.tally.core.notify.ScreenRecognition
import app.tally.core.notify.ScreenRecognizer
import app.tally.core.notify.SeenChannel
import app.tally.core.notify.SeenDecision
import app.tally.core.notify.SeenPayment
import app.tally.data.entity.EntryEntity
import app.tally.data.entity.MerchantRuleEntity
import app.tally.data.entity.PendingPaymentEntity
import app.tally.data.entity.SeenNotificationEntity
import app.tally.data.entity.UnrecognizedNotificationEntity
import java.time.ZoneId
import java.util.UUID

/** 系统送来的一条通知（原样，不做修剪）。 */
data class IncomingNotification(
    val packageName: String,
    val title: String,
    val text: String,
    val whenMillis: Long,
    val postTime: Long,
)

/**
 * 一条通知或一屏页面的处理结果。[Off]、[Discarded]、[Failed] 都没有改数据库；
 * [AlreadySeen] 没有多出也没有改任何一笔（读屏开着时可能记下了“又看到一次”）。
 * [Updated]：给一笔待确认补上了商户名。
 */
enum class IngestResult { Off, Discarded, AlreadySeen, Pending, AutoEntered, Unrecognized, Updated, Failed }

/** 待确认的一笔。猜的分类、是否可能记过、是否信任都是读的时候现算的。 */
data class PendingItem(
    val id: Long,
    val type: EntryType,
    val cents: Long,
    val merchant: String,
    val occurredAt: Long,
    val categoryId: Long?,
    val possibleDuplicate: Boolean,
    val trusted: Boolean,
) {
    /** 能不能出现“信任此商户”。 */
    val canTrust: Boolean get() = type == EntryType.EXPENSE && merchant.isNotBlank()
}

/** 用户确认时的内容。[trust] 是勾选框现在的状态（不能信任的会忽略它）。 */
data class Confirmation(val categoryId: Long?, val cents: Long, val note: String, val trust: Boolean)

/** 确认的结果。不是 [Ok] 时数据库不变。 */
sealed interface ConfirmResult {
    data class Ok(val entryId: Long) : ConfirmResult
    data class Rejected(val error: EntryError) : ConfirmResult
    data object NotFound : ConfirmResult
    data object Failed : ConfirmResult
}

data class UnrecognizedNotification(val id: Long, val source: String, val title: String, val text: String, val postedAt: Long)

/**
 * 自动记账的读写。识别、去重身份、猜分类、能不能直接入账的规则都在 core 的 notify 包里。
 *
 * 通知身份和处理结果总在同一个事务里写：写失败就两样都没有，系统再送来时还能处理。
 * 身份记下后一直留着，所以确认、忽略、删掉之后同一条通知不会再冒出来。
 * 读屏开着时，通知和读屏共用一份“见过哪些付款”（设置 [SCREEN_RECENT_KEY]），同一笔只记一次。
 * 通知记的账直接写表：不改“上次用的分类”。丢弃的通知哪里都不写，也不打日志。
 */
class NotificationRepository(private val db: TallyDatabase, private val clock: () -> Long = System::currentTimeMillis) {
    private val dao get() = db.notificationDao()

    /** 开关只属于这台手机，默认关。关着时已经在待确认和没认出里的仍能处理。 */
    suspend fun isEnabled(): Boolean = db.settingDao().get(ENABLED_KEY) == "true"

    /** 从关到开时记下时间；本来就开着再存一次不改它。 */
    suspend fun setEnabled(enabled: Boolean) = db.withTransaction {
        if (enabled && !isEnabled()) db.settingDao().put(ENABLED_AT_KEY, clock().toString())
        db.settingDao().put(ENABLED_KEY, enabled.toString())
    }

    /** 开关是什么时候开启的；没记过时返回 null。 */
    suspend fun enabledAt(): Long? = db.settingDao().get(ENABLED_AT_KEY)?.toLongOrNull()

    /** 读屏记账的开关，和通知的开关互不影响，默认关。 */
    suspend fun isScreenEnabled(): Boolean = db.settingDao().get(SCREEN_ENABLED_KEY) == "true"

    /** 从关到开时记下时间；关掉时把“见过哪些付款”删掉（PRD F10-23）。 */
    suspend fun setScreenEnabled(enabled: Boolean) = db.withTransaction {
        if (enabled && !isScreenEnabled()) db.settingDao().put(SCREEN_ENABLED_AT_KEY, clock().toString())
        db.settingDao().put(SCREEN_ENABLED_KEY, enabled.toString())
        if (!enabled) db.settingDao().delete(SCREEN_RECENT_KEY)
    }

    suspend fun screenEnabledAt(): Long? = db.settingDao().get(SCREEN_ENABLED_AT_KEY)?.toLongOrNull()

    /** 处理读到的一屏文字（从上到下）。只有付款页面会在库里留下东西。 */
    suspend fun ingestScreen(packageName: String, nodes: List<String>, zone: ZoneId = ZoneId.systemDefault()): IngestResult {
        val recognition = ScreenRecognizer.recognize(packageName, nodes, zone)
        if (recognition == ScreenRecognition.Discard) return IngestResult.Discarded
        return try {
            db.withTransaction { recordScreen(packageName, recognition, zone) }
        } catch (e: SQLException) {
            IngestResult.Failed
        }
    }

    private suspend fun recordScreen(packageName: String, recognition: ScreenRecognition, zone: ZoneId): IngestResult {
        if (!isScreenEnabled()) return IngestResult.Off
        val now = clock()
        val observation = when (recognition) {
            is ScreenRecognition.BillDetail -> with(recognition) {
                Observation(SeenChannel.BILL_DETAIL, packageName, type, cents, merchant, paidAt)
            }
            is ScreenRecognition.PaymentSuccess -> with(recognition) {
                Observation(SeenChannel.SUCCESS_PAGE, packageName, type, cents, merchant, now)
            }
            is ScreenRecognition.Unrecognized -> return keepUnrecognizedPage(packageName, recognition.text, now)
            ScreenRecognition.Discard -> return IngestResult.Discarded
        }
        val identity = SCREEN_IDENTITY_PREFIX + UUID.randomUUID()
        return when (val decision = remember(observation, identity, zone)) {
            is SeenDecision.New -> {
                val seen = SeenNotificationEntity(identity, now, entryId = null)
                dao.insertSeenIfNew(seen)
                recordPayment(
                    seen,
                    Recognition.Payment(observation.type, observation.cents, observation.merchant),
                    observation.paidAt,
                    EntrySource.fromPackage(packageName),
                    mustConfirm = decision.seenEarlierToday,
                )
            }
            is SeenDecision.Paired -> fillMerchant(decision.payment, observation.merchant)
            is SeenDecision.Same -> fillMerchant(decision.payment, observation.merchant)
            SeenDecision.Ignored -> IngestResult.Discarded
        }
    }

    /** 认不出的成功页：同一应用、同样的文字只留一次，删掉或清空后也不再冒出来。 */
    private suspend fun keepUnrecognizedPage(packageName: String, text: String, now: Long): IngestResult {
        // 时间固定填 1：同样内容的页面不管什么时候看到，身份都一样
        val identity = SCREEN_PAGE_PREFIX + NotificationIdentity.key(packageName, SCREEN_PAGE_TITLE, text, 1, 1)
        if (dao.insertSeenIfNew(SeenNotificationEntity(identity, now, entryId = null)) == -1L) return IngestResult.AlreadySeen
        keepUnrecognized(packageName, SCREEN_PAGE_TITLE, text, now)
        return IngestResult.Unrecognized
    }

    private suspend fun keepUnrecognized(source: String, title: String, text: String, postedAt: Long) {
        dao.insertUnrecognized(UnrecognizedNotificationEntity(source = source, title = title, text = text, postedAt = postedAt))
        dao.trimUnrecognized(MAX_UNRECOGNIZED)
    }

    /** 在“见过哪些付款”里查一笔并记下；要在事务里调，和处理结果一起成败。 */
    private suspend fun remember(observation: Observation, link: String, zone: ZoneId): SeenDecision {
        val memory = ScreenMemory.decode(db.settingDao().get(SCREEN_RECENT_KEY).orEmpty())
        val result = memory.observe(observation, clock(), link, zone, screenEnabledAt() ?: 0)
        if (result.decision != SeenDecision.Ignored) db.settingDao().put(SCREEN_RECENT_KEY, result.memory.encode())
        return result.decision
    }

    private suspend fun fillMerchant(payment: SeenPayment, merchant: String): IngestResult =
        if (merchant.isNotBlank() && dao.fillPendingMerchant(payment.link, merchant) > 0) {
            IngestResult.Updated
        } else {
            IngestResult.AlreadySeen
        }

    suspend fun ingest(notification: IncomingNotification): IngestResult {
        val recognition = with(notification) { PaymentRecognizer.recognize(packageName, title, text) }
        if (recognition == Recognition.Discard) return IngestResult.Discarded
        return try {
            db.withTransaction { record(notification, recognition) }
        } catch (e: SQLException) {
            IngestResult.Failed
        }
    }

    private suspend fun record(n: IncomingNotification, recognition: Recognition): IngestResult {
        if (!isEnabled()) return IngestResult.Off
        val identity = NotificationIdentity.key(n.packageName, n.title, n.text, n.whenMillis, n.postTime)
        val seen = SeenNotificationEntity(identity, clock(), entryId = null)
        if (dao.insertSeenIfNew(seen) == -1L) return IngestResult.AlreadySeen
        if (recognition !is Recognition.Payment) {
            keepUnrecognized(n.packageName, n.title, n.text, n.postTime)
            return IngestResult.Unrecognized
        }
        val paidAt = NotificationIdentity.effectiveTime(n.whenMillis, n.postTime)
        // 身份查过了才进记忆：重复送来的同一条不会再配对一次
        if (isScreenEnabled()) {
            val observation = Observation(
                SeenChannel.NOTIFICATION, n.packageName, recognition.type, recognition.cents, recognition.merchant, paidAt,
            )
            val decision = remember(observation, identity, ZoneId.systemDefault())
            if (decision is SeenDecision.Paired) return fillMerchant(decision.payment, recognition.merchant)
        }
        return recordPayment(seen, recognition, paidAt, EntrySource.fromPackage(n.packageName))
    }

    private suspend fun recordPayment(
        seen: SeenNotificationEntity,
        payment: Recognition.Payment,
        occurredAt: Long,
        source: EntrySource?,
        mustConfirm: Boolean = false,
    ): IngestResult {
        val rule = ruleFor(payment.merchant, payment.type)
        val duplicate = PossibleDuplicate.isRecorded(payment.type, payment.cents, occurredAt, recordedNear(occurredAt))
        val handling = PaymentHandling.decide(payment.type, payment.merchant, rule?.trusted == true, duplicate)
        if (handling == Handling.AUTO_ENTER && rule != null && !mustConfirm) {
            val draft = draft(payment.type, payment.cents, rule.categoryId, occurredAt, payment.merchant)
            val result = validate(draft, suggested = rule.categoryId)
            if (result is EntryResult.Ok) {
                dao.putSeen(seen.copy(entryId = insert(result.entry, source)))
                return IngestResult.AutoEntered
            }
        }
        dao.insertPending(
            PendingPaymentEntity(
                identity = seen.identity,
                type = payment.type,
                cents = payment.cents,
                merchant = payment.merchant,
                occurredAt = occurredAt,
                createdAt = seen.seenAt,
                source = source,
            ),
        )
        return IngestResult.Pending
    }

    /** 待确认，最近的付款在前。 */
    suspend fun pending(): List<PendingItem> = db.withTransaction {
        val rows = dao.pending()
        val memories = dao.merchantRules().map { it.toMemory() }
        val categories = db.categoryDao().getAll().map { it.toNode() }
        rows.map { p ->
            PendingItem(
                id = p.id,
                type = p.type,
                cents = p.cents,
                merchant = p.merchant,
                occurredAt = p.occurredAt,
                categoryId = CategoryGuess.guess(p.type, p.merchant, memories, categories),
                possibleDuplicate = PossibleDuplicate.isRecorded(p.type, p.cents, p.occurredAt, recordedNear(p.occurredAt)),
                trusted = memories.any { it.trusted && it.merchant == p.merchant && it.type == p.type },
            )
        }
    }

    suspend fun pendingCount(): Int = dao.pendingCount()

    /** 确认一笔：记账、记住这个商户选的分类和是否信任、从待确认里拿掉。时间用通知的时间，币种是人民币。 */
    suspend fun confirm(id: Long, input: Confirmation): ConfirmResult = try {
        db.withTransaction { confirmInTransaction(id, input) }
    } catch (e: SQLException) {
        ConfirmResult.Failed
    }

    private suspend fun confirmInTransaction(id: Long, input: Confirmation): ConfirmResult {
        val p = dao.pendingById(id) ?: return ConfirmResult.NotFound
        val guess = CategoryGuess.guess(
            p.type,
            p.merchant,
            listOfNotNull(ruleFor(p.merchant, p.type)?.toMemory()),
            db.categoryDao().getAll().map { it.toNode() },
        )
        val draft = draft(p.type, input.cents, input.categoryId, p.occurredAt, input.note)
        val entry = when (val result = validate(draft, suggested = guess)) {
            is EntryResult.Ok -> result.entry
            is EntryResult.Err -> return ConfirmResult.Rejected(result.error)
        }
        val entryId = insert(entry, p.source)
        dao.putSeen(SeenNotificationEntity(p.identity, clock(), entryId))
        // 全是空格的商户名不记：记了的话备份检查通不过
        if (p.merchant.isNotBlank()) {
            val trusted = input.trust && p.type == EntryType.EXPENSE
            dao.putMerchantRule(MerchantRuleEntity(p.merchant, p.type, entry.categoryId, trusted))
        }
        dao.deletePending(id)
        return ConfirmResult.Ok(entryId)
    }

    /** 忽略一笔待确认；它已经不在时返回 false。 */
    suspend fun ignore(id: Long): Boolean = dao.deletePending(id) > 0

    suspend fun trustedMerchants(): List<MerchantMemory> = dao.merchantRules().filter { it.trusted }.map { it.toMemory() }

    suspend fun cancelTrust(merchant: String) = dao.untrust(merchant, EntryType.EXPENSE)

    /** 改一个商户的支出记到哪个分类，是否信任不变。不是支出分类时什么都不做。 */
    suspend fun setMerchantCategory(merchant: String, categoryId: Long) = db.withTransaction {
        if (db.categoryDao().getAll().any { it.id == categoryId && it.type == EntryType.EXPENSE }) {
            dao.setMerchantCategory(merchant, EntryType.EXPENSE, categoryId)
        }
    }

    /** 没认出的通知，最近的在前。 */
    suspend fun unrecognized(): List<UnrecognizedNotification> =
        dao.unrecognized().map { UnrecognizedNotification(it.id, it.source, it.title, it.text, it.postedAt) }

    suspend fun deleteUnrecognized(id: Long) = dao.deleteUnrecognized(id)

    private suspend fun ruleFor(merchant: String, type: EntryType): MerchantRuleEntity? =
        if (merchant.isEmpty()) null else dao.merchantRule(merchant, type)

    /** [at] 前后重复判断窗口内的账。 */
    private suspend fun recordedNear(at: Long): List<RecordedEntry> {
        val window = PossibleDuplicate.WINDOW_MILLIS
        val fromNotification = dao.notificationEntryIds().toSet()
        return db.entryDao().between(at - window, at + window + 1)
            .map { RecordedEntry(it.type, it.cnyCents, it.occurredAt, it.id in fromNotification) }
    }

    private fun draft(type: EntryType, cents: Long, categoryId: Long?, occurredAt: Long, note: String) =
        EntryDraft(type = type, amountCents = cents, categoryId = categoryId, occurredAt = occurredAt, note = note)

    private suspend fun validate(draft: EntryDraft, suggested: Long?): EntryResult = EntryValidator.validateSuggested(
        draft,
        db.categoryDao().getAll().map { it.toRef() },
        SettingsRepository(db).rateTable(),
        suggested,
    )

    private suspend fun insert(e: ValidEntry, source: EntrySource?): Long = db.entryDao().insert(
        EntryEntity(0, e.type, e.cnyCents, e.currency, e.originalCents, e.rateMicros, e.categoryId, e.occurredAt, e.note, clock(), source),
    )

    private fun MerchantRuleEntity.toMemory() = MerchantMemory(merchant, type, categoryId, trusted)

    companion object {
        const val ENABLED_KEY = "auto.enabled"
        const val ENABLED_AT_KEY = "auto.enabledAt"
        const val SCREEN_ENABLED_KEY = "auto.screen.enabled"
        const val SCREEN_ENABLED_AT_KEY = "auto.screen.enabledAt"
        const val SCREEN_RECENT_KEY = "auto.screen.recent"
        const val SCREEN_PAGE_TITLE = "付款页面"
        private const val SCREEN_IDENTITY_PREFIX = "screen:"
        private const val SCREEN_PAGE_PREFIX = "screen-page:"
        const val MAX_UNRECOGNIZED = 20
    }
}
