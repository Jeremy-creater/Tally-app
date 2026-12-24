package app.tally.core.ledger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomBarLayoutTest {

    @Test
    fun `M6-2_07 cashbook layout is exactly today's bar`() {
        val bar = BottomBarLayout.of(LedgerType.CASHBOOK)
        assertEquals(listOf(BarItem.BOOK, BarItem.REPORT, BarItem.ADD, BarItem.BUDGET, BarItem.SETTINGS), bar)
        assertEquals(listOf("记账", "报表", "记一笔", "预算", "设置"), bar.map { it.label })
    }

    @Test
    fun `M6-2_08 investment layout`() {
        val bar = BottomBarLayout.of(LedgerType.INVESTMENT)
        assertEquals(listOf(BarItem.OVERVIEW, BarItem.FLOW, BarItem.ADD, BarItem.EXCHANGE, BarItem.SETTINGS), bar)
        assertEquals(listOf("总览", "流水", "记一笔", "兑换", "设置"), bar.map { it.label })
    }

    @Test
    fun `M6-2_09 shape invariant for every type`() {
        for (t in LedgerType.entries) {
            val bar = BottomBarLayout.of(t)
            assertEquals("$t size", 5, bar.size)
            assertEquals("$t middle", BarItem.ADD, bar[2])
            assertEquals("$t has one ADD", 1, bar.count { it == BarItem.ADD })
            val others = bar.filter { it != BarItem.ADD }
            assertEquals("$t distinct destinations", 4, others.map { it.label }.toSet().size)
            assertTrue("$t labels non-blank", others.all { it.label.isNotBlank() })
            assertEquals("$t last", "设置", bar[4].label)
        }
    }
}
