package app.tally.notify

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import app.tally.ui.AppContainer
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * 读屏记账的无障碍服务（用户在系统“无障碍”里开启才会连上）。只做转交：什么时候读在 [ScreenWatcher]，
 * 怎么记和通知一样走目标账本。应用锁着也照常记。
 */
class PaymentScreenService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val intake get() = AppContainer.get(this).notificationIntake

    private val watcher = ScreenWatcher(
        scope,
        root = { rootInActiveWindow?.let(::AccessibilityScreenNode) },
        enabled = { intake.screenEnabled() },
        deliver = { packageName, nodes -> intake.handleScreen(packageName, nodes, ZoneId.systemDefault()) },
    )

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        watcher.onEvent(event?.packageName?.toString())
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
