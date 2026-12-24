package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.notify.EntrySource
import app.tally.data.BudgetRepository
import app.tally.data.BudgetSaveResult
import app.tally.data.category
import app.tally.data.entity.EntryEntity
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 窄屏（360dp）加大字号时，分类名、金额、日期、底栏文字都要完整可读。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LargeFontLayoutTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun add(cat: String, cents: Long, source: EntrySource? = null, type: EntryType = EntryType.EXPENSE) = runBlocking {
        val at = UiFixture.at(2026, 12, 8, 8, 0)
        db.entryDao().insert(
            EntryEntity(
                type = type, cnyCents = cents, currency = Currency.CNY, originalCents = cents, rateMicros = 1_000_000,
                categoryId = db.category(cat).id, occurredAt = at, note = "", createdAt = at, source = source,
            ),
        )
    }

    private fun start() {
        add("三餐", 123_456, EntrySource.ALIPAY)
        add("房贷", 1_234_567_890)
        add("工资", 9_876_543_210, type = EntryType.INCOME)
        val saved = runBlocking { BudgetRepository(db).save(99_999_999, mapOf(db.category("医疗健康").id to 88_888_888L)) }
        assertEquals(BudgetSaveResult.Ok, saved)
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(hasText("今日支出") and hasText("12,346,913.46"))
    }

    /** 屏幕上（可能要先滚到）文字正好是 [text] 的每一处：只占一行，没有被截掉或省略。 */
    private fun whole(text: String, scroll: Boolean = true, target: SemanticsMatcher = hasText(text), near: SemanticsMatcher = target) {
        val m = near
        if (scroll) rule.onNode(hasScrollAction()).performScrollToNode(target)
        val nodes = rule.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("没有出现：$text", nodes.isNotEmpty())
        for (node in nodes) {
            val results = mutableListOf<TextLayoutResult>()
            rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results) }
            val r = results.single()
            assertEquals("“$text”应只占一行", 1, r.lineCount)
            assertEquals("“$text”后面被裁掉了", text.length, r.getLineEnd(0, visibleEnd = true))
            assertTrue("“$text”被省略了", !r.isLineEllipsized(0))
            assertTrue("“$text”宽度放不下", r.getLineRight(0) <= node.size.width + 1f)
            assertTrue("“$text”高度被截：${node.size.height} < ${r.multiParagraph.height}", node.size.height + 1f >= r.multiParagraph.height)
        }
    }

    private fun checkHome(scale: Float) {
        assertEquals(scale, rule.activity.resources.configuration.fontScale, 0.001f)
        start()
        for (label in listOf("记账", "报表", "预算", "设置")) whole(label, scroll = false)
        rule.onNode(plusButton).assertIsDisplayed()
        // 顶上的月份和账本名挤在一行，月份不能折行（F18-6）
        whole("2026年12月", scroll = false)
        // 今日支出和本月支出是同一个数
        whole("12,346,913.46")
        whole("98,765,432.10")
        whole("86,418,518.64")
        // 常用分类按钮上也有这个名字（那里放不下会缩小或省略），这里只看预算卡里的
        val percent = hasText("%", substring = true)
        whole("医疗健康", target = hasText("本月预算"), near = hasText("医疗健康") and hasAnySibling(percent))
        whole("12月8日 今日")
        whole("餐饮·三餐")
        whole("支付宝自动记账")
    }

    /** 报表“年”这一档的大数字：支出合计、结余、收入合计各占一行。 */
    private fun checkReport() {
        start()
        rule.openTab("报表")
        rule.press(tier("年"))
        rule.waitForNode(total("12,346,913.46"))
        whole("12,346,913.46", scroll = false, near = hasTestTag("report-total"), target = hasTestTag("report-total"))
        whole("1,028,909.46", scroll = false)
        whole("+86,418,518.64", scroll = false)
        rule.press(tier("收入"))
        rule.waitForNode(total("98,765,432.10"))
        whole("98,765,432.10", scroll = false, near = hasTestTag("report-total"), target = hasTestTag("report-total"))
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.3f)
    fun `home stays readable at font scale 1 point 3`() = checkHome(1.3f)

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.5f)
    fun `home stays readable at font scale 1 point 5`() = checkHome(1.5f)

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.3f)
    fun `report totals stay on one line at font scale 1 point 3`() = checkReport()

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.5f)
    fun `report totals stay on one line at font scale 1 point 5`() = checkReport()
}
