package app.tally.notify

import android.service.notification.StatusBarNotification
import java.time.ZoneId
import app.tally.core.notify.NotificationIdentity
import app.tally.data.IncomingNotification
import app.tally.data.IngestResult
import app.tally.data.NotificationRepository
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
 * 通知和读屏进来的入口：交给仓库。应用锁着也照常记。
 * 任何一步出错都不能让监听服务崩掉；这里不打日志，异常信息里可能带着通知内容。
 */
class NotificationIntake(private val repository: NotificationRepository) {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Default)
    private val _changes = MutableStateFlow(0)

    /** 通知或读屏让数据库多了东西（待确认、直接记账、没认出）就变一下，开着的页面据此重新读数据。 */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    /** 新弹出来的通知。 */
    fun receive(notifications: List<StatusBarNotification>) = process(notifications, replay = false)

    /** 重新连接时还停在通知栏里的：开启开关之前的不补记。 */
    fun replay(notifications: List<StatusBarNotification>) = process(notifications, replay = true)

    private fun process(notifications: List<StatusBarNotification>, replay: Boolean) {
        if (notifications.isEmpty()) return
        scope.launch { handleNow(notifications, replay) }
    }

    /**
     * 就地处理这些通知（不另起协程），给 [TargetIntake] 用：它先选好记到哪本，再在那本上调这里。
     * 让这本账本多了东西时返回 true（[changes] 也已经变过）。
     */
    internal suspend fun handleNow(notifications: List<StatusBarNotification>, replay: Boolean): Boolean {
        // 先看开关：关着时通知的内容一个字都不读
        val since = try {
            if (!repository.isEnabled()) return false
            if (replay) repository.enabledAt() else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return false
        }
        var changed = false
        for (notification in notifications) {
            val incoming = read(notification) ?: continue
            if (since != null && NotificationIdentity.effectiveTime(incoming.whenMillis, incoming.postTime) < since) continue
            if (handle(incoming)) changed = true
        }
        return changed
    }

    private fun read(notification: StatusBarNotification): IncomingNotification? = try {
        NotificationReader.read(notification)
    } catch (e: RuntimeException) {
        // 别的应用塞进来的内容解不开
        null
    }

    internal suspend fun screenEnabled(): Boolean = try {
        repository.isScreenEnabled()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /** 读到的一屏文字；让这本账本多了或改了东西时返回 true（[changes] 也已经变过）。 */
    internal suspend fun handleScreen(packageName: String, nodes: List<String>, zone: ZoneId): Boolean =
        record { repository.ingestScreen(packageName, nodes, zone) }

    private suspend fun handle(notification: IncomingNotification): Boolean = record { repository.ingest(notification) }

    private suspend fun record(ingest: suspend () -> IngestResult): Boolean = try {
        when (ingest()) {
            IngestResult.Pending, IngestResult.AutoEntered, IngestResult.Unrecognized, IngestResult.Updated -> { _changes.update { it + 1 }; true }
            IngestResult.Off, IngestResult.Discarded, IngestResult.AlreadySeen, IngestResult.Failed -> false
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 这条没处理成；通知还在通知栏时下次连接会再试，页面下次看到时再试
        false
    }

    /** 测试用：等进行中的处理做完。 */
    internal suspend fun awaitIdle() = job.children.toList().joinAll()
}
