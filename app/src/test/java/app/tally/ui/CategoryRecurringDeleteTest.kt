package app.tally.ui

import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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

/** 分类管理页删周期账用着的分类：给出单独的中文原因，分类还在。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class CategoryRecurringDeleteTest {
    @get:Rule
    val rule = createComposeRule()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    private fun tap(text: String) {
        rule.waitForNode(tappable(text))
        rule.onNode(tappable(text)).performClick()
    }

    // M24-01 (screen)
    @Test
    fun `deleting a category used by a recurring rule explains why`() {
        val id = runBlocking { db.category("考试认证").id }
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO recurring_rule (type, categoryId, currency, originalCents, note, frequency, startDay, paused, createdAt) " +
                "VALUES ('EXPENSE', $id, 'CNY', 100, '', 'MONTHLY', 20800, 0, 1)",
        )
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openFromSettings("分类管理")
        rule.waitUntil(5_000) { rule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasScrollAction()).performScrollToNode(tappable("学习"))
        tap("学习")
        rule.onNode(hasScrollAction()).performScrollToNode(tappable("考试认证"))
        tap("考试认证")
        tap("删除")
        rule.waitForNode(hasText("删除“考试认证”？"))
        tap("删除")
        rule.waitForNode(hasText("有周期账在用这个分类，不能删除。请先修改或删除那条周期账"))
        tap("知道了")
        assertEquals(id, runBlocking { db.category("考试认证").id })
    }
}
