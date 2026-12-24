package app.tally.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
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
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.category.CategoryBadges
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.core.recurring.RecurringTemplate
import app.tally.core.recurring.RuleDraft
import app.tally.data.BudgetRepository
import app.tally.data.EntryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * F1-3、F3-7、F4-1：分类图标在界面上。图标故意换成非默认的，按名字猜或还在用首字的页面会露馅。
 * 表情在电脑上画不出来，所以认测试标记 `badge:<图标>:<第几种颜色>`。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CategoryIconUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private val container = UiFixture.container(db)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    // --- 数据 ---

    private fun category(name: String) = runBlocking { db.category(name) }

    private fun setIcon(name: String, icon: String) = runBlocking { db.categoryDao().update(db.category(name).copy(icon = icon)) }

    private fun customIcons() {
        setIcon("交通", "🐶")
        setIcon("打车", "🐱")
    }

    private fun add(cat: String, cents: Long = 200, note: String = "", tags: Set<String> = emptySet()): Long = runBlocking {
        EntryRepository(db, clock = { UiFixture.now }).add(
            ValidEntry(
                EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, db.category(cat).id,
                UiFixture.at(2026, 12, 8, 8, 0), note, tags,
            ),
        )
    }

    // --- 界面 ---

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

    private fun tap(m: SemanticsMatcher, scroll: Boolean = false) {
        appears(m.description, m)
        val node = rule.onNode(m)
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    /** [icon] 的标记，颜色按一级分类 [parent]。 */
    private fun badge(icon: String, parent: String) = hasTestTag("badge:$icon:${CategoryBadges.colorIndex(category(parent).id)}")

    /** 标记在一个能点、里面写着 [label] 的东西里面。 */
    private fun badgeInButton(icon: String, parent: String, label: String) =
        badge(icon, parent) and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText(label)))

    private fun inButton(what: String, icon: String, parent: String, label: String) =
        appears("$what 的图标 $icon", badgeInButton(icon, parent, label), unmerged = true)

    /** 标记和 [row] 这个节点在同一块地方（它的上下范围之内）。 */
    private fun beside(what: String, icon: String, parent: String, row: SemanticsMatcher) {
        appears(what, row)
        val tag = badge(icon, parent)
        appears("$what 的图标 $icon", tag, unmerged = true)
        val area = rule.onAllNodes(row).fetchSemanticsNodes().first().boundsInRoot
        val found = rule.onAllNodes(tag, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.center.y }
        assertTrue("$what：图标不在这一行里（$area，$found）", found.any { it >= area.top && it <= area.bottom })
    }

    private fun bounds(m: SemanticsMatcher): Rect = rule.onNode(m, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun screen(): Bitmap {
        rule.waitForIdle()
        var out: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.findViewById<View>(android.R.id.content)
            out = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        return requireNotNull(out)
    }

    private fun Bitmap.hex(x: Float, y: Float) = "#%08X".format(getPixel(x.roundToInt(), y.roundToInt()))

    private fun dp(v: Float) = v * rule.activity.resources.displayMetrics.density

    // --- 各页面 ---

    @Test
    fun `home, search, tag view and the report show each category's own icon in the parent's color`() {
        customIcons()
        add("打车", note = "假备注", tags = setOf("假标签"))
        start()
        inButton("常用分类", "🐶", "交通", "交通")
        inButton("明细行", "🐱", "交通", "交通·打车")

        rule.openSearch()
        appears("搜索框", hasSetTextAction())
        rule.onNode(hasSetTextAction()).performTextReplacement("假备注")
        inButton("搜索结果", "🐱", "交通", "交通·打车")
        rule.onNodeWithContentDescription("返回").performClick()

        rule.openFromReport("按标签")
        tap(tappable("假标签"))
        inButton("按标签", "🐱", "交通", "交通·打车")
        rule.onNodeWithContentDescription("返回").performClick()

        rule.openTab("报表")
        inButton("报表一级", "🐶", "交通", "交通")
        tap(hasText("交通") and hasClickAction())
        beside("报表二级", "🐱", "交通", hasText("打车") and hasText("1笔 · 100%"))
    }

    @Test
    fun `the budget fields and the budget card show the parent icons`() {
        customIcons()
        add("打车")
        runBlocking { BudgetRepository(db).save(10_000, mapOf(db.category("交通").id to 5_000L)) }
        start()
        beside("预算卡", "🐶", "交通", hasText("交通") and hasText("%", substring = true))

        rule.openTab("预算")
        appears(
            "预算输入框的图标",
            badge("🐶", "交通") and hasAnyAncestor(hasSetTextAction() and hasAnyDescendant(hasText("交通"))),
            unmerged = true,
        )
    }

    @Test
    fun `the recurring list and editor show the icons`() {
        customIcons()
        runBlocking {
            container.recurring.save(
                RuleDraft(
                    RecurringTemplate(EntryType.EXPENSE, db.category("打车").id, Currency.CNY, 100, ""),
                    Frequency.MONTHLY, LocalDate.of(2027, 1, 1), null,
                ),
            )
        }
        start()
        rule.openFromSettings("周期账")
        beside("周期账列表", "🐱", "交通", hasText("交通·打车") and hasText("每月", substring = true))
        tap(hasTestTag("rule-row"))
        tap(tappable("修改"))
        inButton("编辑页一级", "🐶", "交通", "交通")
        inButton("编辑页二级", "🐱", "交通", "打车")
    }

    @Test
    fun `the pending and auto record category menus show the icons`() {
        customIcons()
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO pending_payment (identity, type, cents, merchant, occurredAt, createdAt, source) " +
                "VALUES ('fake-1', 'EXPENSE', 100, '假商户', ${UiFixture.now}, ${UiFixture.now}, 'WECHAT')",
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', ${category("购物").id}, 1)",
        )
        start()
        tap(hasText("待确认 1 笔"))
        tap(hasText("分类：", substring = true) and hasClickAction(), scroll = true)
        inButton("待确认菜单一级", "🐶", "交通", "交通")
        inButton("待确认菜单二级", "🐱", "交通", "交通·打车")
        tap(tappable("交通·打车"), scroll = true)
        rule.onNodeWithContentDescription("返回").performClick()

        rule.openFromSettings("自动记账")
        tap(tappable("记到：购物"), scroll = true)
        inButton("自动记账菜单", "🐱", "交通", "交通·打车")
    }

    @Test
    fun `a badge adds nothing to what is read aloud`() {
        add("打车")
        start()
        inButton("常用分类", "🚗", "交通", "交通")
        val tagged = SemanticsMatcher("badge") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("badge:") == true }
        val badges = rule.onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(badges.isNotEmpty())
        for (node in badges) {
            assertEquals(null, node.config.getOrNull(SemanticsProperties.Text))
            assertEquals(null, node.config.getOrNull(SemanticsProperties.ContentDescription))
            assertTrue(node.children.isEmpty())
        }
        assertEquals(0, count(hasText("🚗", substring = true)))
        assertEquals(0, count(hasText("🚕", substring = true)))
    }

    // --- 底色 ---

    private fun tintOf(parent: String): String {
        val tag = badge(category(parent).icon, parent)
        appears("$parent 的标记", tag, unmerged = true)
        val b = rule.onAllNodes(tag, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
        return screen().hex(b.left + dp(2f), b.center.y)
    }

    @Test
    fun `badges sit on the light tint of their parent`() {
        add("打车")
        add("日用品")
        add("三餐")
        start()
        assertEquals(listOf("#FFFDEEDD", "#FFDEF2EF", "#FFFCE4EC"), listOf("餐饮", "交通", "购物").map(::tintOf))
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-xxhdpi")
    fun `in dark mode the tints are dark and still tell parents apart`() {
        add("打车")
        add("三餐")
        start()
        val colors = listOf("餐饮", "交通").map(::tintOf)
        assertNotEquals(colors[0], colors[1])
        for (c in colors) {
            val channels = listOf(3, 5, 7).map { c.substring(it, it + 2).toInt(16) }
            assertTrue("深色模式下底色太亮：$c", channels.all { it < 0x80 })
        }
    }

    // 表情在电脑上画不出来，用一个实心方块代替，确认图标真的画在圆中间
    @Test
    fun `the icon is drawn in the middle of the circle`() {
        setIcon("交通", "■")
        add("打车")
        start()
        val tag = badge("■", "交通")
        appears("标记", tag, unmerged = true)
        val b = rule.onAllNodes(tag, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
        val image = screen()
        assertNotEquals(image.hex(b.left + dp(2f), b.center.y), image.hex(b.center.x, b.center.y))
    }

    // --- 记一笔 ---

    private fun openRecord() {
        start()
        tap(plusButton)
        appears("记账页", tappable("保存"))
    }

    private val parents = listOf("餐饮", "居住", "交通", "购物", "通讯订阅", "医疗健康", "学习", "娱乐", "人情", "金融", "其他")

    private fun parentCell(name: String) = tappable(name) and hasAnyAncestor(hasTestTag("record-parents"))
    private fun childCell(name: String) = tappable(name) and hasAnyAncestor(hasTestTag("record-children"))

    private fun ringColor(name: String, parent: String): String {
        val b = bounds(badge(category(name).icon, parent) and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText(name))))
        return screen().hex(b.left - dp(1f), b.center.y)
    }

    private val green = "#FF277263"

    @Test
    fun `the record page is a five column grid with the name under the icon and subcategories in their own block below`() {
        openRecord()
        appears("一级分类块", parentCell("餐饮"))
        val cells = parents.map { rule.onNode(parentCell(it)).fetchSemanticsNode().boundsInRoot }
        val rows = cells.map { it.top }.distinct()
        assertEquals("11 个一级分类排 3 行", 3, rows.size)
        assertEquals(listOf(5, 5, 1), rows.map { top -> cells.count { it.top == top } })
        assertEquals("各行的列对齐", cells.take(5).map { it.left }, cells.subList(5, 10).map { it.left })
        assertEquals(cells[0].left, cells[10].left, 1f)

        val icon = bounds(badgeInButton("🍜", "餐饮", "餐饮"))
        val name = bounds(hasText("餐饮") and hasAnyAncestor(hasTestTag("record-parents")))
        assertTrue("名字在图标下面", name.top >= icon.bottom)
        assertEquals("名字和图标对中", icon.center.x, name.center.x, 2f)

        assertEquals("没选分类时没有二级块", 0, count(hasTestTag("record-children"), unmerged = true))
        tap(parentCell("交通"))
        appears("二级分类块", childCell("打车"))
        assertTrue(
            "二级块在一级块下面",
            bounds(hasTestTag("record-children")).top >= bounds(hasTestTag("record-parents")).bottom,
        )
        assertEquals(0, count(parentCell("打车")))
        assertEquals(0, count(childCell("餐饮")))
    }

    @Test
    fun `the selected category has a green ring, the others none`() {
        customIcons()
        openRecord()
        appears("一级分类块", parentCell("交通"))
        assertNotEquals(green, ringColor("交通", "交通"))
        tap(parentCell("交通"))
        appears("二级分类块", childCell("打车"))
        rule.onNode(parentCell("交通")).assertIsSelected()
        assertEquals(green, ringColor("交通", "交通"))
        assertNotEquals(green, ringColor("餐饮", "餐饮"))
        assertNotEquals(green, ringColor("打车", "交通"))

        tap(childCell("打车"))
        rule.onNode(childCell("打车")).assertIsSelected()
        assertEquals(green, ringColor("打车", "交通"))
        assertEquals(green, ringColor("交通", "交通"))
        assertNotEquals(green, ringColor("充电", "交通"))

        tap(childCell("打车"))
        rule.onNode(childCell("打车")).assertIsNotSelected()
        rule.onNode(parentCell("交通")).assertIsSelected()
        assertNotEquals(green, ringColor("打车", "交通"))
    }

    @Test
    fun `editing an entry shows its category selected with its own icons`() {
        customIcons()
        add("打车")
        start()
        tap(hasText("交通·打车") and hasClickAction())
        appears("二级分类块", childCell("打车"))
        rule.onNode(childCell("打车")).assertIsSelected()
        rule.onNode(parentCell("交通")).assertIsSelected()
        rule.onNode(parentCell("餐饮")).assertIsNotSelected()
        inButton("记账页一级", "🐶", "交通", "交通")
        inButton("记账页二级", "🐱", "交通", "打车")
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.5f)
    fun `at 360dp and font 1 point 5 the names are whole and the keypad stays on screen`() {
        assertEquals(1.5f, rule.activity.resources.configuration.fontScale, 0.001f)
        openRecord()
        for (key in listOf("7", "0", "保存")) rule.onNode(tappable(key)).assertIsDisplayed()
        tap(parentCell("餐饮"), scroll = true)
        appears("二级分类块", childCell("零食水果"))
        for (key in listOf("7", "0", "保存")) rule.onNode(tappable(key)).assertIsDisplayed()

        for ((name, block) in listOf("通讯订阅" to "record-parents", "医疗健康" to "record-parents", "零食水果" to "record-children")) {
            val node = rule.onNode(hasText(name) and hasAnyAncestor(hasTestTag(block)), useUnmergedTree = true).fetchSemanticsNode()
            val results = mutableListOf<TextLayoutResult>()
            rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results) }
            val r = results.single()
            assertTrue("“$name”被截掉了", !r.hasVisualOverflow && !r.isLineEllipsized(r.lineCount - 1))
            assertEquals("“$name”应只占一行", 1, r.lineCount)
        }
    }

    // --- 换图标 ---

    private fun openManage() {
        start()
        rule.openFromSettings("分类管理")
        appears("分类列表", tappable("餐饮"))
    }

    private fun tapRow(name: String) {
        rule.onNode(hasScrollAction()).performScrollToNode(tappable(name))
        tap(tappable(name))
    }

    private fun icons() = runBlocking { db.categoryDao().getAll().associate { it.name + "/" + it.id to it.icon } }

    /** 一级分类走“⋮”；二级分类先展开 [parent] 再点这一行。 */
    private fun openPicker(row: String, parent: String? = null) {
        if (parent == null) {
            val menu = hasContentDescription("操作：$row")
            rule.onNode(hasScrollAction()).performScrollToNode(menu)
            tap(menu)
        } else {
            if (count(tappable(row)) == 0) tapRow(parent)
            tapRow(row)
        }
        tap(tappable("换图标"))
        appears("图标列表", hasTestTag("pick:🐶"))
    }

    @Test
    fun `picking an icon from a category's row changes that category only`() {
        openManage()
        inButton("管理页", "🍜", "餐饮", "餐饮")
        val before = icons()
        openPicker("餐饮")
        rule.onNode(hasTestTag("pick:🍜")).assertIsSelected()
        rule.onNode(hasTestTag("pick:🐶")).assertIsNotSelected()
        tap(hasTestTag("pick:🐶"), scroll = true)

        rule.waitUntil(5_000) { category("餐饮").icon == "🐶" }
        assertEquals(before + ("餐饮/${category("餐饮").id}" to "🐶"), icons())
        inButton("换过以后", "🐶", "餐饮", "餐饮")
        rule.waitForIdle()
        assertEquals("选完就关掉", 0, count(hasTestTag("pick:🐶")))
    }

    @Test
    fun `a subcategory can change its icon, and cancelling changes nothing`() {
        openManage()
        val before = icons()
        openPicker("打车", "交通")
        tap(tappable("取消"))
        rule.waitForIdle()
        assertEquals(0, count(hasTestTag("pick:🐶")))
        assertEquals(before, icons())

        openPicker("打车", "交通")
        tap(hasTestTag("pick:🐱"), scroll = true)
        rule.waitUntil(5_000) { category("打车").icon == "🐱" }
        assertEquals(before + ("打车/${category("打车").id}" to "🐱"), icons())
        inButton("换过以后", "🐱", "交通", "打车")
    }
}
