package app.tally.core.lock

/** 一个改手机时间影响不到的时刻：第几次开机，以及开机后过了多少毫秒（含休眠）。 */
data class BootTime(val bootId: String, val elapsedMs: Long)

/** 连续输错了几次，当前这一轮等待从哪次开机的什么时候算起。 */
data class LockoutState(val failures: Int = 0, val bootId: String = "", val startElapsedMs: Long = 0) {
    /** 存储串 `次数:起点:开机标识`。 */
    fun encode(): String = "$failures:$startElapsedMs:$bootId"

    companion object {
        /** 读不懂的内容当作没输错过：宁可少等一次，也不能把人永远锁在外面。 */
        fun decode(stored: String?): LockoutState {
            val f = stored?.split(':', limit = 3)?.takeIf { it.size == 3 } ?: return LockoutState()
            val failures = f[0].toIntOrNull()?.takeIf { it >= 0 } ?: return LockoutState()
            val start = f[1].toLongOrNull()?.takeIf { it >= 0 } ?: return LockoutState()
            return LockoutState(failures, f[2], start)
        }
    }
}

/**
 * 密码连续输错的等待规则（纯逻辑）：第 5 次错等 30 秒，第 6 次 1 分钟，第 7 次 5 分钟，第 8 次起 15 分钟。
 * 每次尝试在校验密码之前就计一次；校验通过后由调用方清零。等待中不接受尝试，也不加次数、不延长。
 * 换了一次开机（或开机后时间倒退）时，当前这一档从现在起重新计满。
 */
object LockoutPolicy {
    fun waitMs(failures: Int): Long = when {
        failures < 5 -> 0
        failures == 5 -> 30_000
        failures == 6 -> 60_000
        failures == 7 -> 300_000
        else -> 900_000
    }

    /** 按现在的时刻校正起点。返回值和传入的不同时要存下来，否则重启后的等待永远从头算。 */
    fun observe(state: LockoutState, now: BootTime): LockoutState =
        if (state.failures > 0 && (state.bootId != now.bootId || now.elapsedMs < state.startElapsedMs)) {
            state.copy(bootId = now.bootId, startElapsedMs = now.elapsedMs)
        } else {
            state
        }

    fun remainingMs(state: LockoutState, now: BootTime): Long {
        val s = observe(state, now)
        return (waitMs(s.failures) - (now.elapsedMs - s.startElapsedMs)).coerceAtLeast(0)
    }

    /** 现在能不能试一次：能则返回计上这一次后的状态，还在等待返回 null。 */
    fun tryAttempt(state: LockoutState, now: BootTime): LockoutState? {
        if (remainingMs(state, now) > 0) return null
        val failures = if (state.failures == Int.MAX_VALUE) state.failures else state.failures + 1
        return LockoutState(failures, now.bootId, now.elapsedMs)
    }
}
