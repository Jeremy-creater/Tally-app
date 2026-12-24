package app.tally.recurring

import android.content.Context
import android.util.Log
import app.tally.data.CatchUpReport
import app.tally.data.RecurringRepository
import app.tally.data.state
import app.tally.ledger.LedgerHub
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
 * 周期账不用用户动手的部分：补记、发通知、定下一次闹钟。全 App 一个，管 [hub] 里的全部收支账本（投资账本没有周期账）：
 * 闹钟只有一个，定在全部收支账本里最早要记的那天；补记把每本到期的记进它自己，只发一条“记了几笔”通知（总数）。
 * 回到前台和收到广播时都走这里，做多少次结果都一样。没打开过的账本这时会被打开。
 * [zone] 每次现取，换了时区后不用等进程重启。
 */
class RecurringAutomation(
    context: Context,
    private val hub: LedgerHub,
    private val clock: () -> Long,
    private val zone: () -> ZoneId,
) {
    private val scheduler = AlarmScheduler(context.applicationContext, ::allRules, clock, zone)
    private val notifier = Notifier(context.applicationContext)
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Default)

    private val _recorded = MutableStateFlow(0)

    /** 每次后台记上了账就变一下，开着的页面据此重新读数据。 */
    val recorded: StateFlow<Int> = _recorded.asStateFlow()

    /** 按全部收支账本的周期账重定闹钟。不能在 hub 的锁里调用。 */
    suspend fun reschedule() = scheduler.reschedule()

    /**
     * 全部收支账本的周期账。某本的库打不开或读不了时记一条日志、跳过它，别的账本照样定闹钟
     * （不然一本坏了，每次改周期账都会出错）。
     */
    private suspend fun allRules() = hub.eachCashbook { ledger ->
        try {
            ledger.db.recurringDao().getAll().map { rule -> rule.state() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Tally", "skipping recurring rules of ledger ${ledger.id}", e)
            emptyList()
        }
    }.flatten()

    /**
     * 在进程自己的协程里补记，界面关掉也不打断。一本出错不影响别的本。
     * [announceMissingRate]：缺汇率是否发通知；打开 App 时不发，免得每次回来都弹一次。
     */
    fun catchUpInBackground(announceMissingRate: Boolean): Job = scope.launch {
        try {
            val reports = hub.eachCashbook { ledger ->
                try {
                    // 闹钟等全部补记完再统一重定（这里在 hub 的锁里，不能重定）。
                    RecurringRepository(ledger.db, clock, zone()).runCatchUp()
                } catch (e: Exception) {
                    Log.w("Tally", "recurring catch-up failed for ledger ${ledger.id}", e)
                    CatchUpReport()
                }
            }
            reschedule()
            val generated = reports.sumOf { it.generated }
            if (generated > 0) {
                _recorded.update { it + 1 }
                notifier.recorded(generated)
            }
            if (announceMissingRate && reports.any { it.missingRate.isNotEmpty() }) notifier.missingRate()
        } catch (e: Exception) {
            // 后台出错不能让 App 闪退；下次打开或下次闹钟会再试。
            Log.w("Tally", "recurring catch-up failed", e)
        }
    }

    /** 测试用：等进行中的补记做完。 */
    internal suspend fun awaitIdle() = job.children.toList().joinAll()
}
