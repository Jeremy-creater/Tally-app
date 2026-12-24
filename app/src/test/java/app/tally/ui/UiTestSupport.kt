package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasText
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.TallyDatabase
import app.tally.data.category
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers

/** 界面测试共用：固定时区、固定“现在”（2026-12-08 10:00 上海时间）、F-DEC 假数据、等待工具。 */
object UiFixture {
    val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    val now: Long = at(2026, 12, 8, 10, 0)

    /** 报表计算就地做：界面测试的“等空闲”看不到后台线程。 */
    fun container(db: TallyDatabase): AppContainer =
        AppContainer(db, clock = { now }, zone = zone, computeDispatcher = Dispatchers.Unconfined)

    private suspend fun add(db: TallyDatabase, type: EntryType, cat: String, cents: Long, at: Long, tags: Set<String> = emptySet()): Long =
        EntryRepository(db, clock = { now }).add(ValidEntry(type, cents, Currency.CNY, cents, 1_000_000, db.category(cat).id, at, "", tags))

    /** F-DEC（假数据）：10 笔账，含月边界上的三笔；娱乐设成隐藏。返回 E1 的 id。 */
    suspend fun seedFDec(db: TallyDatabase): Long {
        val x = EntryType.EXPENSE
        val i = EntryType.INCOME
        val e1 = add(db, x, "三餐", 3000, 1_796_081_400_000)
        add(db, x, "餐饮", 2500, at(2026, 12, 1, 12, 0))
        add(db, x, "打车", 2550, at(2026, 12, 3, 9, 0), setOf("旅行"))
        add(db, x, "房贷", 500000, at(2026, 12, 15, 10, 0))
        add(db, x, "买菜做饭", 1999, at(2026, 12, 3, 18, 0), setOf("旅行", "日本"))
        add(db, i, "工资", 1200000, at(2026, 12, 10, 9, 0))
        add(db, i, "副业", 30001, 1_798_732_799_999)
        add(db, x, "日用品", 100, 1_796_054_399_999)
        add(db, x, "日用品", 777, 1_798_732_800_000)
        add(db, x, "游戏", 4000, at(2026, 12, 20, 20, 0))
        db.categoryDao().update(db.category("娱乐").copy(hidden = true))
        return e1
    }
}

/** 等到界面上出现符合条件的节点（数据库读写在后台线程，界面要等一下才更新）。 */
fun ComposeTestRule.waitForNode(matcher: SemanticsMatcher, timeoutMs: Long = 5_000) =
    waitUntil(timeoutMs) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

/** 能点的、文字正好是 [text] 的节点（键盘按键、分类块、按钮）。 */
fun tappable(text: String): SemanticsMatcher = hasText(text) and hasClickAction()

/** 首页汇总卡里的一格：标签（支出/收入/结余）和金额在同一个节点里。 */
fun summaryCell(label: String, amount: String): SemanticsMatcher = hasText(label) and hasText(amount)

/** 底栏中间的大加号“记一笔”：不带文字，按读屏说明找。 */
val plusButton: SemanticsMatcher = hasContentDescription("记一笔") and hasClickAction()

/** 底部导航里的一个页签（记账 / 报表 / 预算 / 设置）。 */
fun bottomTab(name: String): SemanticsMatcher = hasText(name) and isSelectable()

/** 停在这个页签上。锁屏、记一笔页和各子页面都没有底部导航。 */
fun selectedTab(name: String): SemanticsMatcher = bottomTab(name) and isSelected()

/** “在首页”：底部导航的“记账”处于选中状态。 */
val homeTab: SemanticsMatcher = selectedTab("记账")

fun ComposeTestRule.openTab(name: String) {
    waitForNode(bottomTab(name))
    onNode(bottomTab(name)).performClick()
    waitForNode(selectedTab(name))
}

/** 设置页里的一行（页面可滚动，先滚到再点）。 */
fun ComposeTestRule.openFromSettings(item: String) {
    openTab("设置")
    waitForNode(tappable(item))
    onNode(tappable(item)).performScrollTo().performClick()
}

/** 报表页里的“按标签”。 */
fun ComposeTestRule.openFromReport(item: String) {
    openTab("报表")
    waitForNode(tappable(item))
    onNode(tappable(item)).performClick()
}

/** 记账页顶部的搜索按钮。 */
fun ComposeTestRule.openSearch() {
    val search = hasContentDescription("搜索") and hasClickAction()
    waitForNode(search)
    onNode(search).performClick()
}
