package app.tally.security

import android.os.SystemClock
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import app.tally.core.lock.BootTime
import app.tally.core.lock.LockoutPolicy
import app.tally.core.lock.LockoutState
import app.tally.core.lock.PinHasher
import app.tally.core.lock.PinPolicy
import app.tally.data.TallyDatabase
import app.tally.data.dao.SettingDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 一把密码锁的设置（应用锁，或某本投资账本的密码，见 [keys]），存在某个库的 setting 表里（db 和 dao 须来自同一个库：meta.db 或旧的 tally.db；备份不带走，见 BackupRepository）：
 * 下面是应用锁的三个键（[LockKeys.APP]）；投资账本密码是 `ledgerLock.<id>.*` 同样三个（见 [LedgerPinStore]）。
 * - `lock.pinHash`：密码的加盐哈希（[PinHasher] 的存储串），不存明文；
 * - `lock.enabled`：`"true"` 表示开着锁；
 * - `lock.lockout`：连续输错的次数和等待起点（[LockoutState] 的存储串），没输错过就没有这一行。
 * 两行都在、且哈希格式正确，才算开着锁。算哈希比较慢，放在后台线程。
 */
class LockSettingsRepository(
    private val db: RoomDatabase,
    private val dao: SettingDao,
    /** 用哪三个设置键：应用锁是 [LockKeys.APP]，投资账本密码用 [LedgerPinStore] 给的键。 */
    val keys: LockKeys,
    private val hasher: PinHasher = PinHasher.default(),
    private val bootClock: () -> BootTime = { BootTime("", SystemClock.elapsedRealtime()) },
) {
    /** 应用锁：用 `lock.*` 三个键。 */
    constructor(
        db: RoomDatabase,
        dao: SettingDao,
        hasher: PinHasher = PinHasher.default(),
        bootClock: () -> BootTime = { BootTime("", SystemClock.elapsedRealtime()) },
    ) : this(db, dao, LockKeys.APP, hasher, bootClock)

    /** 旧的用法：锁设置放在这本账本库自己的 setting 表里。 */
    constructor(
        db: TallyDatabase,
        hasher: PinHasher = PinHasher.default(),
        bootClock: () -> BootTime = { BootTime("", SystemClock.elapsedRealtime()) },
    ) : this(db, db.settingDao(), hasher, bootClock)

    /** 设密码并打开锁，返回存下的哈希。密码必须是 6 位数字。 */
    suspend fun setPin(pin: String): String {
        require(PinPolicy.isValid(pin)) { "PIN must be ${PinPolicy.LENGTH} ASCII digits" }
        val hash = withContext(Dispatchers.Default) { hasher.hash(pin) }
        db.withTransaction {
            dao.put(keys.pinHash, hash)
            dao.put(keys.enabled, "true")
            dao.delete(keys.lockout)
        }
        return hash
    }

    /** 只核对密码，不计次数也不管等待；解锁一律走 [attemptPin]。 */
    suspend fun verifyPin(pin: String): Boolean {
        val hash = pinHash() ?: return false
        return withContext(Dispatchers.Default) { hasher.verify(pin, hash) }
    }

    /**
     * 解锁时试一次密码。先在一个事务里查等待并记上这一次，再做慢的哈希校验：
     * 同时试很多次、或校验中途杀掉 App，都绕不过计数。通过后清零。
     */
    suspend fun attemptPin(pin: String): PinAttempt {
        val waiting = db.withTransaction {
            val now = bootClock()
            val state = readLockout(now)
            val counted = LockoutPolicy.tryAttempt(state, now)
            if (counted != null) dao.put(keys.lockout, counted.encode())
            if (counted == null) LockoutPolicy.remainingMs(state, now) else null
        }
        if (waiting != null) return PinAttempt.Waiting(waiting)
        if (!verifyPin(pin)) return PinAttempt.Wrong
        clearLockout()
        return PinAttempt.Accepted
    }

    suspend fun failureCount(): Int = LockoutState.decode(dao.get(keys.lockout)).failures

    /** 还要等多少毫秒才能再试密码；0 表示现在就能试。 */
    suspend fun lockoutRemainingMs(): Long = db.withTransaction {
        val now = bootClock()
        LockoutPolicy.remainingMs(readLockout(now), now)
    }

    /** 身份验证通过（密码或指纹）后重新计数。 */
    suspend fun clearLockout() = dao.delete(keys.lockout)

    /** 读出状态；发现手机重启过就把新的起点存下来。要在事务里调用。 */
    private suspend fun readLockout(now: BootTime): LockoutState {
        val stored = LockoutState.decode(dao.get(keys.lockout))
        return LockoutPolicy.observe(stored, now).also { if (it != stored) dao.put(keys.lockout, it.encode()) }
    }

    suspend fun isEnabled(): Boolean = dao.get(keys.enabled) == "true" && pinHash() != null

    /** 关锁：删掉开关和密码哈希。 */
    suspend fun disable() = db.withTransaction {
        dao.delete(keys.enabled)
        dao.delete(keys.pinHash)
        dao.delete(keys.lockout)
    }

    private suspend fun pinHash(): String? = dao.get(keys.pinHash)?.takeIf(PinHasher::isWellFormed)

    companion object {
        const val KEY_ENABLED = "lock.enabled"
        const val KEY_PIN_HASH = "lock.pinHash"
        const val KEY_LOCKOUT = "lock.lockout"

        /** 应用锁用到的全部设置键。 */
        val KEYS = listOf(KEY_ENABLED, KEY_PIN_HASH, KEY_LOCKOUT)
    }
}

/** 一把锁用到的三个设置键：开关、密码哈希、输错计数。 */
data class LockKeys(val enabled: String, val pinHash: String, val lockout: String) {
    val all: List<String> get() = listOf(enabled, pinHash, lockout)

    companion object {
        /** 应用锁的键。 */
        val APP = LockKeys(LockSettingsRepository.KEY_ENABLED, LockSettingsRepository.KEY_PIN_HASH, LockSettingsRepository.KEY_LOCKOUT)
    }
}

sealed interface PinAttempt {
    data object Accepted : PinAttempt
    data object Wrong : PinAttempt
    data class Waiting(val remainingMs: Long) : PinAttempt
}
