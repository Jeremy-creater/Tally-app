package app.tally.security

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.tally.core.lock.LockController
import app.tally.core.lock.LockOutcome
import app.tally.core.lock.LockState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 界面要显示什么：还没读完设置（什么都不画）、锁屏、正常内容。 */
enum class LockGate { Loading, Locked, Unlocked }

/**
 * 把 core 的 [LockController] 接到安卓上：注册在整个进程的生命周期（ProcessLifecycleOwner）上，
 * 进程切到后台（ON_STOP）记下时间，回到前台（ON_START）按 [clock] 判断要不要上锁。
 * 所有方法都在主线程调用。
 */
class AppLockObserver(
    private val settings: LockSettingsRepository,
    private val clock: () -> Long,
    /** 还有投资账本开着密码吗：开着时不许关应用锁（F22）。 */
    private val ledgerLocksOn: suspend () -> Boolean = { false },
    /** 应用锁从没锁着变成锁着时调用（超时回来、全新打开）；转屏等重建不会变，所以不会调用。 */
    private val onRelocked: () -> Unit = {},
) : DefaultLifecycleObserver {
    private var controller: LockController? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private val _gate = MutableStateFlow(LockGate.Loading)
    val gate: StateFlow<LockGate> = _gate.asStateFlow()

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** 读一次设置；开着锁就从 Locked 开始。重复调用不重读。 */
    suspend fun load() {
        if (controller != null) return
        val on = settings.isEnabled()
        if (controller == null) controller = LockController(enabled = on)
        publish()
    }

    /** 主界面全新打开：开着锁就上锁。设置还没读时不用管，[load] 本来就从 Locked 开始。 */
    fun onFreshLaunch() {
        controller?.onStart()
        publish()
    }

    override fun onStop(owner: LifecycleOwner) {
        controller?.onBackground(clock())
    }

    override fun onStart(owner: LifecycleOwner) {
        controller?.onForeground(clock())
        publish()
    }

    /** 用密码解锁；密码不对或还在等待中返回 false，仍然锁着。 */
    suspend fun unlockWithPin(pin: String): Boolean {
        if (settings.attemptPin(pin) != PinAttempt.Accepted) return false
        open()
        return true
    }

    /** 系统已经验证过身份（指纹等）后调用：解锁，密码错误次数重新计。 */
    fun unlockVerified() {
        open()
        // 用自己的协程：指纹框回调时，弹框的那个界面可能已经重建了
        scope.launch { settings.clearLockout() }
    }

    /** 密码还要等多少毫秒才能再试。 */
    suspend fun pinWaitRemainingMs(): Long = settings.lockoutRemainingMs()

    private fun open() {
        controller?.unlock()
        publish()
    }

    /** 设密码并打开锁（App 必须是解锁状态）。 */
    suspend fun enable(pin: String): Boolean {
        val c = controller ?: return false
        if (c.state == LockState.Locked) return false
        val hash = settings.setPin(pin)
        val ok = c.enable(hash) == LockOutcome.Ok
        publish()
        return ok
    }

    /** 关锁（App 必须是解锁状态，所以不用再输密码）。还有投资账本开着密码时不关，返回 false。 */
    suspend fun disable(): Boolean {
        val c = controller ?: return false
        if (ledgerLocksOn()) return false
        if (c.disable() != LockOutcome.Ok) return false
        settings.disable()
        publish()
        return true
    }

    private fun publish() {
        val c = controller ?: return
        _enabled.value = c.enabled
        val before = _gate.value
        val now = if (c.state == LockState.Locked) LockGate.Locked else LockGate.Unlocked
        _gate.value = now
        if (now == LockGate.Locked && before != LockGate.Locked) onRelocked()
    }
}
