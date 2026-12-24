package app.tally.ledger

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteException
import android.os.SystemClock
import android.util.Log
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import app.tally.core.backup.AppBackup
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.AppBackupIssue
import app.tally.core.backup.AppBackupValidation
import app.tally.core.backup.AppBackupValidator
import app.tally.core.backup.AutoBackupFailure
import app.tally.core.backup.AutoBackupSettings
import app.tally.core.backup.BackupLedger
import app.tally.core.backup.BackupSnapshot
import app.tally.core.backup.BackupValidation
import app.tally.core.backup.BackupValidator
import app.tally.core.backup.InvestBackup
import app.tally.core.backup.LegacyTarget
import app.tally.core.backup.OldLedger
import app.tally.core.backup.PlanLedger
import app.tally.core.backup.RestorePlanner
import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerList
import app.tally.core.ledger.LedgerName
import app.tally.core.ledger.LedgerNameResult
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerRef
import app.tally.core.ledger.LedgerSlot
import app.tally.core.ledger.LedgerType
import app.tally.core.ledger.TargetLedger
import app.tally.core.lock.BootTime
import app.tally.core.lock.PinHasher
import app.tally.data.DeviceState
import app.tally.data.TallyDatabase
import app.tally.data.markSeen
import app.tally.data.meta.Ledger
import app.tally.data.meta.LedgerCreateResult
import app.tally.data.meta.LedgerRegistry
import app.tally.data.meta.MetaDatabase
import app.tally.data.meta.NewLedgerRow
import app.tally.data.readCashbook
import app.tally.data.readDeviceState
import app.tally.data.readInvest
import app.tally.data.replaceCashbook
import app.tally.data.verifyCashbook
import app.tally.data.verifyDeviceState
import app.tally.data.verifyInvest
import app.tally.data.writeDeviceState
import app.tally.data.writeInvest
import app.tally.notify.TargetIntake
import app.tally.recurring.RecurringAutomation
import app.tally.security.AppLockObserver
import app.tally.security.LedgerLockObserver
import app.tally.security.LedgerPinStore
import app.tally.security.LockSettingsRepository
import app.tally.security.PinAttempt
import app.tally.security.androidBootClock
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 切换账本的结果。 */
sealed interface LedgerSwitchResult {
    data object Switched : LedgerSwitchResult

    /** 没有这本账本（或正在删），什么都没变。 */
    data object NotFound : LedgerSwitchResult
}

/**
 * 全 App 的账本中心：账本列表、当前账本、已打开的账本库、全 App 唯一的应用锁。
 * 正式运行（[open]）：账本登记表和应用锁在 meta.db，每本账本是自己的库文件（见 [fileName]）。
 * 单账本测试模式（[single]）：只有传进来的这一个库（id 1），锁也放在它里面（老测试的用法），不能新建和删除。
 *
 * 新建、切换、删除和 [withLedger] 都用同一把互斥锁一个个来：删除不会和别的操作交叉，
 * 同一本账本只会删成功一次，读的人要么拿到还开着的库，要么拿不到（null）。
 * 登记表是准的：启动时按登记表收拾磁盘（见 [open]）。
 * 整机备份和恢复（[backupAll]、[restoreAll]、[restoreLegacy]）全程持这把锁，期间通知、补记、切换都排在后面。
 */
