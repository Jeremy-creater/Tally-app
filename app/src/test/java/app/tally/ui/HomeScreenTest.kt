package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 首页：当月支出/收入/结余，切换月份，点一级分类看二级明细（含“未细分”）。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class HomeScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun openSeeded() {
        runBlocking { UiFixture.seedFDec(db) }
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(summaryCell("支出", "5,140.49"))
    }

    // W6-04
    @Test
    fun `home shows the current month with its expense income and balance`() {
        openSeeded()
        rule.onNodeWithText("2026年12月").assertExists()
        rule.onNode(summaryCell("支出", "5,140.49")).assertExists()
        rule.onNode(summaryCell("收入", "12,300.01")).assertExists()
        rule.onNode(summaryCell("结余", "7,159.52")).assertExists()
    }

    // W6-05
    @Test
    fun `previous month button shows November figures`() {
        openSeeded()
        rule.onNodeWithContentDescription("上一月").performClick()
        rule.waitForNode(hasText("2026年11月"))
        rule.waitForNode(summaryCell("支出", "1.00"))
        rule.onNode(summaryCell("收入", "0.00")).assertExists()
        rule.onNode(summaryCell("结余", "-1.00")).assertExists()
        rule.onNodeWithText("2026年12月").assertDoesNotExist()
    }

    // W6-06
    @Test
    fun `tapping 餐饮 in the breakdown lists its children including 未细分 in amount order`() {
        openSeeded()
        rule.openTab("报表")
        val diningRow = hasText("餐饮") and hasText("3笔 · 1%")
        val meals = row("三餐", "30.00")
        val unsplit = row("未细分", "25.00")
        val groceries = row("买菜做饭", "19.99")
        rule.onAllNodes(unsplit).assertCountEquals(0)

        rule.onNode(hasScrollAction()).performScrollToNode(diningRow)
        rule.onNode(diningRow).performClick()
        rule.onNode(hasScrollAction()).performScrollToNode(groceries)
        rule.waitForNode(unsplit)

        val tops = listOf(meals, unsplit, groceries).map { m ->
            rule.onNode(m).fetchSemanticsNode().boundsInRoot.top
        }
        assertTrue("children should be in order 三餐, 未细分, 买菜做饭 but tops were $tops", tops[0] < tops[1] && tops[1] < tops[2])
        assertEquals(1, rule.onAllNodes(unsplit).fetchSemanticsNodes().size)
    }

    private fun row(name: String, amount: String): SemanticsMatcher = hasText(name) and hasText(amount)
}
