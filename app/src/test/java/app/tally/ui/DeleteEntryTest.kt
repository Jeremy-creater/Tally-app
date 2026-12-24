package app.tally.ui

import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 修改页里删除一笔：先弹确认框；点“取消”什么都不删，点“删除”才删，回到首页数字跟着变。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class DeleteEntryTest {
    @get:Rule
    val rule = createComposeRule()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    private fun count(): Int = runBlocking { db.entryDao().count() }

    // W6-07
    @Test
    fun `delete asks first, cancel keeps the entry, confirm removes it and home updates`() {
        val e1 = runBlocking { UiFixture.seedFDec(db) }
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(summaryCell("支出", "5,140.49"))

        // 打开 E1（12 月 1 日 餐饮·三餐 30.00）
        val e1Row = hasText("餐饮·三餐")
        rule.onNode(hasScrollAction()).performScrollToNode(e1Row)
        rule.onNode(e1Row).performClick()
        rule.waitForNode(tappable("删除"))

        rule.onNode(tappable("删除")).performClick()
        rule.waitForNode(hasText("确定删除这笔记录？"))
        rule.onNode(tappable("取消")).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("确定删除这笔记录？").assertDoesNotExist()
        assertEquals(10, count())
        assertNotNull(runBlocking { db.entryDao().getById(e1) })

        rule.onNode(tappable("删除")).performClick()
        rule.waitForNode(hasText("确定删除这笔记录？"))
        rule.onAllNodesWithText("删除").filterToOne(hasAnyAncestor(isDialog())).performClick()

        rule.waitUntil(5_000) { count() == 9 }
        assertNull(runBlocking { db.entryDao().getById(e1) })
        rule.waitForNode(summaryCell("支出", "5,110.49"))
    }
}
