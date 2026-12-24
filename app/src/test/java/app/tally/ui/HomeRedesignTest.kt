package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.category.CategoryBadges
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.notify.EntrySource
import app.tally.data.BudgetRepository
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

/** F3-1、F3-3、F3-7、F3-8：记账页的大汇总卡、预算条、每天一张卡片、分类标记和来源标签。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
// 用真实的字体尺寸排版：“不用滚动就看得到”这类检查在默认的简化绘制下字高偏大很多
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeRedesignTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun add(
        cat: String,
        cents: Long,
        at: Long,
        source: EntrySource? = null,
        note: String = "",
        type: EntryType = EntryType.EXPENSE,
    ) = runBlocking {
        db.entryDao().insert(
            EntryEntity(
                type = type, cnyCents = cents, currency = Currency.CNY, originalCents = cents, rateMicros = 1_000_000,
                categoryId = db.category(cat).id, occurredAt = at, note = note, createdAt = at, source = source,
            ),
        )
    }

    private fun day(d: Int, h: Int = 9, m: Int = 0) = UiFixture.at(2026, 12, d, h, m)

    private fun count(m: SemanticsMatcher, unmerged: Boolean = false) =
        rule.onAllNodes(m, useUnmergedTree = unmerged).fetchSemanticsNodes().size

    private fun appears(what: String, m: SemanticsMatcher, unmerged: Boolean = false) {
        val found = try {
            rule.waitUntil(5_000) { count(m, unmerged) > 0 }
            true
        } catch (e: ComposeTimeoutException) {
            false
        }
        assertTrue("没有出现：$what", found)
    }

    private fun start() {
        rule.setContent { TallyApp(container) }
        appears("记账页", homeTab)
    }

    private fun scrollTo(m: SemanticsMatcher) {
        rule.onNode(hasScrollAction()).performScrollToNode(m)
    }

    private fun today(amount: String) = hasText("今日支出") and hasText(amount)
    private val anyToday = hasText("今日支出")

    private fun top(m: SemanticsMatcher) = rule.onNode(m).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun `the current month shows today's expense and the month figures, another month does not`() {
        add("三餐", 1200, day(8, 8))
        add("三餐", 3400, day(7, 23, 59))
        add("工资", 500_000, day(8, 9), type = EntryType.INCOME)
        add("日用品", 100, UiFixture.at(2026, 11, 8, 9, 0))
        start()
        appears("今日支出 12.00", today("12.00"))
        appears("本月支出", hasText("本月") and hasText("支出") and hasText("46.00"))
        appears("本月收入", hasText("本月") and hasText("收入") and hasText("5,000.00"))
        appears("结余", summaryCell("结余", "4,954.00"))

        rule.onNodeWithContentDescription("上一月").performClick()
        appears("十一月支出", summaryCell("支出", "1.00"))
        rule.waitForIdle()
        assertEquals(0, count(anyToday))
        assertEquals("别的月份不写“本月”", 0, count(hasText("本月", substring = true)))

        rule.onNodeWithContentDescription("下一月").performClick()
        appears("回到当月", today("12.00"))
    }

    @Test
    fun `today's expense starts again after midnight`() {
        add("三餐", 1200, day(8, 8))
        add("三餐", 500, day(9, 0))
        start()
        appears("12.00", today("12.00"))
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        now = day(9, 0, 1)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        appears("5.00", today("5.00"))

        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        now = day(10, 0, 1)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        appears("0.00", today("0.00"))
    }

    @Test
    fun `each day is one card holding only its own totals and rows`() {
        add("三餐", 3000, day(8, 8), note = "早饭")
        add("打车", 2550, day(8, 9, 30))
        add("工资", 100_000, day(3, 9), type = EntryType.INCOME)
        add("日用品", 999, day(3, 10))
        start()
        val first = hasTestTag("day-2026-12-08")
        val second = hasTestTag("day-2026-12-03")
        val meals = hasText("餐饮·三餐") and hasText("-30.00") and hasText("08:00 | 早饭")
        val taxi = hasText("交通·打车") and hasText("-25.50") and hasText("09:30")

        appears("数据读完", today("55.50"))
        scrollTo(hasText("12月8日 今日"))
        for ((what, m) in listOf("标题" to hasText("12月8日 今日"), "合计" to hasText("支 55.50  收 0.00"), "早饭" to meals, "打车" to taxi)) {
            appears("今天卡片里的$what", m and hasAnyAncestor(first))
        }
        scrollTo(hasText("购物·日用品"))
        for (m in listOf(hasText("12月3日 周四"), hasText("支 9.99  收 1,000.00"), hasText("工资") and hasText("+1,000.00"), hasText("购物·日用品") and hasText("-9.99"))) {
            appears("三号卡片 ${m.description}", m and hasAnyAncestor(second))
        }
        assertEquals(0, count(hasText("购物·日用品") and hasAnyAncestor(first)))
        assertEquals(0, count(hasText("餐饮·三餐") and hasAnyAncestor(second)))
    }

    private val wechat = hasText("微信自动记账")
    private val alipay = hasText("支付宝自动记账")
    private val anyTag = hasText("自动记账", substring = true)

    private fun row(category: String, amount: String) = hasText(category) and hasText(amount) and hasClickAction()

    @Test
    fun `rows from notifications carry their source tag, manual rows none, and it stays after editing`() {
        add("三餐", 100, day(8, 8), EntrySource.WECHAT, note = "假商户甲")
        add("打车", 200, day(8, 7), EntrySource.ALIPAY, note = "假商户乙")
        add("日用品", 300, day(8, 6), note = "假商户丙")
        start()
        appears("微信标签", row("餐饮·三餐", "-1.00") and wechat)
        appears("支付宝标签", row("交通·打车", "-2.00") and alipay)
        appears("手动记的", row("购物·日用品", "-3.00"))
        assertEquals(0, count(row("购物·日用品", "-3.00") and anyTag))
        assertEquals(0, count(row("餐饮·三餐", "-1.00") and alipay))

        rule.onNode(row("餐饮·三餐", "-1.00")).performClick()
        appears("修改页", tappable("删除"))
        rule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("改过的备注")
        rule.onNode(tappable("保存")).performClick()
        appears("改完标签还在", row("餐饮·三餐", "-1.00") and wechat and hasText("改过的备注", substring = true))

        rule.openSearch()
        appears("搜索框", hasSetTextAction())
        rule.onNode(hasSetTextAction()).performTextReplacement("假商户")
        appears("搜索结果里也有标签", row("交通·打车", "-2.00") and alipay)
        assertEquals(0, count(row("购物·日用品", "-3.00") and anyTag))
    }

    private fun id(name: String) = runBlocking { db.category(name).id }

    private fun badgeTag(icon: String, parent: String) = "badge:$icon:${CategoryBadges.colorIndex(id(parent))}"

    private fun badgeIn(icon: String, parent: String, label: String) =
        hasTestTag(badgeTag(icon, parent)) and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText(label)))

    @Test
    fun `category buttons, rows and the record page show the badge in the parent's color`() {
        add("打车", 200, day(8, 7))
        start()
        appears("常用分类的标记", badgeIn("🍜", "餐饮", "餐饮"), unmerged = true)
        appears("常用分类的标记", badgeIn("🚗", "交通", "交通"), unmerged = true)
        scrollTo(hasText("交通·打车"))
        appears("明细行的标记（二级用自己的图标、一级的颜色）", badgeIn("🚕", "交通", "交通·打车"), unmerged = true)

        rule.onNode(plusButton).performClick()
        appears("记账页", tappable("保存"))
        appears("记账页一级分类", badgeIn("🚗", "交通", "交通"), unmerged = true)
        rule.onNode(tappable("交通")).performClick()
        appears("记账页二级分类", badgeIn("🚕", "交通", "打车"), unmerged = true)
    }

    @Test
    fun `pending, summary, budget, common categories and days come in that order without scrolling away the buttons`() {
        add("三餐", 7499, day(8, 8))
        runBlocking {
            BudgetRepository(db).save(
                10_000, listOf("餐饮", "居住", "交通", "购物", "学习", "娱乐").associate { id(it) to 10_000L },
            )
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO pending_payment (identity, type, cents, merchant, occurredAt, createdAt, source) " +
                    "VALUES ('fake-1', 'EXPENSE', 100, '假商户', ${day(8, 9)}, ${day(8, 9)}, 'WECHAT')",
            )
        }
        start()
        val pending = hasText("待确认 1 笔")
        val chip = tappable("医疗健康")
        appears("待确认卡", pending)
        appears("常用分类", chip)
        appears("预算", hasText("本月预算"))
        rule.onNode(chip).assertIsDisplayed()
        rule.onNode(plusButton).assertIsDisplayed()
        val tops = listOf(top(pending), top(today("74.99")), top(hasText("本月预算")), top(chip))
        assertEquals("顺序应是待确认、汇总、预算、常用分类：$tops", tops.sorted(), tops)
        scrollTo(hasTestTag("day-2026-12-08"))
        appears("当天卡片", hasTestTag("day-2026-12-08"))
    }

    // 数据读完后才多出来的待确认卡片，不能跑到屏幕上面看不见的地方
    @Test
    fun `the pending card is on screen when the page opens`() {
        // 账多到能滚动时才会出问题
        for (d in 1..8) add("三餐", 100L * d, day(d))
        runBlocking {
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO pending_payment (identity, type, cents, merchant, occurredAt, createdAt, source) " +
                    "VALUES ('fake-2', 'EXPENSE', 100, '假商户', ${day(8, 9)}, ${day(8, 9)}, 'ALIPAY')",
            )
        }
        start()
        val pending = hasText("待确认 1 笔")
        appears("待确认卡", pending)
        rule.waitForIdle()
        rule.onNode(pending).assertIsDisplayed()
    }

    @Test
    fun `the budget line says how much is left, or how much over`() {
        add("三餐", 7500, day(8, 8))
        runBlocking { BudgetRepository(db).save(10_000, emptyMap()) }
        start()
        val line = hasText("总预算") and hasText("75.00 / 100.00")
        appears("剩余", line and hasText("月预算剩余 25.00") and hasText("已用 75%"))

        add("三餐", 5000, day(8, 9))
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        appears("超支", hasText("总预算") and hasText("月预算超出 25.00") and hasText("超支 125%"))
    }
}
