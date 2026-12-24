package app.tally.security

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.tally.core.ledger.LedgerType
import app.tally.core.lock.LedgerGate
import app.tally.core.lock.LedgerLockGate
import app.tally.core.lock.LedgerPinSetup
import app.tally.core.lock.LedgerPinSetupResult
import app.tally.core.lock.LockState
import app.tally.core.lock.PinPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 密码连续输错 [failures] 次；还要等 [remainingMs] 毫秒才能再试（0 是现在就能试）。 */
data class PinWait(val failures: Int, val remainingMs: Long)

/** 设、改、关、重设账本密码的结果。 */
sealed interface LedgerPinOutcome {
    data object Done : LedgerPinOutcome

    /** 要核对的密码（账本密码，重设时是应用锁密码）不对或还在等待；什么都没改。 */
    data class BadPin(val attempt: PinAttempt) : LedgerPinOutcome

    /** 新密码不行（应用锁没开、不是 6 位数字、两次不一致、和应用锁密码相同）；什么都没改。 */
    data class Rejected(val reason: LedgerPinSetupResult) : LedgerPinOutcome
}

/**
 * 投资账本密码（F22）接到安卓上：包着 core 的 [LedgerLockGate] 和存密码的 [LedgerPinStore]，
 * 注册在整个进程的生命周期（ProcessLifecycleOwner）上，[gate] 是“当前账本”能不能显示。
 * - 没读设置之前是 [LedgerGate.Loading]（界面什么都不画）；读完后开着密码的账本一律先锁着。
 * - hub 每次换当前账本之前调 [enter]（切换、分享进来、删除后换本），[gate] 当场换成新账本的状态，
 *   所以界面不会在换过去的一瞬间看到“新账本 + 旧的 Unlocked”以外的组合（那个组合本来就不显示，见 ledgerContentVisible）。
 * - 进程每次切到后台再回来都重新上锁，不管多久；App 打开自己的系统选择器前调 [markOwnLaunch]，结果回来调 [ownLaunchReturned]。
 * - 只有账本密码能打开账本：应用锁（密码或指纹）解锁不碰这里，这里也没有指纹解锁。
 * hub 的切换可能在别的线程上调 [enter]，所以改闸门的地方都加了同一把锁。
 */
