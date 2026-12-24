package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.TagRepository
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

/**
 * FX-4：按标签查看（F3-4）和备注搜索（F3-5）。假数据跨三个年月：
 * 打车 25.50（2026-12，旅行）、买菜 19.99（2025-05，旅行）、副业收入 300.00（2026-11，旅行）、午饭 30.00（无标签）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class SearchAndTagViewTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    /** 关界面（取消还没做完的读取），再等数据库空下来，免得关库时撞上正在进行的读取。 */
    private fun finishLoading() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
    }

    private val taxi = hasText("交通·打车") and hasText("-25.50")
    private val groceries = hasText("餐饮·买菜做饭") and hasText("-19.99")
    private val sideJob = hasText("副业") and hasText("+300.00")
    private val lunch = hasText("餐饮·三餐") and hasText("-30.00")

    private fun add(type: EntryType, cat: String, cents: Long, at: Long, note: String, tags: Set<String> = emptySet()) =
        runBlocking {
            EntryRepository(db, clock = { UiFixture.now }).add(
                ValidEntry(type, cents, Currency.CNY, cents, 1_000_000, db.category(cat).id, at, note, tags),
            )
        }

    private fun seed() {
        add(EntryType.EXPENSE, "打车", 2550, UiFixture.at(2026, 12, 3, 9, 0), "机场打车", setOf("旅行"))
        add(EntryType.EXPENSE, "买菜做饭", 1999, UiFixture.at(2025, 5, 2, 18, 0), "Airport 超市", setOf("旅行"))
        add(EntryType.INCOME, "副业", 30000, UiFixture.at(2026, 11, 20, 12, 0), "游记稿费", setOf("旅行"))
        add(EntryType.EXPENSE, "三餐", 3000, UiFixture.at(2026, 12, 1, 12, 0), "午饭")
        runBlocking { TagRepository(db).getOrCreate("装修") }
    }

    private fun assertAppears(what: String, matcher: SemanticsMatcher) {
        val found = try {
            rule.waitForNode(matcher)
            true
        } catch (e: ComposeTimeoutException) {
            false
        }
        assertTrue("没有出现：$what", found)
    }

    private fun count(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().size

    private fun tap(text: String) {
        assertAppears(text, tappable(text))
        rule.onNode(tappable(text)).performClick()
        rule.waitForIdle()
    }

    private fun openFromHome(item: String) {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        assertAppears("首页", homeTab)
        enter(item)
    }

    private fun enter(item: String) {
        if (item == "搜索") rule.openSearch() else rule.openFromReport(item)
        rule.waitForIdle()
    }

    private fun type(query: String) {
        assertAppears("搜索框", hasSetTextAction())
        rule.onNode(hasSetTextAction()).performTextReplacement(query)
        rule.waitForIdle()
    }

    private fun systemBack() {
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun scrollTo(matcher: SemanticsMatcher) {
        rule.onNode(hasScrollAction()).performScrollToNode(matcher)
    }

    @Test
    fun `picking a tag shows its totals and every entry under it from all months`() {
        seed()
        openFromHome("按标签")
        assertAppears("提示选标签", hasText("选一个标签查看"))
        tap("旅行")
        assertAppears("支出合计", summaryCell("支出", "45.49"))
        assertAppears("收入合计", summaryCell("收入", "300.00"))
        for (row in listOf(taxi, sideJob, groceries)) {
            scrollTo(row)
            assertEquals(1, count(row))
        }
        assertEquals("没打这个标签的账不应出现", 0, count(lunch))
        scrollTo(hasText("2025年5月2日 周五"))
        finishLoading()
    }

    @Test
    fun `a tag with no entries says so`() {
        seed()
        openFromHome("按标签")
        tap("装修")
        assertAppears("空提示", hasText("这个标签下还没有记录"))
        assertAppears("零支出", summaryCell("支出", "0.00"))
        assertEquals(0, count(taxi))
        finishLoading()
    }

    @Test
    fun `with no tags at all the tag page says so`() {
        openFromHome("按标签")
        assertAppears("没有标签的提示", hasText("还没有标签。记账时可以现场新建。"))
        finishLoading()
    }

    @Test
    fun `searching lists only entries whose note contains the keyword, ignoring case`() {
        seed()
        openFromHome("搜索")
        assertAppears("输入提示", hasText("输入备注里的关键字"))
        assertEquals(0, count(lunch))

        type("打车")
        assertAppears("打车", taxi)
        assertEquals(0, count(lunch))
        assertEquals(0, count(groceries))

        type("airport")
        assertAppears("超市", groceries)
        assertEquals(0, count(taxi))

        type("不存在的词")
        assertAppears("空结果提示", hasText("没有找到匹配的记录"))
        assertEquals(0, count(groceries))

        type("")
        assertAppears("输入提示", hasText("输入备注里的关键字"))
        assertEquals(0, count(hasText("没有找到匹配的记录")))
        finishLoading()
    }

    @Test
    fun `a search result opens the edit page and system back returns to the same results, then home`() {
        seed()
        openFromHome("搜索")
        type("打车")
        assertAppears("打车", taxi)
        rule.onNode(taxi).performClick()
        assertAppears("修改页", tappable("删除"))
        assertAppears("原金额", hasText("¥25.50"))

        systemBack()
        assertAppears("回到搜索结果", taxi)
        assertEquals(1, count(hasSetTextAction() and hasText("打车")))

        systemBack()
        assertAppears("首页", homeTab)
        assertEquals(0, count(hasSetTextAction()))
        finishLoading()
    }

    @Test
    fun `deleting from the tag page returns to it with updated totals, and system back goes home`() {
        seed()
        openFromHome("按标签")
        tap("旅行")
        assertAppears("支出合计", summaryCell("支出", "45.49"))
        scrollTo(taxi)
        rule.onNode(taxi).performClick()
        tap("删除")
        assertAppears("确认框", hasText("确定删除这笔记录？"))
        rule.onAllNodes(tappable("删除"))[1].performClick()

        assertAppears("合计更新", summaryCell("支出", "19.99"))
        assertEquals(0, count(taxi))
        systemBack()
        assertAppears("回到报表", selectedTab("报表"))
        systemBack()
        assertAppears("首页", homeTab)
        finishLoading()
    }

    @Test
    fun `opening search again from home starts empty`() {
        seed()
        openFromHome("搜索")
        type("打车")
        assertAppears("打车", taxi)
        rule.onNodeWithContentDescription("返回").performClick()
        assertAppears("首页", homeTab)
        enter("搜索")
        assertAppears("输入提示", hasText("输入备注里的关键字"))
        assertEquals(0, count(taxi))
        finishLoading()
    }
}
