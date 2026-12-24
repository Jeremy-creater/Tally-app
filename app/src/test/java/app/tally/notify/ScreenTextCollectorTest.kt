package app.tally.notify

import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.kotest.common.ExperimentalKotest
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.next
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 读屏：节点树 → 从上到下的文字。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class ScreenTextCollectorTest {

    @Test
    fun `A-01 visible text and descriptions in screen order`() {
        val tree = FakeNode(
            children = listOf(
                FakeNode("账单详情"),
                FakeNode(children = listOf(FakeNode(description = "示例咖啡"), null, FakeNode("  "))),
                FakeNode("藏起来的", visible = false, children = listOf(FakeNode("也藏起来"))),
                FakeNode("-12.50", description = "-12.50"),
                FakeNode("", description = "交易成功"),
                FakeNode("支付时间", description = "别的描述"),
            ),
        )
        assertEquals(listOf("账单详情", "示例咖啡", "-12.50", "交易成功", "支付时间"), ScreenTextCollector.collect(tree))
    }

    /** 一条链，第 i 层（根是 0）的文字是 i。 */
    private fun chain(last: Int): FakeNode =
        (last - 1 downTo 0).fold(FakeNode("$last")) { below, i -> FakeNode("$i", children = listOf(below)) }

    @Test
    fun `A-02 depth is capped`() {
        val max = ScreenTextCollector.MAX_DEPTH
        assertEquals((0..max).map { "$it" }, ScreenTextCollector.collect(chain(max)))
        assertEquals((0..max).map { "$it" }, ScreenTextCollector.collect(chain(max + 1)))
        assertEquals((0..max).map { "$it" }, ScreenTextCollector.collect(chain(10_000)))
    }

    @Test
    fun `A-02 node count is capped, the root included`() {
        val max = ScreenTextCollector.MAX_NODES
        fun wide(n: Int) = FakeNode(children = (1..n).map { FakeNode("$it") })
        val kept = (1..max - 1).map { "$it" }
        assertEquals(kept, ScreenTextCollector.collect(wide(max - 1)))
        assertEquals(kept, ScreenTextCollector.collect(wide(max)))
        assertEquals(kept, ScreenTextCollector.collect(wide(100_000)))
    }

    @Test
    fun `A-02 empty children count against the cap too`() {
        val max = ScreenTextCollector.MAX_NODES
        val tree = FakeNode(children = List<FakeNode?>(max) { null } + FakeNode("太靠后"))
        assertEquals(emptyList<String>(), ScreenTextCollector.collect(tree))
        assertEquals(listOf("在内"), ScreenTextCollector.collect(FakeNode(children = listOf(null, FakeNode("在内")))))
    }

    private val trees = arbitrary { rs ->
        var next = 0
        fun build(depth: Int): FakeNode = FakeNode(
            text = "n${next++}",
            visible = rs.random.nextInt(5) != 0,
            children = if (depth >= 4) emptyList() else List(childCounts.next(rs)) { build(depth + 1) },
        )
        build(0)
    }

    @Test
    fun `A-03 output is exactly the visible pre-order for trees within the caps`() = runBlocking {
        fun reference(n: FakeNode): List<String> =
            if (!n.visible) emptyList() else listOf(n.text.toString()) + n.children.flatMap { reference(it!!) }
        checkAll(PropTestConfig(iterations = 200), trees) { tree ->
            val out = ScreenTextCollector.collect(tree)
            assertEquals(reference(tree), out)
            assertTrue(out.size <= ScreenTextCollector.MAX_NODES)
        }
        Unit
    }

    @Test
    fun `the system node is read through the same rules`() {
        @Suppress("DEPRECATION")
        fun node(text: String?, visible: Boolean = true) = AccessibilityNodeInfo.obtain().also {
            it.text = text
            it.isVisibleToUser = visible
        }
        val root = node("支付成功").also { it.packageName = WECHAT }
        shadowOf(root).addChild(node(null).also { it.contentDescription = "¥12.50" })
        shadowOf(root).addChild(node("看不见", visible = false))
        val adapted = AccessibilityScreenNode(root)
        assertEquals(WECHAT, adapted.packageName)
        assertEquals(listOf("支付成功", "¥12.50"), ScreenTextCollector.collect(adapted))
    }

    private companion object {
        val childCounts = io.kotest.property.Arb.int(0..3)
    }
}
