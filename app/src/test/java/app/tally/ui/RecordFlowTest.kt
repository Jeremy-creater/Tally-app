package app.tally.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 记一笔：首页点“记一笔”→ 输金额 → 选分类 → 保存，数据库里多一笔对的账。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class RecordFlowTest {
    @get:Rule
    val rule = createComposeRule()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    private fun open() {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
    }

    private fun type(vararg keys: String) = keys.forEach { rule.onNode(tappable(it)).performClick() }

    private fun count(): Int = runBlocking { db.entryDao().count() }

    // W6-01
    @Test
    fun `typing 12 point 3 with 餐饮 and saving stores one 1230-cent expense and returns home`() {
        open()
        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("餐饮"))
        type("1", "2", ".", "3")
        rule.onNode(tappable("餐饮")).performClick()
        rule.onNode(tappable("保存")).performClick()

        rule.waitUntil(5_000) { count() == 1 }
        rule.waitForNode(homeTab)
        // 等首页把新记录读完显示出来，免得测试结束关库时首页还在后台读库（偶发 Database is closed）
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("12.30", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val stored = runBlocking { db.entryDao().getAll() }.single()
        val dining = runBlocking { db.category("餐饮") }
        assertEquals(EntryType.EXPENSE, stored.type)
        assertEquals(1230L, stored.cnyCents)
        assertEquals(1230L, stored.originalCents)
        assertEquals(Currency.CNY, stored.currency)
        assertEquals(dining.id, stored.categoryId)
        assertEquals(UiFixture.now, stored.occurredAt)
    }

    // W6-02
    @Test
    fun `save stays disabled without an amount or without a category and nothing is stored`() {
        open()
        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("餐饮"))
        rule.onNode(tappable("保存")).assertIsNotEnabled()

        type("5")
        rule.onNode(tappable("保存")).assertIsNotEnabled()
        rule.onNodeWithText("请选择分类").assertExists()
        rule.onNode(tappable("保存")).performClick()

        rule.waitForIdle()
        assertEquals(0, count())
    }

    // W6-03
    @Test
    fun `after saving with 餐饮 the next record preselects 餐饮`() {
        open()
        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("餐饮"))
        type("1", "2", ".", "3")
        rule.onNode(tappable("餐饮")).performClick()
        rule.onNode(tappable("保存")).performClick()
        rule.waitUntil(5_000) { count() == 1 }
        rule.waitForNode(homeTab)

        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("餐饮"))
        rule.onNode(tappable("餐饮")).assertIsSelected()
        type("8")
        rule.onNode(tappable("保存")).assertIsEnabled()
    }

    // Added: a foreign currency with no rate set says what to do and cannot be saved.
    @Test
    fun `US dollars without a rate show a hint and save stays disabled`() {
        open()
        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("餐饮"))
        type("5")
        rule.onNode(tappable("餐饮")).performClick()
        rule.onNode(tappable("保存")).assertIsEnabled()

        rule.onNode(tappable("人民币")).performClick()
        rule.waitForNode(tappable("美元"))
        rule.onNode(tappable("美元")).performClick()

        rule.waitForNode(hasText("请先在设置里填写美元汇率"))
        rule.onNode(tappable("保存")).assertIsNotEnabled()
        assertEquals(0, count())
    }
}
