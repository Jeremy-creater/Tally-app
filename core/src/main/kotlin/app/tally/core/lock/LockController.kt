package app.tally.core.lock

enum class LockState { Locked, Unlocked }

/** 开关应用锁的结果。 */
enum class LockOutcome { Ok, PinRequired, MustUnlockFirst }

/**
 * 应用锁的状态机（纯逻辑，时间由调用方传入）。
 * - 开着锁时，App 启动（[onStart]）就是 Locked；只有 [unlock] 能解开。
 * - 已解锁时，切到后台再回来：离开超过 [timeoutMs]（正好 60 秒不算）或时钟倒退，就上锁。
 *   间隔从“最早一次进后台”算到“回到前台”；回到前台后清掉记录，连续回到前台不会拿旧记录再算。
 * - 关着锁时永远 Unlocked。打开要给出合法的密码哈希；锁着的时候不能关锁、也不能换密码。
 */
class LockController(enabled: Boolean, private val timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
    var enabled: Boolean = enabled
        private set
    var state: LockState = if (enabled) LockState.Locked else LockState.Unlocked
        private set

    private var backgroundAt: Long? = null

    fun onStart() {
        backgroundAt = null
        state = if (enabled) LockState.Locked else LockState.Unlocked
    }

    fun onBackground(now: Long) {
        if (backgroundAt == null) backgroundAt = now
    }

    fun onForeground(now: Long) {
        val since = backgroundAt
        backgroundAt = null
        if (!enabled || state == LockState.Locked || since == null) return
        val away = now - since
        if (away > timeoutMs || away < 0) state = LockState.Locked
    }

    fun unlock() {
        state = LockState.Unlocked
    }

    fun enable(pinHash: String?): LockOutcome {
        if (pinHash.isNullOrEmpty() || !PinHasher.isWellFormed(pinHash)) return LockOutcome.PinRequired
        if (enabled && state == LockState.Locked) return LockOutcome.MustUnlockFirst
        enabled = true
        state = LockState.Unlocked
        return LockOutcome.Ok
    }

    fun disable(): LockOutcome {
        if (enabled && state == LockState.Locked) return LockOutcome.MustUnlockFirst
        enabled = false
        state = LockState.Unlocked
        return LockOutcome.Ok
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 60_000L
    }
}