class LedgerHub private constructor(
    /** 正式运行时的 meta.db；单账本测试模式下没有。 */
    val meta: MetaDatabase?,
    val clock: () -> Long,
    val zone: ZoneId,
    val pinHasher: PinHasher,
    first: LedgerContainer,
    val lockSettings: LockSettingsRepository,
    /** 投资账本密码（F22-7，存在 meta.db，不进备份）；单账本测试模式下没有。 */
    val ledgerPins: LedgerPinStore?,
    /** 正式运行时建库、删库文件；单账本测试模式下没有，库归调用方，hub 不关。 */
    private val store: Store?,
    opened: Map<Long, LedgerContainer>,
    ledgers: List<Ledger>,
    appContext: Context?,
    alarmZone: () -> ZoneId,
) {
    val registry: LedgerRegistry? = meta?.let(::LedgerRegistry)

    private val mutex = Mutex()

    /**
     * 周期账自动处理：全 App 一个，管全部收支账本（一个闹钟、一次补记、一条通知）。
     * 每本打开的账本都挂着它，那本的周期账一变就按全部收支账本重定闹钟。没有安卓环境（appContext 为 null）时没有。
     */
    val automation: RecurringAutomation? = appContext?.let { RecurringAutomation(it, this, clock, alarmZone) }

    /** 已经打开的账本（按 id）。只在 [mutex] 里改。 */
    private val open = LinkedHashMap(opened)

    init {
        open.values.forEach { it.automation = automation }
    }

    private val _current = MutableStateFlow(first)

    /** 当前账本。 */
    val current: StateFlow<LedgerContainer> = _current.asStateFlow()

    /** 应用锁；还有投资账本开着密码时不许关（F22：账本密码靠应用锁兜底）。 */
    val appLock = AppLockObserver(
        lockSettings,
        clock,
        ledgerLocksOn = { ledgerPins?.anyOn() == true },
        // 应用锁真的重新锁上（超时、全新打开）时，账本密码也全部重新锁上，不管有没有自家跳转的豁免
        onRelocked = { ledgerLock.onAppRelocked() },
    )

    /**
     * 投资账本密码的闸门（F22）：跟着当前账本走，注册在整个进程的生命周期上（见 MainActivity）。
     * 每次换当前账本之前先 [LedgerLockObserver.enter]，保证换过去的那一刻闸门已经是新账本的状态。
     */
    val ledgerLock = LedgerLockObserver(
        pins = ledgerPins,
        appPin = lockSettings,
        currentId = { _current.value.id },
        typeOf = { id -> live().firstOrNull { it.id == id }?.type },
    )

    private val _ledgerList = MutableStateFlow(ledgers)

    /** 全部账本（不含正在删的），按排序；新建、删除后跟着变。界面用它画“我的账本”和当前账本的名字、颜色。 */
    val ledgerList: StateFlow<List<Ledger>> = _ledgerList.asStateFlow()

    /** 能不能新建、管理账本：单账本测试模式下不能。 */
    val canManage: Boolean get() = registry != null

    /** 全部账本（不含正在删的），按排序。单账本测试模式下只有生活账本这一本。 */
    suspend fun ledgers(): List<Ledger> = mutex.withLock { live() }

    /**
     * 新建账本，排在最后，不切换过去（新建页自己再调 [switchTo]）。名字不行返回 [LedgerCreateResult.Rejected]，什么都不建。
     * 收支账本带默认分类；投资账本是同样结构的空库，设置 [KEY_BASE_CURRENCY] = [baseCurrency]（不传就是人民币）。
     * 建库文件失败时关掉已打开的库，把登记行和半个文件都删掉再抛出原来的异常，不留半成品；
     * 万一连登记行也没删掉，下次启动对账时会删。
     */
    suspend fun create(
        type: LedgerType,
        name: String,
        iconKey: String = LedgerDefaults.icon(type),
        colorKey: String = LedgerPalette.colors.first().key,
        baseCurrency: String? = null,
    ): LedgerCreateResult {
        val registry = checkNotNull(registry) { "单账本测试模式不能新建账本" }
        val store = checkNotNull(store)
        return mutex.withLock {
            val result = registry.create(type, name, iconKey, colorKey)
            if (result is LedgerCreateResult.Created) {
                try {
                    open[result.id] = store.create(result.id, type, baseCurrency ?: LedgerDefaults.baseCurrency).also { it.automation = automation }
                    _ledgerList.value = live()
                } catch (e: Throwable) {
                    open.remove(result.id)?.db?.close()
                    withContext(Dispatchers.IO) { store.delete(result.id) }
                    registry.delete(result.id)
                    throw e
                }
            }
            result
        }
    }

    /**
     * 改账本 [id] 的名字、图标、颜色（管理账本页的“保存”）。名字按 [LedgerName.validate] 检查（改成自己原名、换大小写都行）；
     * 名字、图标、颜色在一个事务里改：名字不行时什么都不改（图标、颜色也不改），返回哪里不行；中途写失败时也什么都不改，抛出异常。
     * 改完 [ledgerList] 马上更新，账本名按钮、面板和主色跟着变。
     * 没有这本账本（或正在删）返回 null。单账本测试模式下不能改。
     */
    suspend fun edit(id: Long, name: String, iconKey: String, colorKey: String): LedgerNameResult? {
        val registry = checkNotNull(registry) { "单账本测试模式不能改账本" }
        return mutex.withLock {
            if (live().none { it.id == id }) return@withLock null
            val checked = registry.edit(id, name, iconKey, colorKey)
            if (checked is LedgerNameResult.Ok) _ledgerList.value = live()
            checked
        }
    }

    /** 把账本 [id] 挪到第 [toIndex] 位（超出范围夹到两头），[ledgerList] 马上更新。没有这本返回 false。 */
    suspend fun move(id: Long, toIndex: Int): Boolean {
        val registry = checkNotNull(registry) { "单账本测试模式不能调整顺序" }
        return mutex.withLock {
            registry.move(id, toIndex).also { if (it) _ledgerList.value = live() }
        }
    }

    /** 切到 [id] 这本并记成“上次用的账本”；没有这本返回 [LedgerSwitchResult.NotFound]，什么都不变。 */
    suspend fun switchTo(id: Long): LedgerSwitchResult = mutex.withLock {
        val rows = live()
        val row = rows.firstOrNull { it.id == id } ?: return@withLock LedgerSwitchResult.NotFound
        val leaving = rows.firstOrNull { it.id == _current.value.id }
        val next = obtain(row).also { if (store != null) probe(it) }
        // 先让账本密码的闸门换成这本的状态，再换当前账本：换过去那一刻不会露出内容
        ledgerLock.enter(id)
        _current.value = next
        registry?.setLastUsed(id)
        listOfNotNull(leaving, row).lastOrNull { it.type == LedgerType.INVESTMENT }?.let { registry?.setLastInvestment(it.id) }
        LedgerSwitchResult.Switched
    }

    /**
     * 分享图片进来时记到哪本（F20-15）：当前是投资账本就是它；否则切到上次用过的投资账本，没记录就第一本。
     * 返回那本的 id；没有投资账本时什么都不变，返回 null。
     */
    suspend fun switchForShare(): Long? {
        val (id, isCurrent) = mutex.withLock {
            val invest = live().filter { it.type == LedgerType.INVESTMENT }
            val current = _current.value.id
            val last = registry?.lastInvestment()
            val row = invest.firstOrNull { it.id == current } ?: invest.firstOrNull { it.id == last } ?: invest.firstOrNull()
            (row ?: return null).id to (row.id == current)
        }
        // 分享进来也算一次进入：当前就是这本时也重新锁上
        if (isCurrent) ledgerLock.enter(id)
        return if (isCurrent || switchTo(id) == LedgerSwitchResult.Switched) id else null
    }

    /**
     * 切到“自动记账和小部件记到”的那本（[TargetLedger.resolve]：存下的那本，不行就排第一的收支账本），
     * 返回它的 id；一本收支账本都没有时什么都不变，返回 null。
     */
    suspend fun switchToTarget(): Long? {
        val id = targetId() ?: return null
        return if (switchTo(id) == LedgerSwitchResult.Switched) id else null
    }

    /**
     * 把“自动记账和小部件记到”设成 [id]（存进 meta.db 的 [LedgerRegistry.KEY_TARGET]）。
     * 只能选还在的收支账本；不是（或单账本测试模式）返回 false，什么都不改。下一条通知就按新的记。
     */
    suspend fun setTarget(id: Long): Boolean {
        val registry = registry ?: return false
        return mutex.withLock {
            val ok = live().any { it.id == id && it.type == LedgerType.CASHBOOK }
            if (ok) registry.setTarget(id)
            ok
        }
    }

    /** 现在“自动记账和小部件记到”的那本的 id（[TargetLedger.resolve]）；一本收支账本都没有时是 null。 */
    suspend fun targetId(): Long? = mutex.withLock { resolveTarget() }

    /** 最近一次整机备份写成功的时间（毫秒）；从没备份过是 null（PRD F21）。 */
    suspend fun lastBackupAt(): Long? = registry?.lastBackupAt()

    /** 整机备份文件写成功之后调用：记下现在的时间（PRD F21-1）。 */
    suspend fun markBackedUp() {
        registry?.setLastBackupAt(clock())
    }

    /** 自动备份的设置（F21-8～F21-12）；单账本测试模式下永远是“没开”。 */
    suspend fun autoBackupSettings(): AutoBackupSettings = registry?.autoBackupSettings() ?: AutoBackupSettings()

    /** 选了（或换了）自动备份的文件夹：记下 [uri]，清掉上次自动备份时间和失败原因。单账本测试模式下不做。 */
    suspend fun setAutoFolder(uri: String) {
        registry?.setAutoFolder(uri)
    }

    /** 关掉自动备份：三个设置全部删掉（F21-12）。单账本测试模式下不做。 */
    suspend fun disableAutoBackup() {
        registry?.disableAutoBackup()
    }

    /**
     * 自动备份写成功：自动备份时间和“上次备份”（F21-1）都记成 [at]，清掉失败原因；已经关掉时只记“上次备份”。
     * 给了 [expectedFolder] 而文件夹已经换掉时，也只记“上次备份”。
     */
    suspend fun markAutoBackedUp(at: Long, expectedFolder: String? = null) {
        registry?.markAutoBackedUp(at, expectedFolder)
    }

    /** 自动备份失败：记下 [at] 和原因 [reason]（F21-11），时间都不动；已经关掉、或给了 [expectedFolder] 而文件夹已经换掉时不记。 */
    suspend fun markAutoFailed(at: Long, reason: AutoBackupFailure, expectedFolder: String? = null) {
        registry?.markAutoFailed(at, reason, expectedFolder)
    }

    /**
     * “自动记账和小部件记到”的那本（没打开就打开），给自动记账页用；一本收支账本都没有时是 null。
     * 打开时检查一遍，读不出来的话 [LedgerContainer.damaged] 为 true，页面就不读它。
     * 拿到之后那本仍可能被删，后台写入请用 [withTarget]。
     */
    suspend fun targetContainer(): LedgerContainer? = mutex.withLock {
        val id = resolveTarget() ?: return@withLock null
        obtain(live().single { it.id == id }).also { if (store != null) probe(it) }
    }

    /**
     * 在“自动记账和小部件记到”的那本上做 [block]（每次现选，所以改了目标下一次就生效）；做完之前那本不会被删。
     * 一本收支账本都没有时不做，返回 null。[block] 里不能再调 hub 的方法。
     */
    suspend fun <T> withTarget(block: suspend (LedgerContainer) -> T): T? = mutex.withLock {
        val id = resolveTarget() ?: return@withLock null
        block(obtain(live().single { it.id == id }))
    }

    /** 监听服务收到的通知从这里进：记到“自动记账和小部件记到”的那本（见 [TargetIntake]）。 */
    val targetIntake = TargetIntake { handle -> withTarget { handle(it.notificationIntake) } }

    private suspend fun resolveTarget(): Long? =
        TargetLedger.resolve(registry?.target(), live().map { LedgerRef(it.id, it.type, it.sortOrder) })

    /**
     * 删掉一本账本（决策 C、I）：只剩一本不能删（[LedgerDeleteResult.LastLedger]），没有这本返回 NotFound。
     * 这本开着账本密码（F22，只看存下的设置，不看闸门开没开）时要给对 [pin]：没给返回 PinRequired（不计次数），
     * 不对返回 WrongPin（计一次），等待中返回 Waiting；这三种什么都不删。这些检查排在 NotFound / LastLedger 之后。
     * 删的是当前账本就先切到紧随其后的一本（它是最后一本则前一本）。顺序：登记行标“正在删” → 关库 →
     * 删库文件（含 -wal/-shm/-journal）→ 删登记行；中途断掉，下次启动对账时做完。应用锁不受影响。
     */
    suspend fun delete(id: Long, pin: String? = null): LedgerDeleteResult {
        val result = deleteLocked(id, pin)
        // 删掉的账本可能带着最早的周期账：按剩下的收支账本重定闹钟（要在锁外）
        if (result is LedgerDeleteResult.Deleted) automation?.reschedule()
        return result
    }

    private suspend fun deleteLocked(id: Long, pin: String?): LedgerDeleteResult = mutex.withLock {
        val registry = registry ?: return@withLock if (id == current.value.id) LedgerDeleteResult.LastLedger else LedgerDeleteResult.NotFound
        val before = live()
        val list = LedgerList.of(before.map { LedgerSlot(it.id, it.sortOrder) })
        val result = list.delete(id)
        if (result !is LedgerDeleteResult.Deleted) return@withLock result
        pinRefusal(id, pin)?.let { return@withLock it }
        // 要在删之前的列表上算删完停在哪本
        val next = list.afterDelete(current.value.id, id)
        registry.markDeleting(id)
        if (next != current.value.id) {
            val container = obtain(before.single { it.id == next }).also { probe(it) }
            ledgerLock.enter(next)
            _current.value = container
        }
        registry.setLastUsed(next)
        open.remove(id)?.db?.close()
        withContext(Dispatchers.IO) { checkNotNull(store).delete(id) }
        registry.delete(id)
        ledgerLock.forget(id)
        _ledgerList.value = live()
        result
    }

    /** 删开着账本密码的那本之前核对 [pin]（每本自己的错误次数）；可以删返回 null。 */
    private suspend fun pinRefusal(id: Long, pin: String?): LedgerDeleteResult? {
        val repo = ledgerPins?.forLedger(id)?.takeIf { it.isEnabled() } ?: return null
        if (pin == null) return LedgerDeleteResult.PinRequired
        return when (val attempt = repo.attemptPin(pin)) {
            PinAttempt.Accepted -> null
            PinAttempt.Wrong -> LedgerDeleteResult.WrongPin
            is PinAttempt.Waiting -> LedgerDeleteResult.Waiting(attempt.remainingMs)
        }
    }

    /**
     * 在账本 [id] 上做 [block]（后台任务、目标账本用）：拿到时库一定开着，做完之前不会被删。
     * 没有这本（或已删）返回 null。[block] 里不能再调 hub 的方法（互斥锁不可重入）。
     */
    suspend fun <T> withLedger(id: Long, block: suspend (LedgerContainer) -> T): T? = mutex.withLock {
        val row = live().firstOrNull { it.id == id } ?: return@withLock null
        block(obtain(row))
    }

    /**
     * 在每本收支账本上（按排序，没打开的现在打开）做 [block]，收集结果；做完之前哪本都不会被删。投资账本跳过。
     * 给周期账的补记和闹钟用。[block] 里不能再调 hub 的方法（互斥锁不可重入），也不能触发重定闹钟。
     */
    internal suspend fun <T> eachCashbook(block: suspend (LedgerContainer) -> T): List<T> = mutex.withLock {
        live().filter { it.type == LedgerType.CASHBOOK }.map { block(obtain(it)) }
    }

    /** 账本 [id] 的库现在读不出来。没有这本返回 false。 */
    suspend fun isDamaged(id: Long): Boolean = withLedger(id) { probe(it); it.damaged } ?: false

    // ---------- 整机备份和恢复（M8） ----------

    /** 只给测试用：恢复走到每一步时调一次。提交之前它抛异常就当那一步出错；提交之后抛什么都不影响结果。 */
    internal var restoreHook: (suspend (RestoreStage) -> Unit)? = null

    /**
     * 全部账本的备份内容。整个过程持锁，每本账本在一个事务里读；任何一本读不出来（文件没了、坏了、版本太新）
     * 或内容通不过检查，整个备份失败并说出是哪一本，绝不生成缺账本的备份，也不碰那本的文件。
     */
    suspend fun backupAll(): HubBackup = mutex.withLock {
        val rows = live()
        val createdAt = clock()
        val ledgers = rows.map { row ->
            try {
                readForBackup(row, createdAt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Tally", "cannot back up ledger ${row.id}", e)
                return@withLock HubBackup.Failed(row.name)
            }
        }
        val lastUsed = registry?.lastUsed()?.takeIf { id -> rows.any { it.id == id } } ?: current.value.id
        val backup = AppBackup(createdAt = createdAt, ledgers = ledgers, lastUsedLedgerId = lastUsed, targetLedgerId = resolveTarget())
        when (val v = AppBackupValidator.validate(backup)) {
            AppBackupValidation.Ok -> HubBackup.Ok(backup)
            is AppBackupValidation.Invalid -> {
                Log.w("Tally", "backup does not pass validation: ${v.issue}")
                HubBackup.Failed(rows.firstOrNull { it.id == v.issue.ledgerId() }?.name)
            }
        }
    }

    private suspend fun readForBackup(row: Ledger, createdAt: Long): BackupLedger {
        // 文件没了的话，打开会悄悄建一个空库
        check(store == null || store.exists(row.id)) { "ledger ${row.id} has no database file" }
        val db = obtain(row).db
        return db.withTransaction {
            val check = db.openHelper.writableDatabase.query("PRAGMA quick_check").use { c -> if (c.moveToFirst()) c.getString(0) else null }
            check(check == "ok") { "ledger ${row.id} is damaged: $check" }
            val cashbook = if (row.type == LedgerType.CASHBOOK) db.readCashbook(createdAt) else null
            val invest = if (row.type == LedgerType.INVESTMENT) db.readInvest() else null
            BackupLedger(row.id, row.name, row.type, row.colorKey, row.iconKey, cashbook, invest)
        }
    }

    /** 恢复确认框要列的账本名；只读，什么都不写。读不出内容的文件给空的。 */
    suspend fun previewRestore(decoded: AppBackupDecodeResult): RestorePreview = mutex.withLock {
        val rows = live()
        when (decoded) {
            is AppBackupDecodeResult.Full -> RestorePreview(rows.map { it.name }, decoded.backup.ledgers.map { it.name }, null)
            is AppBackupDecodeResult.Legacy -> {
                val name = when (val target = legacyTarget(rows)) {
                    is LegacyTarget.Overwrite -> rows.single { it.id == target.id }.name
                    is LegacyTarget.Create -> target.name
                }
                RestorePreview(emptyList(), emptyList(), name)
            }
            else -> RestorePreview(emptyList(), emptyList(), null)
        }
    }

    /**
     * 整机恢复：手机上现有的全部账本换成备份里的，要么全换、要么一本不动。整个过程持同一把锁：
     * 暂存新账本的登记行 → 建库、写入、读回比对、关库 → meta.db 一个事务提交 → 落盘 → 切当前账本 → 删旧账本。
     * 应用锁不动，全部投资账本密码清掉（F22-7，和登记表同一个事务提交）；自动记账开关、没认出的通知和处理过的通知身份按 [RestorePlanner] 搬到新账本。
     * 提交前出错或取消：新建的文件和登记行删干净。提交后的步骤不再失败，没删完的留给下次启动对账。
     */
    suspend fun restoreAll(backup: AppBackup): HubRestore {
        if (AppBackupValidator.validate(backup) != AppBackupValidation.Ok) return HubRestore.Invalid
        if (registry == null) {
            val snapshot = backup.ledgers.singleOrNull()?.cashbook ?: return HubRestore.Unsupported
            return mutex.withLock { restoreInto(current.value, snapshot) }.also(::afterRestore)
        }
        return mutex.withLock { guarded { replaceEverything(registry, backup) } }.also(::afterRestore)
    }

    /**
     * 第 1～5 版的备份：只写进一本收支账本（[RestorePlanner.legacyTarget]），在它自己的一个事务里覆盖，别的账本不动。
     * 要新建时走和整机恢复一样的暂存和提交，不删任何账本，当前账本和自动记账目标不变。
     */
    suspend fun restoreLegacy(snapshot: BackupSnapshot): HubRestore {
        if (BackupValidator.validate(snapshot) != BackupValidation.Ok) return HubRestore.Invalid
        if (registry == null) return mutex.withLock { restoreInto(current.value, snapshot) }.also(::afterRestore)
        return mutex.withLock {
            guarded {
                val rows = live()
                // 通知记到的那本也要认得备份里待确认的账，不然同一条通知会再记一次
                val receiver = resolveTarget()
                val pending = pendingIdentities(listOf(snapshot))
                when (val target = legacyTarget(rows)) {
                    is LegacyTarget.Overwrite -> restoreInto(obtain(rows.single { it.id == target.id }), snapshot).also { result ->
                        if (result == HubRestore.Ok) clearLedgerLocksAfterOverwrite()
                        if (result == HubRestore.Ok && receiver != target.id) markSeenBestEffort(rows, receiver, pending)
                    }
                    is LegacyTarget.Create -> appendRestored(registry, rows, target.name, snapshot).also { result ->
                        if (result == HubRestore.Ok) markSeenBestEffort(rows, receiver, pending)
                    }
                }
            }
        }.also(::afterRestore)
    }

    /** 恢复成功后（已经出了锁）：补记全部收支账本并重定闹钟。 */
    private fun afterRestore(result: HubRestore) {
        if (result == HubRestore.Ok) automation?.catchUpInBackground(announceMissingRate = false)
    }

    private suspend fun guarded(block: suspend () -> HubRestore): HubRestore = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Tally", "restore failed", e)
        HubRestore.Failed
    }

    /** 在这本账本的一个事务里覆盖。这里不通知任何人：在锁里重定闹钟会卡死。 */
    private suspend fun restoreInto(ledger: LedgerContainer, snapshot: BackupSnapshot): HubRestore = guarded {
        ledger.db.replaceCashbook(snapshot)
        HubRestore.Ok
    }

    /**
     * 旧版备份覆盖收支账本成功以后（覆盖在那本自己的库里提交，不经过登记表）：清掉全部账本密码（F22-7）。
     * 清不掉也不算恢复失败（账目已经换好了）：密码还在，照样要输。
     */
    private suspend fun clearLedgerLocksAfterOverwrite() = withContext(NonCancellable) {
        bestEffort {
            ledgerPins?.clearAll()
            ledgerLock.clearAll()
        }
    }

    private fun legacyTarget(rows: List<Ledger>): LegacyTarget =
        RestorePlanner.legacyTarget(rows.map { PlanLedger(it.id, it.name, it.type) })

    private fun pendingIdentities(snapshots: List<BackupSnapshot>): Map<String, Long> =
        snapshots.flatMap { it.pendingPayments }.associate { it.identity to it.createdAt }

    private suspend fun markSeenBestEffort(rows: List<Ledger>, id: Long?, seen: Map<String, Long>) {
        val row = rows.firstOrNull { it.id == id } ?: return
        if (seen.isEmpty()) return
        // 恢复已经提交，这时取消也要记完
        withContext(NonCancellable) { bestEffort { obtain(row).db.markSeen(seen) } }
    }

    /**
     * 恢复前这本账本的本机状态。库没了或打不开时当作没有：它本来就要被整本换掉，
     * 不能因为一本坏账本就永远恢复不了。别的错误照常抛出（恢复失败）。
     */
    private suspend fun deviceState(row: Ledger): DeviceState {
        if (store != null && !store.exists(row.id)) return DeviceState()
        return try {
            obtain(row).db.readDeviceState()
        } catch (e: CancellationException) {
            // 它是 IllegalStateException 的子类：不能被下面当成“读不了”吞掉
            throw e
        } catch (e: SQLiteDatabaseLockedException) {
            // 一时被占着不等于坏了：这次恢复失败，再试一次就行
            throw e
        } catch (e: SQLiteException) {
            // 坏了、打不开、缺表缺列
            unreadable(row, e)
        } catch (e: IllegalStateException) {
            unreadable(row, e)
        }
    }

    private fun unreadable(row: Ledger, e: Exception): DeviceState {
        Log.w("Tally", "ledger ${row.id} cannot be read; its device state is not carried over", e)
        return DeviceState()
    }

    /** 恢复要新建的一本。 */
    private class Incoming(
        val row: NewLedgerRow,
        val cashbook: BackupSnapshot?,
        val invest: InvestBackup?,
        val device: DeviceState,
    )

    private suspend fun replaceEverything(registry: LedgerRegistry, backup: AppBackup): HubRestore {
        val old = live().filter { it.type == LedgerType.CASHBOOK }.map { it to deviceState(it) }
        val plan = RestorePlanner.localState(
            old.map { (row, state) -> OldLedger(row.id, row.name, row.type, state.auto, state.seen.keys, state.unrecognized) },
            resolveTarget(),
            backup,
        )
        // 身份记下的时间：手机上原来的优先，备份里待确认的账用它生成的时间
        val pending = pendingIdentities(backup.ledgers.mapNotNull { it.cashbook })
        val seenAt = HashMap(pending)
        old.forEach { (_, state) -> seenAt.putAll(state.seen) }
        val incoming = backup.ledgers.map { l ->
            val local = plan[l.id]
            val device = if (local == null) {
                DeviceState()
            } else {
                // 备份里所有收支账本的待确认身份，写进每一本新收支账本
                DeviceState(local.auto, (local.seen + pending.keys).associateWith { seenAt.getValue(it) }, local.unrecognized)
            }
            Incoming(NewLedgerRow(l.name, l.type, l.color, l.icon), l.cashbook, l.invest, device)
        }

        val (ids, replaced) = stageAndCommit(registry, incoming) { ids ->
            val newId = backup.ledgers.map { it.id }.zip(ids).toMap()
            registry.commitReplace(ids, newId.getValue(backup.lastUsedLedgerId), backup.targetLedgerId?.let(newId::getValue))
        }
        val lastUsed = ids[backup.ledgers.indexOfFirst { it.id == backup.lastUsedLedgerId }]
        withContext(NonCancellable) {
            // 提交时登记表已经在同一个事务里删掉了全部账本密码
            ledgerLock.clearAll()
            finishReplace(registry, lastUsed, replaced)
        }
        return HubRestore.Ok
    }

    private suspend fun appendRestored(registry: LedgerRegistry, rows: List<Ledger>, name: String, snapshot: BackupSnapshot): HubRestore {
        val pending = pendingIdentities(listOf(snapshot))
        val seen = HashMap(pending)
        rows.filter { it.type == LedgerType.CASHBOOK }.forEach { seen.putAll(deviceState(it).seen) }
        val seed = LedgerDefaults.seed
        val incoming = Incoming(NewLedgerRow(name, seed.type, seed.colorKey, seed.iconKey), snapshot, null, DeviceState(seen = seen))
        stageAndCommit(registry, listOf(incoming)) { ids -> registry.commitAppend(ids.single()) }
        withContext(NonCancellable) {
            // 提交时登记表已经在同一个事务里删掉了全部账本密码
            ledgerLock.clearAll()
            reached(RestoreStage.AfterCommit)
            if (checkpoint(checkNotNull(meta))) reached(RestoreStage.Checkpointed)
            bestEffort { _ledgerList.value = live() }
        }
        return HubRestore.Ok
    }

    /**
     * 暂存 [incoming]（登记行标“正在删”，之后才建库文件），逐本写好、读回比对、落盘、关库，再调 [commit]。
     * 提交之前任何一步出错或取消：删掉自己建的文件，再删暂存行，原样抛出。返回新 id 和 [commit] 的结果。
     */
    private suspend fun <T> stageAndCommit(
        registry: LedgerRegistry,
        incoming: List<Incoming>,
        commit: suspend (List<Long>) -> T,
    ): Pair<List<Long>, T> {
        val store = checkNotNull(store)
        var ids = emptyList<Long>()
        // 只有自己建过库文件的 id 才删文件：原来就在那里的东西一律不动
        val built = mutableSetOf<Long>()
        try {
            ids = registry.stage(incoming.map { it.row })
            reach(RestoreStage.RowsStaged)
            incoming.forEachIndexed { i, ledger ->
                val id = ids[i]
                check(!store.occupied(id)) { "something is already at the path of ledger $id" }
                built += id
                write(store, id, ledger, i + 1)
            }
            reach(RestoreStage.BeforeCommit)
            return ids to withContext(NonCancellable) { commit(ids) }
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                bestEffort {
                    // 只动还标着“正在删”的暂存行：万一提交其实已经落下了，新文件一个都不能删。读不了 meta.db 就什么都不删
                    val uncommitted = registry.markedForDeletion().toSet()
                    for (id in ids.filter { it in uncommitted }) {
                        bestEffort {
                            if (id in built) withContext(Dispatchers.IO) { store.delete(id) }
                            // 文件没删掉的话留着行，下次启动对账接着删
                            if (id !in built || !store.exists(id)) registry.discard(id)
                        }
                    }
                }
            }
            throw e
        }
    }

    private suspend fun write(store: Store, id: Long, ledger: Incoming, n: Int) {
        // 同名的 -wal/-shm 残留会弄坏新库
        withContext(Dispatchers.IO) { store.delete(id) }
        val db = withContext(Dispatchers.IO) { store.database(id, seed = false) }
        try {
            withContext(Dispatchers.IO) { db.openHelper.writableDatabase }
            reach(RestoreStage.FileCreated(n))
            db.withTransaction {
                ledger.cashbook?.let { db.replaceCashbook(it) }
                ledger.invest?.let { db.writeInvest(it) }
                db.writeDeviceState(ledger.device)
            }
            reach(RestoreStage.LedgerWritten(n))
            ledger.cashbook?.let { db.verifyCashbook(it) }
            ledger.invest?.let { db.verifyInvest(it) }
            db.verifyDeviceState(ledger.device)
            check(checkpoint(db)) { "ledger $id did not reach the disk" }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { db.close() }
        }
    }

    /** 整机恢复提交以后：落盘、切到新账本、关掉并删掉旧账本。哪一步出错都不回头。 */
    private suspend fun finishReplace(registry: LedgerRegistry, lastUsed: Long, replaced: List<Long>) {
        val store = checkNotNull(store)
        reached(RestoreStage.AfterCommit)
        // 提交没落到 meta.db 本体上（掉电可能丢）之前，旧文件一个都不删
        val durable = checkpoint(checkNotNull(meta))
        if (durable) reached(RestoreStage.Checkpointed)
        bestEffort {
            val rows = live()
            val container = obtain(rows.single { it.id == lastUsed })
            probe(container)
            _ledgerList.value = rows
            ledgerLock.enter(container.id)
            _current.value = container
        }
        reached(RestoreStage.Switched)
        replaced.forEach { id -> bestEffort { open.remove(id)?.db?.close() } }
        if (!durable) return
        replaced.forEachIndexed { i, id ->
            bestEffort {
                withContext(Dispatchers.IO) { store.delete(id) }
                if (!store.exists(id)) registry.discard(id)
            }
            reached(RestoreStage.OldDeleted(i + 1))
        }
    }

    /** 把 WAL 里的内容全部收进库文件并同步到磁盘；被别的读者挡住时返回 false。 */
    private suspend fun checkpoint(db: RoomDatabase): Boolean = try {
        withContext(Dispatchers.IO) {
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { c ->
                c.moveToFirst() && c.getInt(0) == 0 && c.getInt(1) == c.getInt(2)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Tally", "checkpoint failed", e)
        false
    }

    /** 提交之前的一步：测试钩子抛异常就当这一步出错；已经取消的到此为止。 */
    private suspend fun reach(stage: RestoreStage) {
        restoreHook?.invoke(stage)
        currentCoroutineContext().ensureActive()
    }

    /** 提交之后的一步：只是通知测试，抛什么都不理。 */
    private suspend fun reached(stage: RestoreStage) = bestEffort { restoreHook?.invoke(stage) }

    private suspend fun bestEffort(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            Log.w("Tally", "restore housekeeping step failed", e)
        }
    }

    private fun AppBackupIssue.ledgerId(): Long? = when (this) {
        is AppBackupIssue.DuplicateLedgerId -> ledgerId
        is AppBackupIssue.BadLedgerName -> ledgerId
        is AppBackupIssue.DuplicateLedgerName -> ledgerId
        is AppBackupIssue.ContentMismatch -> ledgerId
        is AppBackupIssue.Cashbook -> ledgerId
        is AppBackupIssue.InvalidId -> ledgerId
        is AppBackupIssue.DuplicateId -> ledgerId
        is AppBackupIssue.Dangling -> ledgerId
        is AppBackupIssue.Oversell -> ledgerId
        is AppBackupIssue.OutOfRange -> ledgerId
        is AppBackupIssue.GrossMismatch -> ledgerId
        is AppBackupIssue.UnknownCurrency -> ledgerId
        is AppBackupIssue.SameCurrencyExchange -> ledgerId
        AppBackupIssue.NoLedgers, is AppBackupIssue.BadTarget, is AppBackupIssue.BadLastUsed -> null
    }

    /** 关掉 hub 自己打开的库（单账本测试模式下库归调用方，不关）。 */
    fun close() {
        if (store == null) return
        open.values.forEach { it.db.close() }
        open.clear()
        meta?.close()
    }

    private suspend fun live(): List<Ledger> = registry?.list() ?: listOf(seedRow())

    private suspend fun obtain(row: Ledger): LedgerContainer =
        open[row.id] ?: withContext(Dispatchers.IO) { checkNotNull(store).build(row.id, row.type) }.also {
            it.automation = automation
            open[row.id] = it
        }

    /** 账本库文件的建、删、查（正式运行时）。 */
    private class Store(
        private val context: Context,
        private val clock: () -> Long,
        private val zone: ZoneId,
        private val computeDispatcher: CoroutineDispatcher,
    ) {
        /** 打开（不存在就在第一次读写时新建）账本 [id] 的库。收支账本新建时写默认分类，投资账本不写。 */
        fun build(id: Long, type: LedgerType): LedgerContainer =
            LedgerContainer(id, database(id, seed = type == LedgerType.CASHBOOK), clock, zone, computeDispatcher)

        fun database(id: Long, seed: Boolean): TallyDatabase = TallyDatabase.builder(context, fileName(id), seed).build()

        /** 账本 [id] 的库文件位置上已经有东西（文件或别的什么）。 */
        fun occupied(id: Long): Boolean = context.getDatabasePath(fileName(id)).exists()

        /** 真正建出库文件；投资账本写上本位币。失败时关掉库再抛出。 */
        suspend fun create(id: Long, type: LedgerType, baseCurrency: String): LedgerContainer {
            val ledger = withContext(Dispatchers.IO) { build(id, type) }
            try {
                withContext(Dispatchers.IO) { ledger.db.openHelper.writableDatabase }
                if (type == LedgerType.INVESTMENT) ledger.db.settingDao().put(KEY_BASE_CURRENCY, baseCurrency)
            } catch (e: Throwable) {
                ledger.db.close()
                throw e
            }
            return ledger
        }

        /** 删掉账本 [id] 的库文件和 -wal/-shm/-journal（没有也不报错）。 */
        fun delete(id: Long) {
            context.deleteDatabase(fileName(id))
        }

        fun exists(id: Long): Boolean = context.getDatabasePath(fileName(id)).isFile

        /**
         * 不经过 Room 看一眼账本 [id] 的库里有没有 [KEY_BASE_CURRENCY]（投资账本才有），不写任何东西
         * （按读写方式打开，上次断电留下的 -wal 才能照常收进库里）。读不了（不是库、没有 setting 表）当作没有，返回 null。
         */
        fun baseCurrency(id: Long): String? = try {
            SQLiteDatabase.openDatabase(context.getDatabasePath(fileName(id)).path, null, SQLiteDatabase.OPEN_READWRITE) { /* 坏了也不删文件 */ }.use { db ->
                db.rawQuery("SELECT value FROM setting WHERE `key` = ?", arrayOf(KEY_BASE_CURRENCY)).use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }
        } catch (e: SQLiteException) {
            Log.w("Tally", "cannot read ledger $id while recovering it", e)
            null
        }

        /** 磁盘上 `ledger_<id>.db`（及其附属文件）的 id。生活账本的 tally.db 不算在内。 */
        fun ledgerFileIds(): Set<Long> {
            val dir = context.getDatabasePath(MetaDatabase.FILE_NAME).parentFile ?: return emptySet()
            return dir.list().orEmpty().mapNotNull { LEDGER_FILE.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() }.toSet()
        }
    }

    companion object {
        /** 单账本测试模式下的那一本：生活账本。 */
        private fun seedRow(): Ledger = LedgerDefaults.seed.let { Ledger(it.id, it.name, it.type, it.colorKey, it.iconKey, 0) }

        private val LEDGER_FILE = Regex("""ledger_(\d+)\.db(-journal|-wal|-shm)?""")

        /** 账本 id 对应的库文件名：生活账本（id 1）沿用老的 tally.db，其他是 `ledger_<id>.db`。 */
        fun fileName(id: Long): String = if (id == 1L) TallyDatabase.FILE_NAME else "ledger_$id.db"

        /** 单账本测试模式：只有 [db] 这一本，应用锁也在 [db] 里。 */
        fun single(
            db: TallyDatabase,
            clock: () -> Long = System::currentTimeMillis,
            zone: ZoneId = ZoneId.systemDefault(),
            pinHasher: PinHasher = PinHasher.default(),
            appContext: Context? = null,
            alarmZone: () -> ZoneId = { zone },
            bootClock: (() -> BootTime)? = null,
            computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
        ): LedgerHub {
            val ledger = LedgerContainer(1, db, clock, zone, computeDispatcher)
            val lock = LockSettingsRepository(db, pinHasher, resolveBootClock(bootClock, appContext))
            return LedgerHub(null, clock, zone, pinHasher, ledger, lock, ledgerPins = null, store = null, opened = mapOf(1L to ledger), ledgers = listOf(seedRow()), appContext = appContext, alarmZone = alarmZone)
        }

        /**
         * 打开账本库并检查一遍，结果记在 [LedgerContainer.damaged] 上：文件坏了现在起不删不换（见 KeepCorruptFiles），
         * 界面得先知道读不出来，不然一读就闪退。
         */
        private suspend fun probe(ledger: LedgerContainer) = withContext(Dispatchers.IO) {
            ledger.damaged = try {
                ledger.db.openHelper.writableDatabase.query("PRAGMA quick_check").use { c -> !(c.moveToFirst() && c.getString(0) == "ok") }
            } catch (e: SQLiteDatabaseLockedException) {
                // 一时被占着不等于坏了
                false
            } catch (e: Exception) {
                Log.w("Tally", "ledger ${ledger.id} cannot be read", e)
                true
            }
        }

        /** meta.db 里的标记：应用锁已经从 tally.db 搬过来了（值为 "1"）。 */
        const val KEY_LOCK_MIGRATED = "meta.lockMigrated"

        /** 投资账本自己库里的设置：记账本位币（如 "CNY"、"USD"）。 */
        const val KEY_BASE_CURRENCY = "invest.baseCurrency"

        /**
         * 正式运行：打开 meta.db，按登记表对账（见 [reconcile]），生活账本还在就把老版本留在 tally.db 里的应用锁
         * 搬到 meta.db（见 [moveLock]），再打开上次用的账本（不在了就排第一的）并记下它。
         * 生活账本删掉以后不再碰 tally.db：不新建、不搬锁。时钟、时区、哈希都可以换成测试用的。
         * meta.db 打不开或写不进时直接抛异常（tally.db 里的锁原样不动），不带着丢了的锁继续运行；下次启动再试。
         */
        fun open(
            context: Context,
            clock: () -> Long = System::currentTimeMillis,
            zone: ZoneId = ZoneId.systemDefault(),
            pinHasher: PinHasher = PinHasher.default(),
            alarmZone: () -> ZoneId = ZoneId::systemDefault,
            bootClock: (() -> BootTime)? = null,
            computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
        ): LedgerHub {
            val app = context.applicationContext
            val store = Store(app, clock, zone, computeDispatcher)
            val opened = LinkedHashMap<Long, LedgerContainer>()
            val meta = MetaDatabase.open(app)
            try {
                val registry = LedgerRegistry(meta)
                var ledgers = emptyList<Ledger>()
                val current = runBlocking {
                    reconcile(registry, store)
                    val live = registry.list()
                    live.firstOrNull { it.id == 1L }?.let { first ->
                        val ledger = store.build(1, first.type).also { opened[1] = it }
                        moveLock(from = ledger.db, to = meta)
                    }
                    val id = LedgerList.of(live.map { LedgerSlot(it.id, it.sortOrder) }).startup(registry.lastUsed())
                    registry.setLastUsed(id)
                    ledgers = live
                    opened.getOrPut(id) { store.build(id, live.single { it.id == id }.type) }.also { probe(it) }
                }
                val boot = resolveBootClock(bootClock, app)
                val lock = LockSettingsRepository(meta, meta.settingDao(), pinHasher, boot)
                val pins = LedgerPinStore(meta, pinHasher, registry, boot)
                return LedgerHub(meta, clock, zone, pinHasher, current, lock, pins, store, opened, ledgers, app, alarmZone)
            } catch (e: Throwable) {
                opened.values.forEach { it.db.close() }
                meta.close()
                throw e
            }
        }

        /**
         * 启动时让磁盘和登记表一致（决策 C、4、13、16、17）：
         * 1. 标了“正在删”的账本（含生活账本）：删库文件，再删登记行——把上次没删完的删完；
         * 2. 不是生活账本、登记着但库文件没了（新建或删除时断掉）：删登记行（最后一本正常账本留着，打开时重建空库）；
         * 3. 没有登记的 `ledger_<id>.db`：绝不删。正常操作不会留下这种文件（新建先写登记行，删除先删文件），
         *    出现了说明 meta.db 丢过——按 id 顺序登记回来（见 [LedgerRegistry.recover]），库里有本位币设置的是投资账本，否则是收支账本。
         *    只剩附属文件、没有库本身的 id 没有账可恢复，删掉附属文件。
         * 生活账本登记着但 tally.db 没了，照常打开（和新装一样建默认分类）；删掉的生活账本永远不会再写回登记表。
         * 第一步先读 meta.db，它打不开就在碰任何文件之前失败。
         */
        private suspend fun reconcile(registry: LedgerRegistry, store: Store) {
            for (id in registry.markedForDeletion()) {
                withContext(Dispatchers.IO) { store.delete(id) }
                registry.delete(id)
            }
            for (row in registry.list()) {
                if (row.id != 1L && !store.exists(row.id)) registry.delete(row.id)
            }
            val known = registry.list().map { it.id }.toSet()
            for (id in (store.ledgerFileIds() - known).sorted()) {
                if (!store.exists(id)) {
                    // 只剩附属文件（-wal/-shm/-journal）、没有库：没有账可恢复；留着它，将来同名新库打开时可能被它弄坏
                    withContext(Dispatchers.IO) { store.delete(id) }
                    continue
                }
                val type = if (withContext(Dispatchers.IO) { store.baseCurrency(id) } != null) LedgerType.INVESTMENT else LedgerType.CASHBOOK
                registry.recover(id, type)
            }
        }

        /**
         * 把应用锁从老的 tally.db 搬到 meta.db，中途在哪一步断掉都能在下次启动收拢，重复做也不会出错：
         * 调用前 meta.db 已经读过（[reconcile]），它打不开就不会走到这里。
         * 1. meta 里还没有 [KEY_LOCK_MIGRATED] 标记：在 meta 的一个事务里写入 tally.db 的 lock.* 行和标记；
         * 2. 标记已提交后，才删 tally.db 里的 lock.* 行。
         * 标记一旦写下，meta 里的锁就是准的，tally.db 里再出现的旧锁行（比如老备份留下的）只删不抄。
         */
        private suspend fun moveLock(from: TallyDatabase, to: MetaDatabase) {
            val old = from.settingDao()
            val new = to.settingDao()
            if (new.get(KEY_LOCK_MIGRATED) != "1") {
                val rows = LockSettingsRepository.KEYS.mapNotNull { key -> old.get(key)?.let { key to it } }
                to.withTransaction {
                    rows.forEach { (key, value) -> new.put(key, value) }
                    new.put(KEY_LOCK_MIGRATED, "1")
                }
            }
            // 锁已经在 meta 里了，这里只是扫尾：tally.db 坏了（文件留着不删）不能因此打不开 App
            try {
                from.withTransaction { LockSettingsRepository.KEYS.forEach { old.delete(it) } }
            } catch (e: SQLiteException) {
                Log.w("Tally", "cannot remove old lock rows", e)
            }
        }

        private fun resolveBootClock(bootClock: (() -> BootTime)?, context: Context?): () -> BootTime =
            bootClock ?: context?.let(::androidBootClock) ?: { BootTime("", SystemClock.elapsedRealtime()) }
    }
}
