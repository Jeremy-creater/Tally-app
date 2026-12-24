package app.tally.ui

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 分类管理收起/展开二级分类（F4-4）；标签管理显示每个标签用在几笔账上（F4-5）。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class ManageRedesignTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()

    @After
    fun close() {
        // 先关界面、等正在跑的事务结束，再关库（和 HomeScreenTest 一样）。
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun open(page: String) {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openFromSettings(page)
    }

    private fun count(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private fun toggle(parent: String) {
        rule.waitForNode(tappable(parent))
        rule.onNode(tappable(parent)).performClick()
        rule.waitForIdle()
    }

    @Test
    fun `subcategories stay folded until the parent is tapped, and fold again`() {
        open("分类管理")
        rule.waitForNode(tappable("餐饮"))
        assertEquals(0, count("三餐"))
        assertEquals(0, count("添加二级分类"))

        toggle("餐饮")
        rule.waitForNode(tappable("三餐"))
        rule.waitForNode(tappable("添加二级分类"))

        toggle("餐饮")
        assertEquals(0, count("三餐"))
        assertEquals(0, count("添加二级分类"))
    }

    @Test
    fun `a parent says how many subcategories it has`() {
        open("分类管理")
        val id = runBlocking { db.category("餐饮").id }
        val children = runBlocking { db.categoryDao().getAll() }.count { it.parentId == id }
        rule.waitForNode(tappable("餐饮") and hasText("$children 个二级分类"))
    }

    @Test
    fun `the parent menu is behind its own button`() {
        open("分类管理")
        val menu = hasContentDescription("操作：娱乐")
        rule.waitUntil(5_000) { rule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasScrollAction()).performScrollToNode(menu)
        rule.onNode(menu).performClick()
        rule.waitForNode(tappable("改名"))
        rule.onNode(tappable("隐藏")).performClick()
        rule.waitUntil(5_000) { runBlocking { db.category("娱乐") }.hidden }
    }

    @Test
    fun `each tag shows how many entries use it`() {
        runBlocking {
            UiFixture.seedFDec(db)
            db.tagDao().insert(app.tally.data.entity.TagEntity(name = "装修"))
        }
        val used = runBlocking {
            db.entryDao().getAll().flatMap { db.tagDao().tagsOf(it.id) }.groupingBy { it.name }.eachCount()
        }
        open("标签管理")
        rule.waitForNode(tappable("日本") and hasText("用在 ${used.getValue("日本")} 笔"))
        rule.waitForNode(tappable("旅行") and hasText("用在 ${used.getValue("旅行")} 笔"))
        rule.waitForNode(tappable("装修") and hasText("还没用过"))
    }
}
