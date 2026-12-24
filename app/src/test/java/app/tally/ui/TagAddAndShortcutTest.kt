package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** FX-5：标签管理里新增标签（F4-2）；首页点常用分类直接记账（F1-3）。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class TagAddAndShortcutTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()

    /** 先关界面（取消还没做完的读取），再等数据库空下来，免得关库时撞上正在进行的读取。 */
    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun open() {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
    }

    private fun tap(text: String) {
        rule.waitForNode(tappable(text))
        rule.onNode(tappable(text)).performClick()
    }

    /** 首页的常用分类按钮：和下面的占比行区分开（占比行带百分号）。 */
    private fun shortcut(name: String): SemanticsMatcher = tappable(name) and !hasText("%", substring = true)

    private fun tapShortcut(name: String) {
        rule.waitForNode(shortcut(name))
        rule.onNode(shortcut(name)).performClick()
    }

    private fun shortcutCount(name: String) = rule.onAllNodes(shortcut(name)).fetchSemanticsNodes().size

    private fun entries() = runBlocking { db.entryDao().getAll() }

    private fun categoryId(name: String) = runBlocking { db.category(name).id }

    private fun add(cat: String, at: Long = UiFixture.at(2026, 12, 1, 12, 0)) = runBlocking {
        EntryRepository(db, clock = { UiFixture.now }).add(
            ValidEntry(EntryType.EXPENSE, 100, Currency.CNY, 100, 1_000_000, db.category(cat).id, at, "", emptySet()),
        )
    }

    private val nameField: SemanticsMatcher = hasSetTextAction() and hasText("名称")

    @Test
    fun `add a tag in tag management, refusing blank and duplicate names`() {
        open()
        rule.openFromSettings("标签管理")
        tap("添加标签")
        rule.waitForNode(nameField)
        rule.onNode(nameField).performTextReplacement("  出差  报销 ")
        tap("确定")
        rule.waitForNode(tappable("出差 报销"))
        assertEquals(listOf("出差 报销"), runBlocking { db.tagDao().getAll() }.map { it.name })

        tap("添加标签")
        rule.waitForNode(nameField)
        rule.onNode(nameField).performTextReplacement("出差 报销")
        tap("确定")
        rule.waitForNode(hasText("已有同名标签"))
        rule.onNode(nameField).performTextReplacement("   ")
        tap("确定")
        rule.waitForNode(hasText("名称不能为空"))
        assertEquals(1, runBlocking { db.tagDao().count() })
    }

    @Test
    fun `choosing delete closes the rename box of that tag so it cannot be confirmed afterwards`() {
        runBlocking { db.tagDao().insert(app.tally.data.entity.TagEntity(name = "出差")) }
        open()
        rule.openFromSettings("标签管理")
        tap("出差")
        tap("改名")
        rule.waitForNode(nameField)
        rule.onNode(tappable("出差") and !hasSetTextAction()).performClick()
        tap("删除")
        rule.waitForNode(hasText("删除标签“出差”？"))
        rule.waitForIdle()
        assertEquals("改名框还开着", 0, rule.onAllNodes(hasText("改名：出差")).fetchSemanticsNodes().size)
    }

    @Test
    fun `tapping a home category records an expense in it even if another was used last`() {
        open()
        rule.waitForNode(plusButton)
        rule.onNode(plusButton).performClick()
        tap("餐饮")
        tap("5")
        tap("保存")
        rule.waitForNode(summaryCell("支出", "5.00"))

        tapShortcut("交通")
        rule.waitForNode(tappable("保存"))
        rule.onNode(tappable("交通")).assertIsSelected()
        tap("8")
        tap("保存")
        rule.waitForNode(summaryCell("支出", "13.00"))

        val saved = entries().single { it.cnyCents == 800L }
        assertEquals(categoryId("交通"), saved.categoryId)
        assertEquals(EntryType.EXPENSE, saved.type)
    }

    @Test
    fun `a home category left unsaved does not stick to the next record`() {
        open()
        rule.waitForNode(plusButton)
        rule.onNode(plusButton).performClick()
        tap("餐饮")
        tap("5")
        tap("保存")
        rule.waitForNode(summaryCell("支出", "5.00"))

        tapShortcut("购物")
        rule.waitForNode(tappable("保存"))
        rule.onNode(tappable("购物")).assertIsSelected()
        rule.onNodeWithContentDescription("返回").performClick()

        rule.waitForNode(plusButton)
        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("保存"))
        rule.onNode(tappable("餐饮")).assertIsSelected()
    }

    @Test
    fun `home categories follow recent use and leave out hidden ones`() {
        add("书籍")
        runBlocking { db.categoryDao().update(db.category("餐饮").copy(hidden = true)) }
        open()
        rule.waitForNode(shortcut("学习"))
        for (name in listOf("学习", "居住", "交通", "购物", "通讯订阅", "医疗健康")) {
            assertEquals(name, 1, shortcutCount(name))
        }
        assertEquals(0, shortcutCount("餐饮"))
        assertEquals(0, shortcutCount("娱乐"))
    }
}
