package app.tally.ui

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** 报表页测试共用。约定的测试标记：report-total、trend-label、trend-bar、history-bar、top-row、list-row、donut。 */
fun total(amount: String): SemanticsMatcher = hasTestTag("report-total") and hasText(amount)

fun tier(name: String): SemanticsMatcher = hasText(name) and isSelectable()

val previousPeriod: SemanticsMatcher = hasContentDescription("上一期") and hasClickAction()
val nextPeriod: SemanticsMatcher = hasContentDescription("下一期") and hasClickAction()

/** 汇总卡里的一格，或分类排行里的一行：几段文字在同一个节点里。 */
fun texts(vararg parts: String): SemanticsMatcher = parts.map { hasText(it) }.reduce { a, b -> a and b }

fun trendBar(description: String): SemanticsMatcher = hasTestTag("trend-bar") and hasContentDescription(description)

fun trendLabel(text: String): SemanticsMatcher = hasTestTag("trend-label") and hasText(text)

/** 分类排行里的一级分类行：名字和“几笔 · 百分比”。 */
fun parentRow(name: String): SemanticsMatcher = hasText(name) and hasText("笔 · ", substring = true) and hasClickAction()

fun ComposeTestRule.matches(m: SemanticsMatcher): Int = onAllNodes(m).fetchSemanticsNodes().size

fun ComposeTestRule.shows(m: SemanticsMatcher) {
    val found = try {
        waitUntil(5_000) { matches(m) > 0 }
        true
    } catch (e: ComposeTimeoutException) {
        false
    }
    assertTrue("没有出现：${m.description}", found)
}

fun ComposeTestRule.press(m: SemanticsMatcher) {
    shows(m)
    onNode(m).performClick()
    waitForIdle()
}

/** 带这个标记的每一行里的金额（带正负号的那段文字），从上到下。 */
fun ComposeTestRule.amounts(tag: String): List<String> {
    waitForIdle()
    val signed = Regex("""[+-][\d,]+\.\d{2}""")
    return onAllNodes(hasTestTag(tag)).fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.top }
        .map { node -> node.textList().single { signed.matches(it) } }
}

private fun SemanticsNode.textList(): List<String> = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

/** 等这些行变成 [expected]，对不上时报出实际内容。 */
fun ComposeTestRule.rowsAre(tag: String, vararg expected: String) {
    val want = expected.toList()
    try {
        waitUntil(5_000) { runCatching { amounts(tag) == want }.getOrDefault(false) }
    } catch (e: ComposeTimeoutException) {
        // 下面的断言给出实际值
    }
    assertEquals(want, amounts(tag))
}

fun ComposeTestRule.selected(m: SemanticsMatcher) = shows(m and isSelected())
