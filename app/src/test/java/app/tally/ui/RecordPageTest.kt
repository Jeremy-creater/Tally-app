package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelected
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
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.SettingsRepository
import app.tally.data.TagRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.LocalDateTime
import java.time.ZoneId

/** PRD F1-2、F1-4、F1-6：记一笔页的键盘（清空、00）、标签小按钮和弹窗、日期写法。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class RecordPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    // --- 数据 ---

    private fun all() = runBlocking { db.entryDao().getAll() }

    private fun tagsOf(id: Long) = runBlocking { EntryRepository(db).getById(id)!!.entry.tags }

    private fun tagNames() = runBlocking { db.tagDao().getAll().map { it.name }.sorted() }

    private fun seedTags(vararg names: String) = runBlocking { for (n in names) TagRepository(db).getOrCreate(n) }

    /** 一笔 2026-12-01 12:00 的“交通·打车”支出。 */
    private fun seed(
        currency: Currency = Currency.CNY,
        original: Long = 2550,
        cny: Long = 2550,
        rate: Long = 1_000_000,
        note: String = "",
        tags: Set<String> = emptySet(),
        at: Long = UiFixture.at(2026, 12, 1, 12, 0),
    ): Long = runBlocking {
        EntryRepository(db, clock = { UiFixture.now }).add(
            ValidEntry(EntryType.EXPENSE, cny, currency, original, rate, db.category("打车").id, at, note, tags),
        )
    }

    // --- 界面 ---

    private fun count(m: SemanticsMatcher) = rule.onAllNodes(m).fetchSemanticsNodes().size

    private fun appears(what: String, m: SemanticsMatcher) {
        val found = try {
            rule.waitUntil(5_000) { count(m) > 0 }
            true
        } catch (e: ComposeTimeoutException) {
            false
        }
        assertTrue("没有出现：$what", found)
    }

    private fun absent(text: String) = assertEquals("不该有“$text”", 0, count(hasText(text)))

    private fun settle() {
        rule.waitForIdle()
        runBlocking { db.withTransaction { } }
        rule.waitForIdle()
    }

    private fun tap(m: SemanticsMatcher) {
        appears(m.description, m)
        rule.onNode(m).performClick()
        rule.waitForIdle()
    }

    private fun start(container: AppContainer = UiFixture.container(db)) {
        rule.setContent { TallyApp(container) }
        appears("记账页", homeTab)
    }

    private fun newRecord() {
        tap(plusButton)
        appears("记一笔页", tappable("保存"))
    }

    private fun openStored(cny: String) {
        appears("记账页汇总", summaryCell("支出", cny))
        val row = hasText("交通·打车")
        rule.onNode(hasScrollAction()).performScrollToNode(row)
        tap(row)
        appears("修改页", tappable("删除"))
    }

    private fun key(label: String): SemanticsMatcher =
        if (label == "⌫") hasContentDescription("退格") and hasClickAction() else tappable(label)

    private fun press(vararg labels: String) {
        for (l in labels) tap(key(l))
    }

    private fun type(text: String) {
        for (c in text) press(c.toString())
    }

    private fun shows(amount: String) = appears("金额 $amount", hasText(amount))

    private fun bounds(m: SemanticsMatcher): Rect {
        appears(m.description, m)
        return rule.onNode(m).fetchSemanticsNode().boundsInRoot
    }

    private val inDialog = hasAnyAncestor(isDialog())

    /** 页面上（不是弹窗里）能点的、文字正好是 [text] 的东西。 */
    private fun pageChip(text: String) = tappable(text) and !inDialog

    private fun dialogTag(name: String) = tappable(name) and inDialog

    private val selected = isSelected() or isOn()

    private fun assertDialogSelected(name: String, expected: Boolean) {
        appears("弹窗里的 $name", dialogTag(name))
        rule.onNode(dialogTag(name)).assert(expected)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assert(expected: Boolean) {
        val node = fetchSemanticsNode()
        assertEquals("选中状态", expected, selected.matches(node))
    }

    // --- 键盘 ---

    // M8b 13-3
    @Test
    fun `four equal columns, save spans the lower two rows, every key types its own label`() {
        start()
        newRecord()
        val grid = listOf(
            listOf("7", "8", "9", "⌫"),
            listOf("4", "5", "6", "清空"),
            listOf("1", "2", "3"),
            listOf(".", "0", "00"),
        )
        val cells = grid.map { row -> row.map { bounds(key(it)) } }
        for ((r, row) in cells.withIndex()) {
            for ((c, cell) in row.withIndex()) {
                assertEquals("${grid[r][c]} 和同行对齐", row[0].top, cell.top, 1f)
                assertEquals("${grid[r][c]} 和同列对齐", cells[0][c].left, cell.left, 1f)
                assertEquals("${grid[r][c]} 宽度一样", cells[0][0].width, cell.width, 1f)
                if (c > 0) assertTrue("${grid[r][c]} 在左边一个的右边", cell.left >= row[c - 1].right)
            }
            if (r > 0) assertTrue("第 ${r + 1} 行在上一行下面", row[0].top >= cells[r - 1][0].bottom)
        }
        assertEquals("只有一个保存键", 1, count(tappable("保存")))
        val save = bounds(tappable("保存"))
        assertEquals(cells[0][3].left, save.left, 1f)
        assertEquals(cells[0][3].width, save.width, 1f)
        assertEquals(cells[2][0].top, save.top, 1f)
        assertEquals(cells[3][0].bottom, save.bottom, 1f)

        press("7", "8", "9", "4", "5", "6")
        shows("¥789456")
        press("清空", "1", "2", "3", ".", "0")
        shows("¥123.0")
        press("⌫")
        shows("¥123.")
    }

    // M8b 13-4
    @Test
    fun `double zero is exactly two zeros, up to the cap and two decimals`() {
        start()
        newRecord()
        tap(tappable("餐饮"))
        val table = listOf(
            "" to "¥0",
            "5" to "¥500",
            "1.5" to "¥1.50",
            "12." to "¥12.00",
            "1.23" to "¥1.23",
            "1000000" to "¥10000000",
            "1000001" to "¥1000001",
            "10000000" to "¥10000000",
        )
        for ((prefix, expected) in table) {
            type(prefix)
            press("00")
            shows(expected)
            if (prefix.isEmpty()) appears("空着按 00 后的提示", hasText("请输入金额"))
            press("清空")
            if (prefix.isEmpty()) absent("请输入金额")
            type(prefix)
            press("0", "0")
            shows(expected)
            press("清空")
        }
        press("5", "00", "保存")
        rule.waitUntil(5_000) { all().size == 1 }
        assertEquals(50_000L, all().single().originalCents)
        assertEquals(50_000L, all().single().cnyCents)
    }

    // M8b 13-5
    @Test
    fun `clear on a saved foreign entry keeps everything else and writes nothing`() {
        val id = seed(Currency.USD, original = 1050, cny = 7350, rate = 7_000_000, note = "机场", tags = setOf("旅行"))
        runBlocking { SettingsRepository(db).setRate(Currency.USD, 8_000_000) }
        val before = all().single()
        start()
        openStored("73.50")

        press("清空")
        shows("美元 0")
        assertEquals(0, count(hasText("折合人民币", substring = true)))
        absent("请输入金额")
        rule.onNode(tappable("保存")).assertIsNotEnabled()
        rule.onNode(tappable("打车")).assertIsSelected()
        for (text in listOf("机场", "12月1日", "12:00", "美元", "旅行")) appears(text, hasText(text))
        settle()
        assertEquals(listOf(before), all())

        press("2")
        appears("按旧汇率折合", hasText("折合人民币 14.00"))
        rule.onNode(tappable("保存")).assertIsEnabled()
        press("保存")
        rule.waitUntil(5_000) { all().single().originalCents == 200L }
        assertEquals(listOf(before.copy(originalCents = 200, cnyCents = 1400)), all())
        assertEquals(setOf("旅行"), tagsOf(id))
    }

    // --- 标签 ---

    // M8b 13-6
    @Test
    fun `the tag chip sits with the fields and toggles apply at once and survive dismissing`() {
        seedTags("旅行", "日本")
        start()
        newRecord()
        press("5")
        tap(tappable("餐饮"))

        assertEquals("和币种排在一起", bounds(tappable("人民币")).top, bounds(pageChip("＋标签")).top, 1f)
        for (text in listOf("标签（可多选）", "新标签", "旅行", "日本")) absent(text)

        tap(pageChip("＋标签"))
        tap(dialogTag("日本"))
        tap(dialogTag("旅行"))
        appears("弹窗开着时按钮上就写上了", pageChip("日本、旅行"))
        assertTrue(count(isDialog()) == 1)
        tap(dialogTag("旅行"))
        appears("取消一个", pageChip("日本"))
        tap(dialogTag("旅行"))
        appears("再选上", pageChip("日本、旅行"))

        rule.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        rule.waitForIdle()
        assertEquals("返回键关掉弹窗", 0, count(isDialog()))
        appears("关掉后选择还在", pageChip("日本、旅行"))

        tap(pageChip("日本、旅行"))
        assertDialogSelected("日本", true)
        assertDialogSelected("旅行", true)
        tap(dialogTag("完成"))
        assertEquals(0, count(isDialog()))
        appears("完成后不变", pageChip("日本、旅行"))

        press("保存")
        rule.waitUntil(5_000) { all().size == 1 }
        assertEquals(setOf("日本", "旅行"), tagsOf(all().single().id))
        newRecord()
        appears("新的一笔没有带上次的标签", pageChip("＋标签"))
    }

    // M8b 13-7
    @Test
    fun `creating a tag in the dialog selects it, blank and existing names are safe`() {
        seedTags("旅行")
        start()
        newRecord()
        tap(pageChip("＋标签"))
        val field = hasSetTextAction() and inDialog

        fun add(name: String) {
            appears("标签名输入框", field)
            rule.onNode(field).performTextReplacement(name)
            tap(dialogTag("添加"))
            settle()
        }

        fun fieldText() = rule.onNode(field).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

        add("   ")
        appears("空名字什么都不选", pageChip("＋标签"))
        assertDialogSelected("旅行", false)
        assertEquals(listOf("旅行"), tagNames())

        add("出差")
        appears("新标签直接选上", pageChip("出差"))
        assertEquals("弹窗还开着", 1, count(isDialog()))
        assertEquals("", fieldText())
        assertDialogSelected("出差", true)

        for (existing in listOf("  旅行 ", "旅行")) {
            add(existing)
            appears("用已有的标签", pageChip("出差、旅行"))
            assertDialogSelected("旅行", true)
            assertEquals("弹窗里只有一个旅行", 1, count(hasText("旅行") and inDialog))
        }
        assertEquals(listOf("旅行", "出差").sorted(), tagNames())
    }

    // M8b 13-8
    @Test
    fun `editing shows the entry's tags and removing all of them sticks`() {
        val id = seed(tags = setOf("旅行", "日本"))
        seedTags("出差")
        val before = all().single()
        start()
        openStored("25.50")

        val both = (pageChip("旅行、日本") or pageChip("日本、旅行"))
        tap(both)
        assertDialogSelected("旅行", true)
        assertDialogSelected("日本", true)
        assertDialogSelected("出差", false)
        tap(dialogTag("旅行"))
        tap(dialogTag("日本"))
        appears("都取消了", pageChip("＋标签"))
        tap(dialogTag("完成"))
        press("保存")

        rule.waitUntil(5_000) { tagsOf(id).isEmpty() }
        assertEquals(listOf(before), all())
        assertEquals(listOf("旅行", "日本", "出差").sorted(), tagNames())
    }

    // M8b 13-9
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.5f)
    fun `a long tag selection stays on one ellipsized line`() {
        assertEquals(1.5f, rule.activity.resources.configuration.fontScale, 0.001f)
        seed(tags = setOf("假标签甲乙丙丁戊己庚", "假标签子丑寅卯辰巳午", "假标签东南西北春夏秋"))
        start()
        openStored("25.50")

        val label = hasText("、", substring = true)
        appears("标签按钮", label)
        val text = rule.onNode(label, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results) }
        val r = results.single()
        assertEquals("应只占一行", 1, r.lineCount)
        assertTrue("放不下时用省略号", r.isLineEllipsized(0))

        val chip = rule.onNode(label and hasClickAction()).fetchSemanticsNode()
        assertTrue("左边出了屏幕", chip.positionInRoot.x >= 0f)
        assertTrue("右边出了屏幕", chip.positionInRoot.x + chip.size.width <= rule.activity.resources.displayMetrics.widthPixels)
        for (k in listOf("7", "00", "保存")) rule.onNode(tappable(k)).assertIsDisplayed()
    }

    // --- 日期 ---

    // M8b 13-10：时区故意选 UTC+14，UTC、上海和这台电脑在跨年那几个小时里都算成另一年
    @Test
    fun `the year is left out only for the current year of the app clock and zone`() {
        val zone = ZoneId.of("Pacific/Kiritimati")
        fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()
        var now = at(2030, 12, 31, 23, 0)
        seed(note = "甲", at = at(2030, 12, 31, 23, 50))
        seed(note = "乙", at = at(2032, 3, 4, 9, 0))
        start(AppContainer(db, clock = { now }, zone = zone, computeDispatcher = Dispatchers.Unconfined))

        fun back() {
            tap(hasContentDescription("返回") and hasClickAction())
        }

        newRecord()
        appears("今年的日期不带年", tappable("12月31日"))
        back()

        now = at(2031, 1, 1, 0, 30)
        newRecord()
        appears("跨年后的今天", tappable("1月1日"))
        back()

        rule.openSearch()
        appears("搜索框", hasSetTextAction())
        for ((note, date) in listOf("甲" to "2030年12月31日", "乙" to "2032年3月4日")) {
            rule.onNode(hasSetTextAction()).performTextReplacement(note)
            tap(hasText(note, substring = true) and hasClickAction() and !hasSetTextAction())
            appears("别的年份带上年", tappable(date))
            back()
        }
        rule.onNodeWithContentDescription("返回").performClick()
    }
}
