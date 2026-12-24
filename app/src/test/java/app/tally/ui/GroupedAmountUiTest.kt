package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.BudgetRepository
import app.tally.data.EntryRepository
import app.tally.data.IncomingNotification
import app.tally.data.SettingsRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.data.insertRule
import app.tally.notify.WECHAT
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** F3-14：界面上显示的金额带千分位，输入框和存下来的数不带。全部假数据；“现在”是 2026-12-08 10:00。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class GroupedAmountUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private val container = UiFixture.container(db)
    private val today = UiFixture.at(2026, 12, 8, 9, 0)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    // --- 数据 ---

    private fun add(
        category: String,
        cents: Long,
        type: EntryType = EntryType.EXPENSE,
        note: String = "超市",
        currency: Currency = Currency.CNY,
        original: Long = cents,
        rate: Long = 1_000_000,
    ): Long = runBlocking {
        EntryRepository(db, clock = { today }).add(
            ValidEntry(type, cents, currency, original, rate, db.category(category).id, today, note, setOf("旅行")),
        )
    }

    private fun seedBig() {
        add("三餐", 123_456)
        add("房贷", 100_000)
        add("工资", 900_000, EntryType.INCOME)
    }

    /** US$2,000.00，按 7.1234 折合 14,246.80 元。 */
    private fun seedUsd() = add("三餐", 1_424_680, currency = Currency.USD, original = 200_000, rate = 7_123_400)

    private fun pendingPayment(yuan: String) = runBlocking {
        container.notifications.setEnabled(true)
        val at = UiFixture.at(2026, 12, 8, 9, 30)
        container.notifications.ingest(IncomingNotification(WECHAT, "微信支付", "已支付¥$yuan", whenMillis = at, postTime = at))
    }

    private fun entries() = runBlocking { db.entryDao().getAll() }

    // --- 界面 ---

    private fun open() {
        rule.setContent { TallyApp(container) }
        rule.waitForNode(homeTab)
    }

    private fun see(m: SemanticsMatcher) {
        rule.waitForIdle()
        rule.onNode(m).assertExists()
    }

    private fun seeAny(m: SemanticsMatcher) {
        rule.waitForIdle()
        assertTrue("没有出现：${m.description}", rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty())
    }

    private fun tap(m: SemanticsMatcher) {
        rule.waitForNode(m)
        rule.onNode(m).performClick()
    }

    private fun back() {
        rule.onNodeWithContentDescription("返回").performClick()
    }

    private val searchField = hasSetTextAction() and hasText("备注关键字")

    private fun search(text: String) {
        rule.openSearch()
        rule.waitForNode(searchField)
        rule.onNode(searchField).performTextReplacement(text)
        rule.waitForNode(hasText("餐饮·三餐"))
    }

    private fun tagView() {
        rule.openFromReport("按标签")
        tap(tappable("旅行"))
        rule.waitForNode(hasText("餐饮·三餐"))
    }

    // M1-08
    @Test
    fun `home card day header and rows group thousands`() {
        seedBig()
        open()
        rule.waitForNode(hasText("工资"))
        see(hasText("今日支出") and hasText("2,234.56"))
        see(summaryCell("支出", "2,234.56") and !hasText("今日支出"))
        see(summaryCell("收入", "9,000.00"))
        see(summaryCell("结余", "6,765.44"))
        see(hasText("支 2,234.56  收 9,000.00"))
        see(hasText("餐饮·三餐") and hasText("-1,234.56"))
        see(hasText("居住·房贷") and hasText("-1,000.00"))
        see(hasText("工资") and hasText("+9,000.00"))
    }

    // M1-09
    @Test
    fun `budget card search and tag view group thousands`() {
        seedBig()
        runBlocking { BudgetRepository(db).save(500_000, emptyMap()) }
        open()
        rule.waitForNode(hasText("本月预算"))
        see(hasText("总预算") and hasText("2,234.56 / 5,000.00"))
        see(hasText("2,765.44", substring = true))

        search("超市")
        see(hasText("餐饮·三餐") and hasText("-1,234.56"))
        see(hasText("支 2,234.56  收 9,000.00"))
        back()
        rule.waitForNode(homeTab)

        tagView()
        see(summaryCell("支出", "2,234.56"))
        see(summaryCell("收入", "9,000.00"))
        see(hasText("工资") and hasText("+9,000.00"))
    }

    // M1-10
    @Test
    fun `pending card recurring list and converted preview group thousands`() {
        runBlocking {
            SettingsRepository(db).setRate(Currency.USD, 7_123_400)
            db.insertRule(start = "2026-12-15", category = "车贷")
        }
        pendingPayment("1234.56")
        open()
        tap(hasText("待确认 1 笔"))
        rule.waitForNode(hasText("确认记账"))
        see(hasText("¥1,234.56"))
        back()
        rule.waitForNode(homeTab)

        rule.openFromSettings("周期账")
        rule.waitForNode(hasText("交通·车贷"))
        see(hasText("交通·车贷") and hasText("-3,000.00"))
        back()
        rule.openTab("记账")

        tap(plusButton)
        rule.waitForNode(tappable("餐饮"))
        listOf("2", "0", "0").forEach { rule.onNode(tappable(it)).performClick() }
        rule.onNode(tappable("餐饮")).performClick()
        rule.onNode(tappable("人民币")).performScrollTo().performClick()
        tap(tappable("美元"))
        rule.waitForNode(hasText("折合人民币", substring = true))
        see(hasText("折合人民币 1,424.68"))
    }

    // G5
    @Test
    fun `foreign original amounts group thousands too`() {
        seedUsd()
        runBlocking { db.insertRule(start = "2026-12-15", category = "车贷", cents = 200_000, currency = Currency.USD) }
        open()
        rule.waitForNode(hasText("餐饮·三餐"))
        see(hasText("餐饮·三餐") and hasText("美元 2,000.00"))
        assertNoUngroupedAmount("记账")

        search("超市")
        see(hasText("餐饮·三餐") and hasText("美元 2,000.00"))
        assertNoUngroupedAmount("搜索")
        back()
        rule.waitForNode(homeTab)

        tagView()
        see(hasText("餐饮·三餐") and hasText("美元 2,000.00"))
        assertNoUngroupedAmount("按标签")
        back()

        rule.openFromSettings("周期账")
        rule.waitForNode(hasText("交通·车贷"))
        see(hasText("交通·车贷") and hasText("-美元 2,000.00"))
        assertNoUngroupedAmount("周期账")
    }

    private val ungrouped = Regex("""\d{4,}\.\d{2}""")
    private val grouped = Regex("""\d,\d{3}\.\d{2}""")

    /** 屏幕上所有不可编辑的文字（输入框里的内容不在 Text 属性里）。 */
    private fun shownTexts(): List<String> {
        rule.waitForIdle()
        fun walk(n: SemanticsNode): List<String> =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                n.children.flatMap(::walk)
        return rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap(::walk)
    }

    private fun assertNoUngroupedAmount(screen: String) {
        val texts = shownTexts()
        assertEquals("$screen 上有没分组的金额", emptyList<String>(), texts.filter { ungrouped.containsMatchIn(it) })
        // 屏幕上确实有四位以上的金额，否则上面那条是空检查
        assertTrue("$screen 上没有带千分位的金额：$texts", texts.any { grouped.containsMatchIn(it) })
    }

    // M1-11
    @Test
    fun `no screen shows a four digit amount without a separator`() {
        seedBig()
        seedUsd()
        runBlocking {
            BudgetRepository(db).save(5_000_000, mapOf(db.category("餐饮").id to 2_000_000L))
            SettingsRepository(db).setRate(Currency.USD, 7_123_400)
            db.insertRule(start = "2026-12-15", category = "车贷")
            db.insertRule(start = "2026-12-16", category = "房贷", cents = 200_000, currency = Currency.USD)
        }
        pendingPayment("4321.09")
        open()
        rule.waitForNode(hasText("本月预算"))
        rule.waitForNode(hasText("工资"))
        assertNoUngroupedAmount("记账")

        search("超市")
        assertNoUngroupedAmount("搜索")
        back()
        rule.waitForNode(homeTab)

        rule.openTab("报表")
        val dining = hasText("餐饮") and hasText("%", substring = true)
        rule.waitForNode(dining)
        rule.onNode(hasScrollAction()).performScrollToNode(dining)
        rule.onNode(dining).performClick()
        rule.waitForNode(hasText("三餐"))
        assertNoUngroupedAmount("报表")

        tap(tappable("查看全部"))
        rule.waitForNode(hasTestTag("list-row"))
        assertNoUngroupedAmount("报表记录列表")
        back()

        for (name in listOf("周", "年", "自定义")) {
            tap(tier(name))
            rule.waitForNode(hasTestTag("top-row"))
            assertNoUngroupedAmount("报表$name")
        }
        tap(tier("月"))

        tagView()
        assertNoUngroupedAmount("按标签")
        back()

        rule.openFromSettings("周期账")
        rule.waitForNode(hasText("交通·车贷"))
        assertNoUngroupedAmount("周期账")
        back()

        rule.openTab("记账")
        tap(hasText("待确认 1 笔"))
        rule.waitForNode(hasText("确认记账"))
        assertNoUngroupedAmount("待确认")
        back()
        rule.waitForNode(homeTab)

        tap(plusButton)
        rule.waitForNode(tappable("餐饮"))
        listOf("2", "0", "0", "0").forEach { rule.onNode(tappable(it)).performClick() }
        rule.onNode(tappable("餐饮")).performClick()
        rule.onNode(tappable("人民币")).performScrollTo().performClick()
        tap(tappable("美元"))
        rule.waitForNode(hasText("折合人民币", substring = true))
        assertNoUngroupedAmount("记一笔的折合预览")
    }

    // M1-13
    @Test
    fun `editing a record of a thousand or more and saving unchanged keeps its cents`() {
        add("三餐", 123_456)
        val before = entries().single()
        open()
        tap(hasText("餐饮·三餐"))
        rule.waitForNode(tappable("删除"))
        see(hasText("¥1234.56"))
        rule.onNode(tappable("保存")).performClick()
        rule.waitForNode(homeTab)
        assertEquals(listOf(before), entries())
        assertEquals(123_456L, entries().single().cnyCents)
        assertEquals(123_456L, entries().single().originalCents)
    }

    // M1-14
    @Test
    fun `saving a recurring rule and confirming a pending payment unchanged keep their cents`() {
        runBlocking { db.insertRule(start = "2026-12-15", category = "车贷") }
        pendingPayment("1234.56")
        open()
        rule.openFromSettings("周期账")
        tap(hasTestTag("rule-row"))
        tap(tappable("修改"))
        val amountField = hasSetTextAction() and hasText("金额", substring = true)
        rule.waitForNode(amountField)
        see(amountField and hasText("3000.00"))
        rule.onNode(tappable("保存")).performScrollTo().performClick()
        rule.waitForNode(tappable("新增周期账"))
        assertEquals(300_000L, runBlocking { db.recurringDao().getAll() }.single().originalCents)
        back()

        rule.openTab("记账")
        tap(hasText("待确认 1 笔"))
        rule.waitForNode(hasText("确认记账"))
        see(hasSetTextAction() and hasText("1234.56"))
        // 这笔没有猜出分类时要先选一个
        if (rule.onAllNodes(tappable("分类：请选择")).fetchSemanticsNodes().isNotEmpty()) {
            tap(tappable("分类：请选择"))
            tap(tappable("餐饮"))
        }
        rule.onNode(tappable("确认记账")).performScrollTo().performClick()
        rule.waitUntil(5_000) { entries().size == 1 }
        assertEquals(123_456L, entries().single().cnyCents)
        assertEquals(123_456L, entries().single().originalCents)
    }
}
