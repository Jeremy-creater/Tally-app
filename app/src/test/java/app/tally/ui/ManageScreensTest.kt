package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.guide.GuideContent
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 从“设置”进入分类管理、标签管理、记账说明；操作结果落到数据库，出错时有中文提示。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class ManageScreensTest {
    @get:Rule
    val rule = createComposeRule()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    private fun openFromMenu(item: String) {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openFromSettings(item)
    }

    /** 在列表里滚到这一行并点开它的操作菜单。 */
    private fun tapRow(name: String) {
        val row = tappable(name)
        // 列表框比数据先出现，等到真能滚到这一行再点。
        rule.waitUntil(5_000) {
            runCatching { rule.onNode(hasScrollAction()).performScrollToNode(row) }.isSuccess
        }
        rule.onNode(row).performClick()
    }

    /** 打开一级分类的“⋮”菜单。 */
    private fun parentMenu(name: String) {
        val button = hasContentDescription("操作：$name")
        rule.waitUntil(5_000) {
            runCatching { rule.onNode(hasScrollAction()).performScrollToNode(button) }.isSuccess
        }
        rule.onNode(button).performClick()
    }

    private fun choose(action: String) {
        rule.waitForNode(tappable(action))
        rule.onNode(tappable(action)).performClick()
    }

    private val nameField: SemanticsMatcher = hasSetTextAction() and hasText("名称")

    private fun typeName(text: String) {
        rule.waitForNode(nameField)
        rule.onNode(nameField).performTextReplacement(text)
        rule.onNode(tappable("确定")).performClick()
    }

    // W7-17 (screen)
    @Test
    fun `guide screen shows the five rules`() {
        openFromMenu("记账说明")
        rule.waitForNode(hasText("房贷、车贷每月还款"))
        assertEquals(5, GuideContent.rules.size)
        for (r in GuideContent.rules) {
            rule.onNode(hasScrollAction()).performScrollToNode(hasText(r.how))
            rule.onNodeWithText(r.situation).assertExists()
            rule.onNodeWithText(r.how).assertExists()
        }
    }

    @Test
    fun `add a child category under 餐饮`() {
        openFromMenu("分类管理")
        tapRow("餐饮")
        choose("添加二级分类")
        typeName("外卖")
        rule.waitUntil(5_000) { runBlocking { db.categoryDao().findByName("外卖") }.isNotEmpty() }
        val takeaway = runBlocking { db.category("外卖") }
        assertEquals(runBlocking { db.category("餐饮").id }, takeaway.parentId)
        assertEquals(EntryType.EXPENSE, takeaway.type)
        rule.waitForNode(tappable("外卖"))
    }

    @Test
    fun `bad names are refused with a message`() {
        openFromMenu("分类管理")
        tapRow("餐饮")
        choose("添加二级分类")
        typeName("  ")
        rule.waitForNode(hasText("名称不能为空"))
        rule.onNode(nameField).performTextReplacement("三餐")
        rule.onNode(tappable("确定")).performClick()
        rule.waitForNode(hasText("已有同名分类"))
        rule.onNode(nameField).performTextReplacement("饭".repeat(21))
        rule.onNode(tappable("确定")).performClick()
        rule.waitForNode(hasText("最多 20 个字"))
        assertEquals(60, runBlocking { db.categoryDao().count() })
    }

    @Test
    fun `deleting a used category is refused with an explanation`() {
        runBlocking { UiFixture.seedFDec(db) }
        openFromMenu("分类管理")
        tapRow("餐饮")
        tapRow("三餐")
        choose("删除")
        rule.waitForNode(hasText("删除“三餐”？"))
        rule.onNode(tappable("删除")).performClick()
        rule.waitForNode(hasText("这个分类下还有记录，不能删除，可以改为隐藏"))
        rule.onNode(tappable("知道了")).performClick()
        assertNotNull(runBlocking { db.categoryDao().findByName("三餐").singleOrNull() })
    }

    @Test
    fun `an unused category can be deleted after confirming`() {
        openFromMenu("分类管理")
        tapRow("学习")
        tapRow("考试认证")
        choose("删除")
        rule.waitForNode(hasText("删除“考试认证”？"))
        rule.onNode(tappable("删除")).performClick()
        rule.waitUntil(5_000) { runBlocking { db.categoryDao().count() } == 59 }
        assertTrue(runBlocking { db.categoryDao().findByName("考试认证") }.isEmpty())
    }

    @Test
    fun `hide and unhide a parent`() {
        openFromMenu("分类管理")
        parentMenu("娱乐")
        choose("隐藏")
        rule.waitUntil(5_000) { runBlocking { db.category("娱乐") }.hidden }
        rule.waitForNode(hasText("已隐藏"))
        parentMenu("娱乐")
        choose("取消隐藏")
        rule.waitUntil(5_000) { !runBlocking { db.category("娱乐") }.hidden }
    }

    @Test
    fun `move a parent up`() {
        openFromMenu("分类管理")
        parentMenu("交通")
        choose("上移")
        rule.waitUntil(5_000) {
            runBlocking { db.categoryDao().parents(EntryType.EXPENSE) }.take(3).map { it.name } == listOf("餐饮", "交通", "居住")
        }
        parentMenu("交通")
        choose("下移")
        rule.waitUntil(5_000) {
            runBlocking { db.categoryDao().parents(EntryType.EXPENSE) }.take(3).map { it.name } == listOf("餐饮", "居住", "交通")
        }
    }

    @Test
    fun `income tab lists income categories and adds a parent there`() {
        openFromMenu("分类管理")
        rule.waitForNode(tappable("收入"))
        rule.onNode(tappable("收入")).performClick()
        rule.waitForNode(tappable("年终奖"))
        rule.onNode(tappable("添加一级分类")).performClick()
        typeName("利息收入")
        rule.waitUntil(5_000) { runBlocking { db.categoryDao().findByName("利息收入") }.isNotEmpty() }
        val added = runBlocking { db.category("利息收入") }
        assertEquals(EntryType.INCOME, added.type)
        assertEquals(null, added.parentId)
    }

    @Test
    fun `rename a tag, refuse a duplicate, delete only after confirming`() {
        runBlocking { UiFixture.seedFDec(db) }
        openFromMenu("标签管理")
        tapRow("日本")
        choose("改名")
        typeName("旅行")
        rule.waitForNode(hasText("已有同名标签"))
        rule.onNode(tappable("取消")).performClick()

        tapRow("日本")
        choose("改名")
        typeName("东京")
        rule.waitUntil(5_000) { runBlocking { db.tagDao().findByName("东京") } != null }

        tapRow("旅行")
        choose("删除")
        rule.waitForNode(hasText("删除标签“旅行”？"))
        rule.onNode(tappable("取消")).performClick()
        rule.waitForIdle()
        assertNotNull(runBlocking { db.tagDao().findByName("旅行") })

        tapRow("旅行")
        choose("删除")
        rule.waitForNode(hasText("删除标签“旅行”？"))
        rule.onNode(tappable("删除")).performClick()
        rule.waitUntil(5_000) { runBlocking { db.tagDao().count() } == 1 }
        assertEquals(10, runBlocking { db.entryDao().count() })
    }
}
