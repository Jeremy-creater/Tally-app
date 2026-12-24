package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.category.CategoryBadges
import app.tally.core.entry.EntryType
import app.tally.data.category
import app.tally.data.entity.CategoryEntity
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
import kotlin.math.abs

/**
 * F1-3：记一笔和首页常用分类里，图标下的名字固定一行；放不下缩小（最小 9sp），再长用省略号。
 *
 * 字号不读样式里写的值，而是量第一个字实际占的宽度：名字全用全角的“饭”，
 * 一个字的宽度 = 字号 + 字距 0.5sp（按系统字体倍数换算成像素）。
 * 字距分在每个字两边，行首行尾那半份会被去掉，所以 3 个字以上量中间的字，1、2 个字补回去掉的部分。
 * 全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CategoryLabelUiTest {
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

    private fun rice(n: Int) = "饭".repeat(n)

    private fun rename(from: String, to: String) = runBlocking { db.categoryDao().update(db.category(from).copy(name = to)) }

    /** 把 [parent] 下面的二级分类换成这些名字，按给的顺序排。 */
    private fun children(parent: String, names: List<String>) = runBlocking {
        val p = db.category(parent)
        db.categoryDao().children(p.id).forEach { db.categoryDao().delete(it) }
        names.forEachIndexed { i, name ->
            db.categoryDao().insert(CategoryEntity(parentId = p.id, type = EntryType.EXPENSE, name = name, sortOrder = i, icon = "🍚"))
        }
    }

    // --- 界面 ---

    private fun appears(what: String, m: SemanticsMatcher) {
        val found = try {
            rule.waitUntil(5_000) { rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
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

    private fun openRecord() {
        start()
        appears("加号", plusButton)
        rule.onNode(plusButton).performClick()
        appears("记一笔", tappable("保存"))
    }

    private fun parentCell(name: String) = tappable(name) and hasAnyAncestor(hasTestTag("record-parents"))
    private fun childCell(name: String) = tappable(name) and hasAnyAncestor(hasTestTag("record-children"))
    private fun parentName(name: String) = hasText(name) and hasAnyAncestor(hasTestTag("record-parents"))
    private fun childName(name: String) = hasText(name) and hasAnyAncestor(hasTestTag("record-children"))

    private fun tap(m: SemanticsMatcher) {
        appears(m.description, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun openChildren(parent: String, first: String) {
        openRecord()
        tap(parentCell(parent))
        appears("二级分类块", childCell(first))
    }

    private fun bounds(m: SemanticsMatcher): Rect = rule.onNode(m, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    // --- 量字 ---

    private class Label(val advance: Float, val lines: Int, val ellipsized: Boolean, val span: Float, val width: Int, val maxWidth: Int, val weight: FontWeight?)

    private fun label(m: SemanticsMatcher): Label {
        rule.waitForIdle()
        val node = rule.onNode(m, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results) }
        val r = results.single()
        val spacing = with(Density(rule.activity)) { 0.5.sp.toPx() }
        val advance = when (r.layoutInput.text.length) {
            1 -> r.getBoundingBox(0).width + spacing
            2 -> r.getBoundingBox(0).width + spacing / 2
            else -> r.getBoundingBox(1).width
        }
        // 居中的字，行坐标可能按最大宽度算，所以比这一行从头到尾有多长
        return Label(
            advance, r.lineCount, r.isLineEllipsized(0), r.getLineRight(0) - r.getLineLeft(0), node.size.width,
            r.layoutInput.constraints.maxWidth, r.layoutInput.style.fontWeight,
        )
    }

    /** 字号 [size]sp 时一个“饭”占多少像素。 */
    private fun advance(size: Float, density: Density = Density(rule.activity)): Float =
        with(density) { size.sp.toPx() + 0.5.sp.toPx() }

    private fun steps(max: Float): List<Float> = generateSequence(9f) { it + 0.5f }.takeWhile { it <= max }.toList()

    /** 量出来的宽度对应哪一档字号；对不上任何一档就失败。 */
    private fun sizeOf(what: String, l: Label, max: Float): Float {
        val size = steps(max).minBy { abs(advance(it) - l.advance) }
        assertEquals("$what：字号不在 9～${max}sp 的 0.5 档上", advance(size), l.advance, 0.7f)
        return size
    }

    /** 一行；字号在范围内；放得下就完整；省略号只出现在 9sp；缩小的是放得下的最大一档。返回字号。 */
    private fun check(n: Int, l: Label, max: Float): Float {
        val what = "$n 个字"
        assertEquals("$what 应只占一行", 1, l.lines)
        val size = sizeOf(what, l, max)
        if (l.ellipsized) {
            assertEquals("$what：没缩到最小就省略了", 9f, size)
            assertTrue("$what：9sp 放得下却省略了", n * advance(9f) > l.maxWidth - 1f)
        } else {
            assertTrue("$what：超出宽度 ${l.span} > ${l.width}", l.span <= l.width + 1f)
        }
        if (size < max) assertTrue("$what：缩得过小（${size}sp）", n * advance(size + 0.5f) > l.maxWidth - 1f)
        return size
    }

    private fun checkLadder(measured: Map<Int, Label>, max: Float) {
        assertEquals("量字办法不对：1 个字应是原字号", advance(max), measured.getValue(1).advance, 1f)
        val sizes = measured.mapValues { (n, l) -> check(n, l, max) }
        val ordered = sizes.toSortedMap().values.toList()
        assertEquals("名字变长字号不能变大：$sizes", ordered.sortedDescending(), ordered)
        assertTrue("要有原字号的", measured.any { (n, l) -> sizes.getValue(n) == max && !l.ellipsized })
        assertTrue("要有缩小但完整的：$sizes", measured.any { (n, l) -> sizes.getValue(n) < max && !l.ellipsized })
        assertTrue("要有省略号的", measured.values.any { it.ellipsized })
    }

    // --- 记一笔 ---

    @Test
    fun `record page names of every length stay on one line, shrinking before they are cut`() {
        children("餐饮", (1..20).map(::rice))
        openChildren("餐饮", rice(1))
        checkLadder((1..20).associateWith { label(childName(rice(it))) }, 11f)
    }

    /** 411dp 宽时第一个在 11sp 放不下的长度。 */
    private fun firstTooLong(maxWidth: Int) = (1..20).first { it * advance(11f) > maxWidth }

    @Test
    fun `short, slightly long and very long names on both record blocks`() {
        rename("餐饮", rice(2))
        rename("居住", rice(7))
        rename("交通", rice(20))
        children("购物", listOf(rice(2), rice(7), rice(20)))
        openRecord()
        val parents = listOf(2, 7, 20).associateWith { label(parentName(rice(it))) }
        tap(parentCell("购物"))
        appears("二级分类块", childCell(rice(20)))
        val childLabels = listOf(2, 7, 20).associateWith { label(childName(rice(it))) }
        for (found in listOf(parents, childLabels)) {
            assertEquals("7 个字应是第一个放不下原字号的长度", 7, firstTooLong(found.getValue(7).maxWidth))
            assertEquals(11f, check(2, found.getValue(2), 11f))
            assertTrue(!found.getValue(2).ellipsized)
            assertTrue("略长的要缩小", check(7, found.getValue(7), 11f) < 11f)
            assertTrue("略长的要完整", !found.getValue(7).ellipsized)
            assertEquals(9f, check(20, found.getValue(20), 11f))
            assertTrue("很长的要省略号", found.getValue(20).ellipsized)
        }
    }

    @Test
    fun `a selected bold name follows the same rules and goes back when deselected`() {
        children("餐饮", listOf(rice(7), rice(20)))
        openChildren("餐饮", rice(20))
        for (n in listOf(7, 20)) {
            val before = label(childName(rice(n)))
            check(n, before, 11f)
            tap(childCell(rice(n)))
            rule.onNode(childCell(rice(n))).assertIsSelected()
            val selected = label(childName(rice(n)))
            assertEquals("选中要加粗", FontWeight.Bold, selected.weight)
            check(n, selected, 11f)
            tap(childCell(rice(n)))
            rule.onNode(childCell(rice(n))).assertIsNotSelected()
            assertEquals(before.advance, label(childName(rice(n))).advance, 0.5f)
        }
    }

    @Test
    fun `short and long names in one row stay aligned and the cut one can still be picked`() {
        children("餐饮", listOf(rice(1), rice(6), rice(20)))
        openChildren("餐饮", rice(1))
        val names = listOf(1, 6, 20).map { rice(it) }
        val color = CategoryBadges.colorIndex(runBlocking { db.category("餐饮") }.id)
        val badgeTops = names.map { name ->
            bounds(hasTestTag("badge:🍚:$color") and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText(name)))).top
        }
        val nameBounds = names.map { bounds(childName(it)) }
        val cellTops = names.map { rule.onNode(childCell(it)).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(listOf(badgeTops[0]), badgeTops.distinct())
        assertEquals(listOf(nameBounds[0].top), nameBounds.map { it.top }.distinct())
        assertEquals(listOf(nameBounds[0].height), nameBounds.map { it.height }.distinct())
        assertEquals(listOf(cellTops[0]), cellTops.distinct())
        assertTrue(label(childName(rice(20))).ellipsized)

        tap(childCell(rice(20)))
        rule.onNode(childCell(rice(20))).assertIsSelected()
        rule.onNode(tappable("5")).performClick()
        rule.onNode(tappable("保存")).performClick()
        appears("回到首页", homeTab)
        rule.waitUntil(5_000) { runBlocking { db.entryDao().count() } == 1 }
        val long = runBlocking { db.category(rice(20)) }
        assertEquals(long.id, runBlocking { db.entryDao().getAll() }.single().categoryId)
        assertEquals(rice(20), long.name)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.5f)
    fun `a restored six character old name at font 1 point 5 is one line, whole or cut at 9sp`() {
        rename("零食水果", "零食饮料水果")
        openChildren("餐饮", "零食饮料水果")
        val l = label(childName("零食饮料水果"))
        assertEquals(1, l.lines)
        if (l.ellipsized) {
            assertEquals(advance(9f), l.advance, 1f)
        } else {
            assertTrue(l.span <= l.width + 1f)
            sizeOf("旧名", l, 11f)
        }
    }

    /** 字体放大时，放得下的单字按放大后的原字号显示。 */
    private fun checkScaledUp(l: Label, max: Float) {
        assertEquals(1.5f, rule.activity.resources.configuration.fontScale, 0.001f)
        assertEquals(1, l.lines)
        assertTrue(!l.ellipsized)
        assertEquals(advance(max), l.advance, 1f)
        val unscaled = advance(max, Density(Density(rule.activity).density, fontScale = 1f))
        assertTrue("应比字体 1.0 时大：${l.advance} <= $unscaled", l.advance > unscaled + 1f)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.5f)
    fun `a name that fits grows with the system font on the record page`() {
        rename("餐饮", rice(1))
        openRecord()
        appears("单字分类", parentCell(rice(1)))
        checkScaledUp(label(parentName(rice(1))), 11f)
    }

    // --- 首页常用分类 ---

    private val sixParents = listOf("餐饮", "居住", "交通", "购物", "通讯订阅", "医疗健康")
    private val lengths = listOf(1, 4, 5, 6, 8, 20)

    private fun startHomeLadder() {
        sixParents.zip(lengths).forEach { (name, n) -> rename(name, rice(n)) }
        start()
        appears("常用分类", tappable(rice(20)))
    }

    @Test
    fun `home frequent names follow the same rules with a 12sp maximum`() {
        startHomeLadder()
        val measured = lengths.associateWith { label(hasText(rice(it))) }
        checkLadder(measured, 12f)
        assertTrue(measured.getValue(20).ellipsized)
        assertEquals(advance(9f), measured.getValue(20).advance, 1f)
    }

    @Test
    fun `home frequent buttons stay aligned and the cut one opens its category`() {
        startHomeLadder()
        val names = lengths.map { rice(it) }
        val tagged = SemanticsMatcher("badge") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("badge:") == true
        }
        val badgeTops = rule.onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.top }
        assertEquals(6, badgeTops.size)
        assertEquals(listOf(badgeTops[0]), badgeTops.distinct())
        val heights = names.map { bounds(hasText(it)).height }
        assertEquals(listOf(heights[0]), heights.distinct())

        rule.onNode(tappable(rice(20))).performClick()
        appears("记一笔", tappable("保存"))
        appears("一级分类", parentCell(rice(20)))
        rule.onNode(parentCell(rice(20))).assertIsSelected()
    }

    private fun checkHomeAtLargeFont(names: List<String>) {
        assertEquals(1.5f, rule.activity.resources.configuration.fontScale, 0.001f)
        start()
        appears("常用分类", tappable(names[0]))
        val cut = mutableListOf<String>()
        for (name in names) {
            val l = label(hasText(name))
            assertEquals("“$name”应只占一行", 1, l.lines)
            if (l.ellipsized) {
                cut += name
                assertEquals("“$name”省略时应是 9sp", advance(9f), l.advance, 1f)
            } else {
                assertTrue("“$name”超出宽度", l.span <= l.width + 1f)
                sizeOf(name, l, 12f)
            }
        }
        println("360dp、字体 1.5，首页常用分类里被省略的：$cut")
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.5f)
    fun `at 360dp and font 1 point 5 each default frequent name is one line`() = checkHomeAtLargeFont(sixParents)

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.5f)
    fun `at 360dp and font 1 point 5 a very long frequent name is one line cut at 9sp`() {
        rename("购物", rice(20))
        checkHomeAtLargeFont(listOf("餐饮", "居住", "交通", rice(20), "通讯订阅", "医疗健康"))
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi", fontScale = 1.5f)
    fun `a name that fits grows with the system font on the home page`() {
        rename("餐饮", rice(1))
        start()
        appears("常用分类", tappable(rice(1)))
        checkScaledUp(label(hasText(rice(1))), 12f)
    }
}