class LedgerLockObserver(
    private val pins: LedgerPinStore?,
    /** 应用锁的设置：开没开、和它的密码比对、忘记账本密码时核对它（计应用锁的错误次数）。 */
    private val appPin: LockSettingsRepository,
    private val currentId: () -> Long,
    /** 账本的类型；没有这本是 null。 */
    private val typeOf: suspend (Long) -> LedgerType?,
) : DefaultLifecycleObserver {
    private var core: LedgerLockGate? = null

    private val _gate = MutableStateFlow<LedgerGate>(LedgerGate.Loading)
    val gate: StateFlow<LedgerGate> = _gate.asStateFlow()

    /** 测试用：读设置之前先做这个（模拟读得很慢）。 */
    internal var beforeLoad: (suspend () -> Unit)? = null

    /** 读一次哪些账本开着密码；读完全部先锁着。重复调用不重读。 */
    suspend fun load() {
        if (core != null) return
        beforeLoad?.invoke()
        val ids = pins?.lockedIds().orEmpty()
        synchronized(this) {
            if (core == null) core = LedgerLockGate().also { it.load(ids) }
            publish()
        }
    }

    /** 主界面全新打开（不是转屏等重建）：开着密码的账本全部重新锁上。 */
    @Synchronized
    fun onFreshLaunch() {
        core?.onFreshLaunch()
        publish()
    }

    /** 当前账本要换成（或重新进入）[id]：在换之前调用，开着密码就锁上。 */
    @Synchronized
    fun enter(id: Long) {
        val c = core ?: return
        c.enter(id)
        publish(id)
    }

    @Synchronized
    override fun onStop(owner: LifecycleOwner) {
        core?.onBackground()
    }

    @Synchronized
    override fun onStart(owner: LifecycleOwner) {
        core?.onForeground()
        publish()
    }

    /** App 马上要打开自己的系统选择器（拍照、选图、选文件）：紧接着的那一轮后台→前台不上锁。 */
    @Synchronized
    fun markOwnLaunch() {
        core?.markOwnLaunch()
    }

    /** 选择器交回结果（含取消）或打不开时调用。 */
    @Synchronized
    fun ownLaunchReturned() {
        core?.ownLaunchReturned()
    }

    /** 应用锁真的重新锁上了（由 [AppLockObserver] 通知）：开着密码的账本全部重新锁上，自家跳转的豁免作废。 */
    @Synchronized
    fun onAppRelocked() {
        core?.onAppRelocked()
        publish()
    }

    /** 账本 [id] 已经删掉：闸门里不再记着它开着密码。 */
    @Synchronized
    fun forget(id: Long) {
        core?.setLocked(id, false)
        publish()
    }

    /** 整机恢复成功、全部账本密码已经清掉之后调用：哪本都不再锁着。 */
    @Synchronized
    fun clearAll() {
        core?.clearAll()
        publish()
    }

    /**
     * 用账本密码打开当前账本。错误次数和等待按 F6-4，每本账本各自计。
     * 当前账本没开密码时不核对、不计次数，返回 [PinAttempt.Wrong]（界面不会在这种时候问密码）。
     */
    suspend fun unlockWithPin(pin: String): PinAttempt {
        val c = core ?: return PinAttempt.Wrong
        val id = currentId()
        val repo = lockedRepo(id) ?: return PinAttempt.Wrong
        val result = repo.attemptPin(pin)
        synchronized(this) {
            if (result == PinAttempt.Accepted) c.unlock(id)
            publish()
        }
        return result
    }

    /**
     * 给投资账本 [id] 设密码（F22-2）。应用锁必须开着；不能和应用锁密码相同（不计应用锁的错误次数）。
     * 收支账本或没有这本：抛 [IllegalArgumentException]；已经开着密码：抛 [IllegalStateException]（改密码走 [change]）。
     * 刚设好时这一本保持打开，下次进入才要密码。
     */
    suspend fun enable(id: Long, pin: String, confirm: String): LedgerPinOutcome {
        require(typeOf(id) == LedgerType.INVESTMENT) { "only investment ledgers have a PIN: $id" }
        val store = checkNotNull(pins) { "single-ledger mode has no ledger PINs" }
        val repo = store.forLedger(id)
        check(!repo.isEnabled()) { "ledger $id already has a PIN" }
        val checked = validate(pin, confirm)
        if (checked != LedgerPinSetupResult.Ok) return LedgerPinOutcome.Rejected(checked)
        repo.setPin(pin)
        synchronized(this) {
            core?.setLocked(id, true)
            publish()
        }
        return LedgerPinOutcome.Done
    }

    /** 改密码：先核对现在的密码（计这本的错误次数），新密码的规则同 [enable]。成功后错误次数清零。 */
    suspend fun change(id: Long, current: String, new: String, confirm: String): LedgerPinOutcome {
        val repo = lockedRepo(id) ?: return LedgerPinOutcome.BadPin(PinAttempt.Wrong)
        val attempt = repo.attemptPin(current)
        if (attempt != PinAttempt.Accepted) return LedgerPinOutcome.BadPin(attempt)
        val checked = validate(new, confirm)
        if (checked != LedgerPinSetupResult.Ok) return LedgerPinOutcome.Rejected(checked)
        repo.setPin(new)
        return LedgerPinOutcome.Done
    }

    /** 关密码：先核对现在的密码（计这本的错误次数），对了就删掉这本的密码，以后不再问。 */
    suspend fun disable(id: Long, current: String): LedgerPinOutcome {
        val store = pins ?: return LedgerPinOutcome.BadPin(PinAttempt.Wrong)
        val repo = lockedRepo(id) ?: return LedgerPinOutcome.BadPin(PinAttempt.Wrong)
        val attempt = repo.attemptPin(current)
        if (attempt != PinAttempt.Accepted) return LedgerPinOutcome.BadPin(attempt)
        store.clear(id)
        synchronized(this) {
            core?.setLocked(id, false)
            publish()
        }
        return LedgerPinOutcome.Done
    }

    /**
     * 忘记账本密码：用应用锁密码重设（F22-4）。核对应用锁密码走应用锁的计数和等待（F6-4），账本的计数不动；
     * 新密码规则同 [enable]。成功后存新密码、这本的错误次数清零，并打开这本。
     */
    suspend fun resetWithAppPin(id: Long, appPin: String, newPin: String, confirm: String): LedgerPinOutcome {
        val repo = lockedRepo(id) ?: return LedgerPinOutcome.BadPin(PinAttempt.Wrong)
        val attempt = this.appPin.attemptPin(appPin)
        if (attempt != PinAttempt.Accepted) return LedgerPinOutcome.BadPin(attempt)
        val checked = validate(newPin, confirm)
        if (checked != LedgerPinSetupResult.Ok) return LedgerPinOutcome.Rejected(checked)
        repo.setPin(newPin)
        synchronized(this) {
            core?.unlock(id)
            publish()
        }
        return LedgerPinOutcome.Done
    }

    /** 当前账本的密码连续输错几次、还要等多久（锁页显示“还能再试 N 次”“请 30 秒后再试”用）；没开密码时都是 0。 */
    suspend fun pinWait(): PinWait = lockedRepo(currentId())?.let { PinWait(it.failureCount(), it.lockoutRemainingMs()) } ?: PinWait(0, 0)

    /** 应用锁密码连续输错几次、还要等多久（忘记账本密码时输应用锁密码那一步用）。 */
    suspend fun appPinWait(): PinWait = PinWait(appPin.failureCount(), appPin.lockoutRemainingMs())

    /**
     * 忘记账本密码的第一步：核对应用锁密码，走应用锁的计数和等待（F6-4），什么都不改。
     * 对了以后设新密码时 [resetWithAppPin] 会再核对一次（对的密码再试一次，计数照样清零）。
     */
    suspend fun checkAppPin(pin: String): PinAttempt = appPin.attemptPin(pin)

    /** 账本 [id] 开着密码没有（设置页的开关用）。 */
    suspend fun isEnabled(id: Long): Boolean = lockedRepo(id) != null

    /**
     * 改密码的第一步：核对 [id] 现在的密码，计这本的错误次数和等待（F6-4），什么都不改。
     * 对了以后 [change] 会再核对一次（对的密码再试一次，计数照样清零）。没开密码时返回 [PinAttempt.Wrong]。
     */
    suspend fun checkPin(id: Long, pin: String): PinAttempt = lockedRepo(id)?.attemptPin(pin) ?: PinAttempt.Wrong

    /** 账本 [id] 开着密码时返回它的设置；没开、没有这本、单账本模式返回 null（不写任何行）。 */
    private suspend fun lockedRepo(id: Long): LockSettingsRepository? =
        pins?.forLedger(id)?.takeIf { it.isEnabled() }

    /** 和应用锁密码比对用不计次数的核对，绝不走 attemptPin。 */
    private suspend fun validate(pin: String, confirm: String): LedgerPinSetupResult {
        val appOn = appPin.isEnabled()
        val same = appOn && PinPolicy.isValid(pin) && appPin.verifyPin(pin)
        return LedgerPinSetup.validate(pin, confirm, matchesAppPin = same, appLockOn = appOn)
    }

    private fun publish(id: Long = currentId()) {
        val c = core ?: return
        _gate.value = if (c.state(id) == LockState.Locked) LedgerGate.Locked(id) else LedgerGate.Unlocked(id)
    }
}
