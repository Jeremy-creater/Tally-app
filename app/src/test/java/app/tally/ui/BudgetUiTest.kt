package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.BudgetRepository
import app.tally.data.Budgets
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 首页预算卡和预算设置页。假时钟默认 2026-12-08 10:00（上海时间）。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class BudgetUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private val budgets = BudgetRepository(db)
    private var now = UiFixture.now

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun id(name: String) = runBlocking { db.category(name).id }

    private fun open(total: Long? = null, categories: Map<String, Long> = emptyMap()) {
        runBlocking {
            UiFixture.seedFDec(db)
            budgets.save(total, categories.mapKeys { db.category(it.key).id })
        }
        rule.setContent { TallyApp(AppContainer(db, clock = { now }, zone = UiFixture.zone)) }
        rule.waitForNode(summaryCell("支出", "5,140.49"))
    }

    private val title = hasText("本月预算")

    /** 预算卡里的一行：名字、“已用 / 预算”在同一个节点里。 */
    private fun line(name: String, amounts: String) = hasText(name) and hasText(amounts)

    private fun scrollTo(matcher: androidx.compose.ui.test.SemanticsMatcher) {
        rule.waitForNode(title)
        rule.onNode(hasScrollAction()).performScrollToNode(title)
        rule.waitForNode(matcher)
    }

    private fun count(matcher: androidx.compose.ui.test.SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().size

    // M25-06
    @Test
    fun `the card shows the total used and marks it over budget`() {
        open(total = 500_000, categories = mapOf("餐饮" to 10_000L))
        scrollTo(line("总预算", "5,140.49 / 5,000.00"))
        rule.onNode(line("总预算", "5,140.49 / 5,000.00") and hasText("超支 102%")).assertExists()
        rule.onNode(line("餐饮", "74.99 / 100.00") and hasText("已用 74%")).assertExists()
    }

    @Test
    fun `eighty percent is marked as nearly used up`() {
        open(categories = mapOf("餐饮" to 9_000L))
        scrollTo(line("餐饮", "74.99 / 90.00"))
        rule.onNode(line("餐饮", "74.99 / 90.00") and hasText("快用完 83%")).assertExists()
    }

    // M25-06
    @Test
    fun `only a category budget gives a card without a total row and past months have none`() {
        open(categories = mapOf("餐饮" to 10_000L))
        scrollTo(line("餐饮", "74.99 / 100.00"))
        assertEquals(0, count(hasText("总预算")))

        rule.onNodeWithContentDescription("上一月").performClick()
        rule.waitForNode(summaryCell("支出", "1.00"))
        rule.waitForIdle()
        assertEquals(0, count(title))

        rule.onNodeWithContentDescription("下一月").performClick()
        rule.waitForNode(summaryCell("支出", "5,140.49"))
        scrollTo(line("餐饮", "74.99 / 100.00"))
    }

    // M25-06
    @Test
    fun `without budgets there is no card`() {
        open()
        rule.waitForNode(hasText("支出") and hasText("5,140.49"))
        rule.waitForIdle()
        assertEquals(0, count(title))
    }

    // M25-06
    @Test
    fun `a newly recorded expense updates the card`() {
        open(categories = mapOf("餐饮" to 10_000L))
        scrollTo(line("餐饮", "74.99 / 100.00"))
        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("保存"))
        rule.onNode(tappable("3")).performClick()
        rule.onNode(tappable("0")).performClick()
        rule.waitForNode(tappable("餐饮"))
        rule.onNode(tappable("餐饮")).performClick()
        rule.onNode(tappable("保存")).performClick()
        rule.waitForNode(summaryCell("支出", "5,170.49"))
        scrollTo(line("餐饮", "104.99 / 100.00"))
        rule.onNode(line("餐饮", "104.99 / 100.00") and hasText("超支 104%")).assertExists()
    }

    // M25-07
    @Test
    fun `after the month turns over the card counts only January`() {
        open(total = 500_000)
        scrollTo(line("总预算", "5,140.49 / 5,000.00"))
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        now = UiFixture.at(2027, 1, 1, 9, 0)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForNode(hasText("2027年1月"))
        rule.waitForNode(summaryCell("支出", "7.77"))
        scrollTo(line("总预算", "7.77 / 5,000.00"))
    }

    // M24-03（界面）
    @Test
    fun `a hidden category's budget is still shown`() {
        runBlocking { db.categoryDao().update(db.category("交通").copy(hidden = true)) }
        open(categories = mapOf("交通" to 3_000L))
        scrollTo(line("交通", "25.50 / 30.00"))
    }

    @Test
    fun `many budgets leave the common category chips and the record button in reach`() {
        open(total = 500_000, categories = listOf("餐饮", "居住", "交通", "购物", "学习", "娱乐").associateWith { 10_000L })
        rule.waitForNode(title)
        // 常用分类只有一级分类；排除带百分比的分类占比行
        val chip = tappable("餐饮") and !hasText("%", substring = true)
        rule.onNode(chip).assertIsDisplayed()
        rule.onNode(plusButton).assertIsDisplayed()
        // F3-1：预算进度条紧跟在汇总卡下面、常用分类上面（原来的断言要求它在常用分类下面，需求改了）
        val summaryBottom = rule.onNode(summaryCell("支出", "5,140.49")).fetchSemanticsNode().boundsInRoot.bottom
        val chipTop = rule.onNode(chip).fetchSemanticsNode().boundsInRoot.top
        val card = rule.onNode(title).fetchSemanticsNode().boundsInRoot
        assertTrue("card (${card.top}) should be below the summary ($summaryBottom)", card.top >= summaryBottom)
        assertTrue("card (${card.bottom}) should be above the chips ($chipTop)", card.bottom <= chipTop)
        val lastLine = rule.onNode(line("娱乐", "40.00 / 100.00")).fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("every budget line ($lastLine) should be above the chips ($chipTop)", lastLine <= chipTop)
    }

    private fun openSettings() {
        rule.openTab("预算")
        rule.waitForNode(field("每月总预算"))
    }

    private fun field(label: String) = hasSetTextAction() and hasText(label)

    private fun type(label: String, text: String) {
        rule.onNode(field(label)).performScrollTo()
        rule.onNode(field(label)).performTextClearance()
        if (text.isNotEmpty()) rule.onNode(field(label)).performTextInput(text)
    }

    private fun save() {
        rule.onNode(tappable("保存")).performScrollTo()
        rule.onNode(tappable("保存")).performClick()
    }

    @Test
    fun `budgets set on the budget tab are stored and shown on home`() {
        open()
        openSettings()
        type("每月总预算", "6000")
        type("餐饮", "200")
        save()
        rule.waitForNode(hasText("已保存"))
        rule.onNode(selectedTab("预算")).assertExists()
        assertEquals(Budgets(600_000, mapOf(id("餐饮") to 20_000L)), runBlocking { budgets.get() })
        rule.openTab("记账")
        scrollTo(line("总预算", "5,140.49 / 6,000.00"))
        rule.onNode(line("餐饮", "74.99 / 200.00")).assertExists()
    }

    @Test
    fun `stored budgets are prefilled and emptying a field removes that budget`() {
        open(total = 600_000, categories = mapOf("餐饮" to 20_050L))
        openSettings()
        rule.onNode(field("每月总预算") and hasText("6000")).assertExists()
        rule.onNode(field("餐饮") and hasText("200.50")).assertExists()
        type("每月总预算", "")
        save()
        rule.waitForNode(hasText("已保存"))
        rule.onNode(selectedTab("预算")).assertExists()
        assertEquals(Budgets(null, mapOf(id("餐饮") to 20_050L)), runBlocking { budgets.get() })
    }

    @Test
    fun `a bad amount shows why and nothing is saved`() {
        open(total = 600_000)
        openSettings()
        type("每月总预算", "7000")
        type("餐饮", "1.234")
        save()
        rule.waitForNode(hasText("最多 2 位小数"))
        assertEquals(Budgets(600_000), runBlocking { budgets.get() })
        type("餐饮", "0")
        save()
        rule.waitForNode(hasText("金额要大于 0"))
        assertEquals(Budgets(600_000), runBlocking { budgets.get() })
        rule.onNode(selectedTab("预算")).assertExists()
        assertEquals(0, count(hasText("已保存")))
    }
}
