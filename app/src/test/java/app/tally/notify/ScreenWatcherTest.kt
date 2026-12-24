package app.tally.notify

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 读屏事件什么时候去读屏幕（虚拟时间）。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreenWatcherTest {

    private class Screen {
        var on = true
        var root: ScreenNode? = page(ALIPAY, "支付成功", "¥12.50")
        var rootReads = 0
        val delivered = mutableListOf<Pair<String, List<String>>>()

        fun watcher(scope: TestScope) = ScreenWatcher(
            scope,
            root = { rootReads++; root },
            enabled = { on },
            deliver = { pkg, nodes ->
                delivered += pkg to nodes
                true
            },
        )
    }

    private val expected = ALIPAY to listOf("支付成功", "¥12.50")

    @Test
    fun `reads about 300 ms after an event and again after it settles`() = runTest {
        val screen = Screen()
        screen.watcher(this).onEvent(ALIPAY)
        advanceTimeBy(299)
        runCurrent()
        assertEquals(0, screen.delivered.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(expected), screen.delivered)
        advanceTimeBy(1199)
        runCurrent()
        assertEquals(1, screen.delivered.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(expected, expected), screen.delivered)
        advanceUntilIdle()
        assertEquals(2, screen.delivered.size)
    }

    @Test
    fun `A-05 a burst is read a few times, the last read sees the final page`() = runTest {
        val screen = Screen()
        val watcher = screen.watcher(this)
        screen.root = page(ALIPAY, "加载中")
        repeat(20) {
            watcher.onEvent(ALIPAY)
            if (it == 10) screen.root = page(ALIPAY, "支付成功", "¥12.50")
            advanceTimeBy(10)
        }
        advanceUntilIdle()
        // 事件从 0 到 190ms：300ms 读一次，停下 1500ms 后再读一次
        assertEquals(listOf(expected, expected), screen.delivered)
    }

    @Test
    fun `G8 continuous events do not starve the read`() = runTest {
        val screen = Screen()
        val watcher = screen.watcher(this)
        repeat(100) {
            watcher.onEvent(ALIPAY)
            advanceTimeBy(100)
        }
        runCurrent()
        // 10 秒里一直有事件：仍然按约 300ms 一次在读，但不是每个事件读一次
        assertEquals(true, screen.delivered.size in 25..34)
        assertEquals(setOf(expected), screen.delivered.toSet())
    }

    @Test
    fun `A-04 switch off reads nothing`() = runTest {
        val screen = Screen().apply { on = false }
        val node = UntouchableNode(ALIPAY)
        screen.root = node
        screen.watcher(this).onEvent(ALIPAY)
        advanceUntilIdle()
        assertEquals(0, screen.rootReads)
        assertEquals(0, node.reads)
        assertEquals(0, screen.delivered.size)
    }

    @Test
    fun `A-04 events from other apps are ignored`() = runTest {
        val screen = Screen()
        val watcher = screen.watcher(this)
        watcher.onEvent("com.example.bank")
        watcher.onEvent(null)
        advanceUntilIdle()
        assertEquals(0, screen.rootReads)
        watcher.onEvent(ALIPAY)
        advanceUntilIdle()
        assertEquals(2, screen.delivered.size)
    }

    @Test
    fun `G8 the window in front is checked again when the read happens`() = runTest {
        val screen = Screen()
        screen.watcher(this).onEvent(ALIPAY)
        advanceTimeBy(100)
        val bank = UntouchableNode("com.example.bank")
        screen.root = bank
        advanceUntilIdle()
        assertEquals(2, screen.rootReads)
        assertEquals(0, bank.reads)
        assertEquals(0, screen.delivered.size)
    }

    @Test
    fun `G8 the switch is checked again when the read happens`() = runTest {
        val screen = Screen()
        screen.watcher(this).onEvent(ALIPAY)
        advanceTimeBy(100)
        screen.on = false
        advanceUntilIdle()
        assertEquals(0, screen.rootReads)
        assertEquals(0, screen.delivered.size)
    }

    @Test
    fun `A-07 a failing read does not stop later ones`() = runTest {
        val screen = Screen()
        screen.root = object : ScreenNode by page(ALIPAY) {
            override val visible: Boolean get() = throw IllegalStateException("node is stale")
        }
        val watcher = screen.watcher(this)
        watcher.onEvent(ALIPAY)
        advanceUntilIdle()
        screen.root = null
        watcher.onEvent(ALIPAY)
        advanceUntilIdle()
        assertEquals(4, screen.rootReads)
        screen.root = page(ALIPAY, "支付成功", "¥12.50")
        watcher.onEvent(ALIPAY)
        advanceUntilIdle()
        assertEquals(listOf(expected, expected), screen.delivered)
    }

    // F10-26
    @Test
    fun `slow reads never pile up and the final page is still read`() = runTest {
        var root = page(ALIPAY, "加载中")
        val starts = mutableListOf<Long>()
        var last = emptyList<String>()
        val watcher = ScreenWatcher(
            this,
            root = { root },
            enabled = { true },
            deliver = { _, nodes ->
                starts += testScheduler.currentTime
                delay(5000)
                last = nodes
                true
            },
        )
        repeat(200) {
            watcher.onEvent(ALIPAY)
            if (it == 190) root = page(ALIPAY, "支付成功", "¥12.50")
            advanceTimeBy(100)
        }
        val stopped = testScheduler.currentTime
        advanceUntilIdle()
        // 进行中的一次读完，再补一次，之后就没有排着的了
        assertTrue("reads at $starts", starts.count { it >= stopped } <= 1)
        assertTrue("idle at ${testScheduler.currentTime}", testScheduler.currentTime <= stopped + 10_000)
        assertEquals(listOf("支付成功", "¥12.50"), last)
    }

    // F10-26
    @Test
    fun `reads that yield nothing back off to a second apart and the trailing read stays`() = runTest {
        val starts = mutableListOf<Long>()
        val watcher = ScreenWatcher(
            this,
            root = { page(ALIPAY, "聊天") },
            enabled = { true },
            deliver = { _, _ ->
                starts += testScheduler.currentTime
                false
            },
        )
        repeat(100) {
            watcher.onEvent(ALIPAY)
            advanceTimeBy(100)
        }
        runCurrent()
        val during = starts.toList()
        val gaps = during.drop(2).zipWithNext { a, b -> b - a }
        assertTrue("gaps $gaps", gaps.all { it >= 1000 })
        assertTrue("reads at $during", during.size in 8..13)
        advanceUntilIdle()
        // 最后一个事件在 9900ms
        assertEquals(11_400L, starts.last())
    }
}
