package app.tally.ui

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ui.ledger.ledgerColorName
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 管理账本页（M6-9.04～9.10）：改名、改颜色、调顺序马上生效；删除要确认两次，任何一步取消都不变；
 * 删当前账本按决策 I 切到下一本；只剩一本不能删。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerManageScreenTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val nameField = hasSetTextAction()
    private val manageTitle = hasText("管理账本")

    private fun action(verb: String, name: String) = hasContentDescription("$verb $name")
    private fun colorDot(index: Int) = hasContentDescription("颜色：" + ledgerColorName(LedgerPalette.colors[index].key)) and isSelectable()
    private fun inDialog(m: SemanticsMatcher) = m and hasAnyAncestor(isDialog())
    private fun top(m: SemanticsMatcher) = rule.onNode(m).fetchSemanticsNode().boundsInRoot.top

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** 从左上角账本名 [from] 打开“我的账本”，点“管理账本”。 */
    private fun openManage(from: String) {
        h.tap("账本名 $from", ledgerButton(from))
        h.tap("管理账本", tappable("管理账本"))
        h.see("管理页的账本操作", hasContentDescription("删除", substring = true))
    }

    private fun back() {
        h.tap("返回", hasContentDescription("返回"))
    }

    private fun edit(name: String, newName: String? = null, color: Int? = null) {
        scrollTap("编辑 $name", action("编辑", name))
        h.see("名字输入框", nameField)
        if (newName != null) rule.onNode(nameField).performTextReplacement(newName)
        if (color != null) scrollTap("颜色 $color", colorDot(color))
        scrollTap("保存", tappable("保存"))
    }

    /** 点“删除 [name]”，第一个确认框里点 [first]；第一步是“继续”时第二个框里点 [second]。 */
    private fun delete(name: String, first: String, second: String? = null) {
        scrollTap("删除 $name", action("删除", name))
        h.see("第一个确认框写着账本名", inDialog(hasText("删除“$name”？")))
        h.tap(first, inDialog(tappable(first)))
        if (second != null) {
            h.see("第二个确认框", inDialog(hasText("再确认一次")))
            h.tap(second, inDialog(tappable(second)))
        }
        rule.waitForIdle()
    }

    private fun plusPixel(): Int {
        h.see("加号", plusButton)
        val image = rule.onNode(plusButton).captureToImage().asAndroidBitmap()
        val r = image.width / 2f
        val d = 0.6f * r / sqrt(2f)
        return image.getPixel((r + d).roundToInt(), (image.height / 2f + d).roundToInt())
    }

    private fun assertColor(what: String, expected: Long, pixel: Int) {
        val e = expected.toInt()
        val off = listOf(16, 8, 0).map { abs(((pixel shr it) and 0xFF) - ((e shr it) and 0xFF)) }
        assertTrue("$what：应为 #%08X，实际 #%08X".format(e, pixel), off.all { it <= 1 })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `M6-9_04 rename, recolor and reorder take effect immediately and survive a restart`() {
        val b = h.create("旅行")
        h.switchTo(b)
        h.launch()
        h.see("旅行首页", ledgerButton("旅行"))
        assertColor("改色前", LedgerPalette.colors[0].light.primary, plusPixel())

        openManage("旅行")
        edit("旅行", newName = "家用", color = 6)
        h.see("改好的名字在管理页", action("编辑", "家用"))
        assertEquals(0, h.count(nameField))
        assertEquals(
            listOf("生活账本|CASHBOOK|green|book", "家用|CASHBOOK|${LedgerPalette.colors[6].key}|book"),
            h.files.ledgerRows(),
        )
        // 家用挪到最上面
        scrollTap("上移 家用", action("上移", "家用"))
        h.until("登记表顺序变了") { h.files.ledgerIds() == listOf(b, 1L) }
        h.until("管理页顺序变了") { top(action("编辑", "家用")) < top(action("编辑", "生活账本")) }
        back()

        // 不重开 App：名字、颜色、面板顺序都已经是新的
        h.see("左上角是家用", ledgerButton("家用"))
        assertEquals(0, h.count(ledgerButton("旅行")))
        assertColor("改色后", LedgerPalette.colors[6].light.primary, plusPixel())
        h.tap("账本名", ledgerButton("家用"))
        h.see("面板", panelRow("生活账本"))
        assertTrue("面板里家用在生活账本上面", top(panelRow("家用")) < top(panelRow("生活账本")))

        h.restart()
        h.see("重开后还是家用", ledgerButton("家用"))
        assertColor("重开后颜色", LedgerPalette.colors[6].light.primary, plusPixel())
        h.tap("账本名", ledgerButton("家用"))
        h.see("面板", panelRow("生活账本"))
        assertTrue("重开后面板顺序", top(panelRow("家用")) < top(panelRow("生活账本")))
    }

    @Test
    fun `M6-9_05 renaming to the same name in another case is allowed`() {
        h.create("Travel")
        h.launch()
        h.see("首页", homeTab)
        openManage("生活账本")
        edit("Travel", newName = "TRAVEL")
        h.see("改好了", action("编辑", "TRAVEL"))
        assertEquals(0, h.count(nameField))
        assertEquals(0, h.count(hasText("已有同名账本")))
        assertEquals(listOf("生活账本", "TRAVEL"), h.files.ledgerNames())
    }

    @Test
    fun `M6-9_06 delete needs two confirmations and cancelling at either step changes nothing`() {
        val b = h.create("旅行")
        h.launch()
        h.see("首页", homeTab)
        openManage("生活账本")
        val rows = h.files.ledgerRows()

        delete("旅行", first = "取消")
        assertEquals(0, h.count(isDialog()))
        assertTrue("第一步取消：文件还在", h.files.exists("ledger_$b.db"))
        assertEquals(rows, h.files.ledgerRows())

        delete("旅行", first = "继续", second = "取消")
        assertEquals(0, h.count(isDialog()))
        assertTrue("第二步取消：文件还在", h.files.exists("ledger_$b.db"))
        assertEquals(rows, h.files.ledgerRows())

        delete("旅行", first = "继续", second = "确定删除")
        h.until("文件删掉了") { !h.files.exists("ledger_$b.db") }
        h.until("登记表里没了") { h.files.ledgerNames() == listOf("生活账本") }
        h.until("管理页里没了") { h.count(action("编辑", "旅行")) == 0 }
        assertTrue("生活账本的库还在", h.files.exists(TALLY))
        assertEquals("当前账本不变", "1", h.files.setting(META, "ledger.lastId"))

        back()
        h.see("还是生活账本", ledgerButton("生活账本"))
        h.tap("账本名", ledgerButton("生活账本"))
        h.see("面板", panelRow("生活账本"))
        assertEquals("面板里没有旅行", 0, h.count(panelRow("旅行")))
    }

    @Test
    fun `M6-9_07 deleting the current ledger switches to the next one`() {
        val travel = h.create("旅行")
        val invest = h.create("投资", type = LedgerType.INVESTMENT)
        h.switchTo(travel)
        h.launch()
        h.see("旅行首页", ledgerButton("旅行"))

        openManage("旅行")
        delete("旅行", first = "继续", second = "确定删除")
        h.see("紧随其后的投资", ledgerButton("投资"))
        h.see("投资总览", INVEST_OVERVIEW)
        h.until("旅行的文件删掉了") { !h.files.exists("ledger_$travel.db") }
        assertEquals("$invest", h.files.setting(META, "ledger.lastId"))

        // 投资是最后一本：删掉后回到前一本生活账本
        openManage("投资")
        delete("投资", first = "继续", second = "确定删除")
        h.see("生活账本首页", homeTab)
        h.see("左上角生活账本", ledgerButton("生活账本"))
        h.until("投资的文件删掉了") { !h.files.exists("ledger_$invest.db") }
        assertEquals(listOf("生活账本"), h.files.ledgerNames())
        assertEquals("1", h.files.setting(META, "ledger.lastId"))
    }

    @Test
    fun `M6-9_08 with one ledger left delete is unavailable and says why`() {
        h.launch()
        h.see("首页", homeTab)
        openManage("生活账本")
        rule.onNode(action("删除", "生活账本")).assertIsNotEnabled()
        h.see("说明", hasText("至少保留一本"))
        rule.onNode(action("删除", "生活账本")).performClick()
        rule.waitForIdle()
        assertEquals("点了也不弹确认框", 0, h.count(isDialog()))
        assertEquals(listOf("生活账本"), h.files.ledgerNames())
        assertTrue(h.files.exists(TALLY))
    }

    @Test
    fun `M6-9_09 deleting through the manage page leaves the app lock untouched`() {
        val b = h.create("旅行")
        runBlocking { h.hub.lockSettings.setPin("123456") }
        val lock = h.files.lockRows(META)
        h.launch()
        h.see("锁屏", hasText("输入密码"))
        h.enterPin("123456")
        h.see("首页", homeTab)

        openManage("生活账本")
        delete("旅行", first = "继续", second = "确定删除")
        h.until("文件删掉了") { !h.files.exists("ledger_$b.db") }
        assertEquals("应用锁一点没变", lock, h.files.lockRows(META))
        assertEquals(0, h.count(hasText("输入密码")))

        h.restart()
        h.see("重开仍要密码", hasText("输入密码"))
        h.enterPin("123456")
        h.see("生活账本", ledgerButton("生活账本"))
    }

    @Test
    fun `M6-9_10 a rename that clashes or is blank shows the message and changes nothing`() {
        h.create("旅行")
        h.launch()
        h.see("首页", homeTab)
        openManage("生活账本")
        val rows = h.files.ledgerRows()

        for ((name, message) in listOf(" 生活账本 " to "已有同名账本", "  " to "名字不能为空", "一二三四五六七八九十一二三" to "最多 12 个字")) {
            edit("旅行", newName = name, color = 3)
            h.see("提示：$message", hasText(message))
            assertEquals("“$name”不该改动登记表（颜色也不改）", rows, h.files.ledgerRows())
            h.see("编辑框还开着", nameField)
            scrollTap("取消", tappable("取消"))
            assertEquals(0, h.count(nameField))
        }
        rule.onNode(action("删除", "旅行")).assertIsEnabled()
    }

    @Test
    fun `the delete confirmation names what each kind of ledger holds`() {
        h.create("旅行")
        h.create("投资", type = LedgerType.INVESTMENT)
        h.launch()
        h.see("首页", homeTab)
        openManage("生活账本")

        scrollTap("删除 旅行", action("删除", "旅行"))
        h.see(
            "收支账本的说明不变",
            inDialog(hasText("这本账本里的全部记录、分类、预算、周期账和设置都会删掉，不能恢复。其他账本和应用锁不受影响。")),
        )
        h.tap("取消", inDialog(tappable("取消")))

        scrollTap("删除 投资", action("删除", "投资"))
        h.see("第一个确认框", inDialog(hasText("删除“投资”？")))
        // M8 需求变了（原来断言“投资账本现在还没有备份”）：投资账本能备份了（F13-3），删之前建议先备份，兑换记录也会删掉
        for (word in listOf("组合", "交易记录", "现价", "兑换记录", "建议先备份")) {
            h.see("投资账本的说明里有“$word”", inDialog(hasText(word, substring = true)))
        }
        assertEquals("投资账本能备份了，不能再说没有", 0, h.count(inDialog(hasText("还没有备份", substring = true))))
        assertEquals("投资账本没有周期账", 0, h.count(inDialog(hasText("周期账", substring = true))))
    }
}
