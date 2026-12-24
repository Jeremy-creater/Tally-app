package app.tally.ui

import java.util.concurrent.atomic.AtomicInteger

/**
 * 表单的“会话号”。页面记着自己的号（rememberSaveable），活得更久的 ViewModel 见到同一个号就保留填到一半的内容。
 * 所以一个号在进程里只能用一次：页面的界面状态丢掉（锁屏、换账本）后要是从头数，会撞上 ViewModel 里的旧号，
 * 冒出以前那一笔的表单。整个进程共用这一个递增的来源，起点取自时钟（秒），和进程被系统收掉前存下的号也错开。
 */
object FormSessions {
    private val last = AtomicInteger((System.currentTimeMillis() / 1000).toInt())

    /** 一个没用过的号。[previous] 是页面现在的号（可能是进程重建后恢复出来的），返回值一定比它大。 */
    fun next(previous: Int): Int = last.updateAndGet { maxOf(it, previous) + 1 }
}
