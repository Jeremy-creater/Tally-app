package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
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
import app.tally.ledger.LedgerFiles.Companion.META
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * 管理账本页和设置页里改登记表的操作（调顺序、改名改色、删除、选目标账本）写 meta.db 失败时，App 不闪退，
 * 告诉用户“操作没成功，请重试”，数据一点没变（M6-FIX M1）。写失败用 meta.db 里的触发器模拟（像磁盘写不进），
 * 真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerWriteFailureUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val message = "操作没成功，请重试"
    private val nameField = hasSetTextAction()

    private fun action(verb: String, name: String) = hasContentDescription("$verb $name")
    private fun inDialog(m: SemanticsMatcher) = m and hasAnyAncestor(isDialog())

    /** 从此往后登记表的改动和 setting 表的写入都失败（像磁盘写不进）。 */
    private fun breakMetaWrites() = h.files.raw(META) { db ->
        db.execSQL("CREATE TRIGGER fail_update BEFORE UPDATE ON ledger BEGIN SELECT RAISE(ABORT, 'disk error'); END")
        db.execSQL("CREATE TRIGGER fail_delete BEFORE DELETE ON ledger BEGIN SELECT RAISE(ABORT, 'disk error'); END")
        db.execSQL("CREATE TRIGGER fail_setting BEFORE INSERT ON setting BEGIN SELECT RAISE(ABORT, 'disk error'); END")
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun openManage() {
        h.launch()
        h.see("首页", homeTab)
        h.tap("账本名", ledgerButton("生活账本"))
        h.tap("管理账本", tappable("管理账本"))
        h.see("管理页的账本操作", hasContentDescription("删除", substring = true))
    }

    /**
     * 做 [act]，再等 [shown] 出现。App 闪退（界面线程上抛出的异常）在这里被接住并返回，
     * 交给调用方用断言报告；测试自己的断言失败照常抛出。
     */
    private fun crashOf(act: () -> Unit, shown: () -> Boolean): Throwable? = try {
        act()
        // 每次查看前先让界面线程空下来：那里抛出的异常从 waitForIdle 冒出来
        h.until("提示“$message”") { rule.waitForIdle(); shown() }
        null
    } catch (e: AssertionError) {
        throw e
    } catch (e: Throwable) {
        e
    }

    private fun toastShown() = ShadowToast.getTextOfLatestToast() == message

    @Test
    fun `M6-FIX M1 a failed reorder does not crash, says so and changes nothing`() {
        h.create("旅行")
        openManage()
        val rows = h.files.ledgerRows()
        breakMetaWrites()

        val crash = crashOf({ scrollTap("上移 旅行", action("上移", "旅行")) }, ::toastShown)

        assertNull("App 闪退了：$crash", crash)
        assertEquals(rows, h.files.ledgerRows())
        h.see("还在管理页", action("编辑", "旅行"))
    }

    @Test
    fun `M6-FIX M1 a failed edit does not crash, shows the message under the name and changes nothing`() {
        h.create("旅行")
        openManage()
        val rows = h.files.ledgerRows()
        breakMetaWrites()

        val crash = crashOf({
            scrollTap("编辑 旅行", action("编辑", "旅行"))
            h.see("名字输入框", nameField)
            rule.onNode(nameField).performTextReplacement("家用")
            scrollTap("保存", tappable("保存"))
        }) { h.count(hasText(message)) > 0 }

        assertNull("App 闪退了：$crash", crash)
        assertEquals(rows, h.files.ledgerRows())
        h.see("编辑框还开着", nameField)
    }

    @Test
    fun `M6-FIX M1 a failed delete does not crash, says so and keeps the ledger`() {
        val b = h.create("旅行")
        openManage()
        val rows = h.files.ledgerRows()
        breakMetaWrites()

        val crash = crashOf({
            scrollTap("删除 旅行", action("删除", "旅行"))
            h.tap("继续", inDialog(tappable("继续")))
            h.tap("确定删除", inDialog(tappable("确定删除")))
        }, ::toastShown)

        assertNull("App 闪退了：$crash", crash)
        assertEquals(rows, h.files.ledgerRows())
        assertTrue("旅行的文件还在", h.files.exists("ledger_$b.db"))
        h.see("管理页里还有旅行", action("编辑", "旅行"))
    }

    @Test
    fun `M6-FIX M1 a failed target choice does not crash, says so and keeps the old target`() {
        h.create("旅行")
        h.launch()
        h.see("首页", homeTab)
        rule.openTab("设置")
        val label = "自动记账和小部件记到"
        val row = hasText(label) and hasText("生活账本") and hasClickAction()
        h.see("那一行", row)
        breakMetaWrites()

        val crash = crashOf({
            rule.onNode(row).performScrollTo().performClick()
            rule.waitForIdle()
            h.tap("选旅行", hasText("旅行") and isSelectable() and !hasText(label))
        }, ::toastShown)

        assertNull("App 闪退了：$crash", crash)
        assertNull(h.files.setting(META, "target.ledgerId"))
    }
}
