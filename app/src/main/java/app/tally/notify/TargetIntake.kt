package app.tally.notify

import android.service.notification.StatusBarNotification
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * 监听服务收到的通知从这里进：每一批都现选“自动记账和小部件记到”的那本（决策 F），交给那本自己的
 * [NotificationIntake]——记不记由那本自己的自动记账开关决定（决策 1），它的 changes 跟着变，开着的页面据此刷新。
 * [onTarget] 在目标账本上做事，做的时候那本不会被删；一本收支账本都没有时返回 null，这批通知就不记（自动记账暂停）。
 * 任何一步出错都不能让监听服务崩掉。
 */
class TargetIntake(private val onTarget: suspend (suspend (NotificationIntake) -> Boolean) -> Boolean?) {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Default)
    private val _changes = MutableStateFlow(0)

    /** 通知或读屏让某本账本多了东西就变一下。 */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    /** 新弹出来的通知。 */
    fun receive(notifications: List<StatusBarNotification>) = process(notifications, replay = false)

    /** 重新连接时还停在通知栏里的：目标账本开启开关之前的不补记。 */
    fun replay(notifications: List<StatusBarNotification>) = process(notifications, replay = true)

    private fun process(notifications: List<StatusBarNotification>, replay: Boolean) {
        if (notifications.isEmpty()) return
        scope.launch {
            // 没处理成的这批不记，还在通知栏的下次连接会再试
            val changed = tryOnTarget { intake -> intake.handleNow(notifications, replay) }
            if (changed) _changes.update { it + 1 }
        }
    }

    /** 目标账本的读屏开关；没有收支账本或读不出来时当作关着。 */
    suspend fun screenEnabled(): Boolean = tryOnTarget { it.screenEnabled() }

    /** 读到的一屏记到目标账本，让它多了东西时返回 true（[changes] 也变过）。 */
    suspend fun handleScreen(packageName: String, nodes: List<String>, zone: ZoneId): Boolean =
        tryOnTarget { it.handleScreen(packageName, nodes, zone) }.also { changed -> if (changed) _changes.update { it + 1 } }

    private suspend fun tryOnTarget(block: suspend (NotificationIntake) -> Boolean): Boolean = try {
        onTarget(block) == true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 选目标账本时出错（比如 meta.db 读不了）
        false
    }

    /** 测试用：等进行中的处理做完。 */
    internal suspend fun awaitIdle() = job.children.toList().joinAll()
}
