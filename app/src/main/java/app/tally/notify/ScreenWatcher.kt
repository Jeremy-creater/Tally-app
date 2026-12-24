package app.tally.notify

import app.tally.core.notify.ScreenRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * 什么时候去读屏幕。清单里的应用有事件后约 300 毫秒读一次，事件停下约 1.5 秒后再读一次；
 * 事件一直不停时前一种照常进行，不会一直读不到。同一页读几次由仓库去重。
 * 同一时间最多读一次（读得慢也不排队）；连续几次读不出东西后，事件中途的读取至少隔 1 秒。
 * 每次读之前现查开关和最前面的应用：开关关着或不在清单里，屏幕内容一个字都不读。
 * 任何一步出错都只放弃这一次；这里不打日志，异常信息里可能带着屏幕内容。
 * [onEvent] 只在一个线程上调（系统在主线程送事件）。
 */
class ScreenWatcher(
    private val scope: CoroutineScope,
    private val root: () -> ScreenNode?,
    private val enabled: suspend () -> Boolean,
    /** 返回这一屏有没有让账本多了或改了东西。 */
    private val deliver: suspend (packageName: String, nodes: List<String>) -> Boolean,
) {
    private var early: Job? = null
    private var settled: Job? = null

    private val lock = Any()
    private var busy = false
    private var trailingDue = false

    /** 连续几次什么都没读出来；只在读的时候改。 */
    @Volatile
    private var misses = 0

    fun onEvent(packageName: String?) {
        if (packageName !in ScreenRecognizer.packages) return
        synchronized(lock) { trailingDue = false }
        if (early?.isActive != true) early = scope.launch { readEarly() }
        settled?.cancel()
        settled = scope.launch {
            delay(SETTLE_MILLIS)
            // 能取消的只有等待的那段；读和记另起一个协程，后来的事件打不断它
            scope.launch { readUnlessBusy(trailing = true) }
        }
    }

    /** 这个协程没结束前，事件不会再排下一次中途读取，所以退避就是让它晚点结束。 */
    private suspend fun readEarly() {
        delay(EARLY_MILLIS)
        if (readUnlessBusy(trailing = false) && misses >= MISSES_BEFORE_BACKOFF) {
            delay(BACKOFF_MILLIS - EARLY_MILLIS)
        }
    }

    /** 正在读时不排队：补读只记一笔，等这次读完接着读。返回这次有没有读。 */
    private suspend fun readUnlessBusy(trailing: Boolean): Boolean {
        synchronized(lock) {
            if (busy) {
                if (trailing) trailingDue = true
                return false
            }
            busy = true
        }
        var finished = false
        try {
            do {
                misses = if (read()) 0 else misses + 1
                finished = synchronized(lock) {
                    val again = trailingDue
                    trailingDue = false
                    if (!again) busy = false
                    !again
                }
            } while (!finished)
        } finally {
            if (!finished) synchronized(lock) { busy = false }
        }
        return true
    }

    private suspend fun read(): Boolean {
        try {
            if (!enabled()) return false
            val window = root() ?: return false
            val packageName = window.packageName ?: return false
            if (packageName !in ScreenRecognizer.packages) return false
            return deliver(packageName, ScreenTextCollector.collect(window))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 放弃这一次，下一个事件再读
            return false
        }
    }

    /** 测试用：等排着的和进行中的读都做完。 */
    internal suspend fun awaitIdle() {
        while (true) {
            val running = scope.coroutineContext.job.children.toList()
            if (running.isEmpty()) return
            running.joinAll()
        }
    }

    companion object {
        const val EARLY_MILLIS = 300L
        const val SETTLE_MILLIS = 1500L
        const val BACKOFF_MILLIS = 1000L
        private const val MISSES_BEFORE_BACKOFF = 2
    }
}
