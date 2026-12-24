package app.tally.core.lock

/** 当前账本的“账本密码”闸门状态（界面用）。Unlocked 带着被解开的账本 id。 */
sealed interface LedgerGate {
    data object Loading : LedgerGate
    data class Locked(val id: Long) : LedgerGate
    data class Unlocked(val id: Long) : LedgerGate
}

/** 只有闸门是 Unlocked 且解开的正是当前账本时才显示账本内容；Loading、Locked、解开的是别的账本都不显示。 */
fun ledgerContentVisible(currentId: Long, gate: LedgerGate): Boolean =
    gate is LedgerGate.Unlocked && gate.id == currentId

/**
 * 投资账本密码的闸门（纯逻辑，不带时间）。
 * - 开着锁的账本在 [load]、[onFreshLaunch]、每次 [enter] 后都是 Locked；只有 [unlock] 能解开那一本。
 * - 任何一次“切到后台→回到前台”都把所有开着锁的账本重新锁上，不管离开多久。
 * - 例外：App 打开自己的系统选择器前调 [markOwnLaunch]，紧接着的那一轮后台→前台不上锁。
 *   这个标记被下一个“不是 onBackground”的事件用掉（包括 [ownLaunchReturned]；但后台期间送回的结果不算，见它的说明）。
 * - 应用锁重新锁上时（[onAppRelocked]）开着锁的账本全部重新锁上，标记也作废。
 * - 关着锁的账本永远 Unlocked。从里面把锁打开（[setLocked] on）时这一本保持打开，直到下次进入。
 */
class LedgerLockGate {
    private val on = mutableSetOf<Long>()
    private val open = mutableSetOf<Long>()
    private var marker = false
    private var pendingBackground = false

    val lockedIds: Set<Long> get() = on.toSet()

    fun load(lockedIds: Set<Long>) {
        on.clear(); on += lockedIds
        open.clear()
        marker = false
        pendingBackground = false
    }

    fun onFreshLaunch() {
        open.clear()
        marker = false
        pendingBackground = false
    }

    fun enter(id: Long) {
        open -= id
        marker = false
    }

    fun onBackground() {
        pendingBackground = true
    }

    fun onForeground() {
        if (pendingBackground && !marker) open.clear()
        marker = false
        pendingBackground = false
    }

    fun markOwnLaunch() {
        marker = true
    }

    /**
     * 自家打开的选择器交回了结果（含取消、打不开）。还没离开时直接作废标记，下一轮后台→前台照常上锁；
     * 已经切到后台、还没回到前台时（安卓可能先送结果再发进程 ON_START）标记照样豁免这一轮，到 [onForeground] 才用掉。
     */
    fun ownLaunchReturned() {
        if (!pendingBackground) marker = false
    }

    /**
     * 应用锁真的重新锁上了（超时回来、全新打开）：开着锁的账本全部重新锁上，自家跳转的标记作废，
     * 不管标记在不在。后台记录不动（还没回到前台的那一轮照常由 [onForeground] 收尾）。
     */
    fun onAppRelocked() {
        open.clear()
        marker = false
    }

    fun unlock(id: Long) {
        if (id in on) open += id
        marker = false
    }

    fun setLocked(id: Long, on: Boolean) {
        if (on) {
            if (id !in this.on) { this.on += id; open += id }
        } else {
            this.on -= id; open -= id
        }
        marker = false
    }

    fun clearAll() {
        on.clear()
        open.clear()
        marker = false
    }

    fun state(id: Long): LockState = if (id !in on || id in open) LockState.Unlocked else LockState.Locked
}
