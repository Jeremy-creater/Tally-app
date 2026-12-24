package app.tally.security

import android.os.SystemClock
import androidx.room.withTransaction
import app.tally.core.ledger.LedgerType
import app.tally.core.lock.BootTime
import app.tally.core.lock.PinHasher
import app.tally.data.meta.LedgerLockKeys
import app.tally.data.meta.LedgerRegistry
import app.tally.data.meta.MetaDatabase

/**
 * 投资账本密码（F22-7）：存在 meta.db 的 setting 表里，每本账本一组键 `ledgerLock.<id>.enabled|pinHash|lockout`
 * （见 [LedgerLockKeys]）。只存加盐哈希；输错计数和等待按 F6-4，每本账本各一份，和应用锁也分开。
 * meta.db 不进整机备份，所以密码也不进；删账本、整机恢复时由 [app.tally.data.meta.LedgerRegistry] 在同一个事务里删掉。
 */
class LedgerPinStore(
    private val meta: MetaDatabase,
    private val hasher: PinHasher,
    private val registry: LedgerRegistry?,
    private val bootClock: () -> BootTime,
) {
    constructor(
        meta: MetaDatabase,
        hasher: PinHasher = PinHasher.default(),
        bootClock: () -> BootTime = { BootTime("", SystemClock.elapsedRealtime()) },
    ) : this(meta, hasher, null, bootClock)

    private val dao = meta.settingDao()

    /** 账本 [id] 的密码：设、试、关，规则和应用锁一样。 */
    fun forLedger(id: Long): LockSettingsRepository = LockSettingsRepository(meta, dao, keysFor(id), hasher, bootClock)

    /**
     * 开着密码的账本 id：开关是 "true" 且哈希格式正确（规则同 [LockSettingsRepository.isEnabled]）。
     * 带着登记表时只算活着的投资账本：没有对应账本的孤儿行、收支账本、正在删的都不算（行留着不删）。
     */
    suspend fun lockedIds(): Set<Long> {
        val ids = dao.all().mapNotNull { row -> LedgerLockKeys.idOf(row.key)?.takeIf { row.key == keysFor(it).enabled } }
        val live = registry?.list()?.filter { it.type == LedgerType.INVESTMENT }?.map { it.id }?.toSet()
        return ids.filter { (live == null || it in live) && forLedger(it).isEnabled() }.toSet()
    }

    suspend fun anyOn(): Boolean = lockedIds().isNotEmpty()

    /** 删掉账本 [id] 的三行（关掉它的密码）。 */
    suspend fun clear(id: Long) = meta.withTransaction { LedgerLockKeys.deleteFor(dao, id) }

    /** 删掉全部账本的密码（整机恢复后）。 */
    suspend fun clearAll() = meta.withTransaction { LedgerLockKeys.deleteAll(dao) }

    companion object {
        fun keysFor(id: Long) = LockKeys(
            enabled = LedgerLockKeys.of(id, LedgerLockKeys.ENABLED),
            pinHash = LedgerLockKeys.of(id, LedgerLockKeys.PIN_HASH),
            lockout = LedgerLockKeys.of(id, LedgerLockKeys.LOCKOUT),
        )
    }
}
