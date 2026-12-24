package app.tally.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.ledger.LedgerType
import app.tally.ledger.HubBackup
import app.tally.ledger.LedgerFiles
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 投资账本密码接进管理和设置（F22-5、F22-6、F22-7，效果图 ⑦）：删开着密码的账本要先输它的密码；
 * 开着账本密码时两个设置页都关不掉应用锁；整机恢复的确认框只在有账本密码时写“恢复后要重新设投资账本密码”。
 * 真的 MainActivity 和多账本库，全部假数据（见 [LedgerPinUi]）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerPinManageUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val u = LedgerPinUi(rule)
    private val h get() = u.h

    private val pinDeleteText = "这本账本开着密码，先输入它的密码。删除后账目无法找回。"
    private val restoreLine = "恢复后要重新设投资账本密码"
    private val appLockSwitch: SemanticsMatcher = hasText("启用应用锁") and isToggleable()
    private val refusal = hasText("先关掉投资账本密码")
    private val ledgerPinSwitch: SemanticsMatcher = hasText("账本密码") and isToggleable()

    @After
    fun tearDown() = u.tearDown()

    private fun inDialog(m: SemanticsMatcher) = m and hasAnyAncestor(isDialog())
    private val dialogDelete = inDialog(hasText("删除") and hasClickAction())
    private val pinField = inDialog(hasContentDescription("已输入", substring = true))
    private fun deleteAction(name: String) = hasContentDescription("删除 $name")

    private fun ledgerLockRows(): List<Pair<String, String>> =
        h.files.settings(LedgerFiles.META).filter { it.first.startsWith("ledgerLock.") }

    /** 从左上角账本名 [from] 打开“我的账本”，点“管理账本”，等到 [name] 的删除按钮出现。 */
    private fun openManage(from: String, name: String) {
        h.tap("账本名 $from", ledgerButton(from))
        h.see("我的账本面板", hasText("我的账本"))
        h.tap("管理账本", tappable("管理账本"))
        h.see("$name 的删除按钮", deleteAction(name))
    }

    private fun tapDelete(name: String) {
        rule.onNode(deleteAction(name)).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun digit(c: Char) {
        rule.onNode(inDialog(tappable(c.toString()))).performClick()
        rule.waitForIdle()
    }

    private fun back() {
        u.scenario().onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    // ---------- M-01 ----------

    @Test
    fun `M-01 deleting a locked ledger asks for its PIN, a wrong one keeps it, the right one deletes it`() {
        u.setUp(startOnA = false)
        u.launchPastAppLock()
        h.see("生活账本首页", ledgerButton("生活账本"))
        openManage("生活账本", "我的投资")

        tapDelete("我的投资")
        h.see("删除框的话", inDialog(hasText(pinDeleteText)))
        h.see("密码圆点", pinField)
        rule.onNode(dialogDelete).assertIsNotEnabled()
        for (c in "00000") {
            digit(c)
            rule.onNode(dialogDelete).assertIsNotEnabled()
        }
        digit('0')
        rule.onNode(dialogDelete).assertIsEnabled().performClick()
        rule.waitForIdle()
        h.see("输错的提示", inDialog(hasText("密码不对", substring = true)))
        assertTrue("输错不删登记行", u.a in h.files.ledgerIds())
        assertTrue("输错不删库文件", u.a in h.files.fileIds())
        rule.onNode(dialogDelete).assertIsNotEnabled()

        for (c in "246810") digit(c)
        rule.onNode(dialogDelete).assertIsEnabled().performClick()
        rule.waitForIdle()
        h.until("删掉了“我的投资”") { h.count(deleteAction("我的投资")) == 0 && u.a !in h.files.ledgerIds() }
        assertFalse("库文件删掉了", u.a in h.files.fileIds())
        assertEquals("删除框关了", 0, h.count(inDialog(hasText(pinDeleteText))))
        assertEquals("账本密码跟着删掉", emptyList<Pair<String, String>>(), ledgerLockRows().filter { it.first.startsWith("ledgerLock.${u.a}.") })
    }

    @Test
    fun `M-01 cancelling the PIN dialog deletes nothing`() {
        u.setUp(startOnA = false)
        u.launchPastAppLock()
        openManage("生活账本", "我的投资")
        tapDelete("我的投资")
        h.see("删除框的话", inDialog(hasText(pinDeleteText)))
        for (c in "246810") digit(c)
        h.tap("取消", inDialog(tappable("取消")))
        h.until("删除框关了") { h.count(inDialog(hasText(pinDeleteText))) == 0 }
        h.see("还列着我的投资", deleteAction("我的投资"))
        assertTrue(u.a in h.files.ledgerIds())
        assertTrue(u.a in h.files.fileIds())
    }

    // ---------- A-7（界面部分）----------

    @Test
    fun `A-7 the manage page opened from inside the unlocked ledger still asks for its PIN`() {
        u.setUp(startOnA = true)
        u.launchPastAppLock()
        u.unlockA()
        openManage("我的投资", "我的投资")

        tapDelete("我的投资")
        h.see("删除框的话", inDialog(hasText(pinDeleteText)))
        h.see("密码圆点", pinField)
        rule.onNode(dialogDelete).assertIsNotEnabled()
        assertTrue(u.a in h.files.ledgerIds())

        for (c in "246810") digit(c)
        rule.onNode(dialogDelete).assertIsEnabled().performClick()
        rule.waitForIdle()
        h.until("删掉了“我的投资”") { u.a !in h.files.ledgerIds() }
        assertFalse(u.a in h.files.fileIds())
    }

    // ---------- M-02 ----------

    @Test
    fun `M-02 deleting a lock-off ledger keeps the old two-step dialog with no PIN field`() {
        u.setUp(startOnA = false)
        val b = h.create("示例投资", type = LedgerType.INVESTMENT)
        u.launchPastAppLock()
        openManage("生活账本", "示例投资")

        tapDelete("示例投资")
        h.see("第一步", inDialog(hasText("删除“示例投资”？")))
        assertEquals("没开密码的账本不要密码", 0, h.count(pinField))
        assertEquals(0, h.count(inDialog(hasText(pinDeleteText))))
        rule.onNode(inDialog(tappable("继续"))).assertIsEnabled().performClick()
        rule.waitForIdle()
        h.see("第二步", inDialog(hasText("再确认一次")))
        assertEquals(0, h.count(pinField))
        rule.onNode(inDialog(tappable("确定删除"))).assertIsEnabled().performClick()
        rule.waitForIdle()
        h.until("删掉了“示例投资”") { b !in h.files.ledgerIds() && h.count(deleteAction("示例投资")) == 0 }
        assertFalse(b in h.files.fileIds())
        assertTrue("开着密码的那本还在", u.a in h.files.ledgerIds())
    }

    // ---------- M-03 ----------

    private fun tapAppLock() {
        rule.onNode(appLockSwitch).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    @Test
    fun `M-03 the app-lock switch stays on in both settings pages while a ledger lock exists`() {
        u.setUp(startOnA = false)
        u.launchPastAppLock()
        // 应用锁密码核对时先记一次、通过后才清掉：等它做完再拍“之前”
        h.until("应用锁的核对做完") { h.files.lockRows(LedgerFiles.META).none { it.first == "lock.lockout" } }
        val lockBefore = h.files.lockRows(LedgerFiles.META)
        assertTrue(lockBefore.isNotEmpty())

        // 收支账本的设置页
        rule.openTab("设置")
        h.see("应用锁开关", appLockSwitch)
        rule.onNode(appLockSwitch).performScrollTo().assertIsOn()
        tapAppLock()
        h.see("收支设置页的提示", refusal)
        rule.onNode(appLockSwitch).performScrollTo().assertIsOn()
        assertEquals("应用锁没被关", lockBefore, h.files.lockRows(LedgerFiles.META))

        // 投资账本的设置页
        h.tap("记账", bottomTab("记账"))
        // 锁着的账本切进来是锁页、没有账本名按钮，所以不用 switchLedger
        h.tap("账本名按钮 生活账本", ledgerButton("生活账本"))
        h.tap("面板里的 我的投资", panelRow("我的投资"))
        u.unlockA()
        h.tap("设置", bottomTab("设置"))
        h.see("投资设置页", hasTestTag(INVEST_SETTINGS_TAG))
        h.see("应用锁开关", appLockSwitch)
        rule.onNode(appLockSwitch).performScrollTo().assertIsOn()
        tapAppLock()
        h.see("投资设置页的提示", refusal)
        rule.onNode(appLockSwitch).performScrollTo().assertIsOn()
        assertEquals("应用锁没被关", lockBefore, h.files.lockRows(LedgerFiles.META))

        // 关掉账本密码（先输现在的密码）后，同一个开关能关应用锁
        rule.onNode(ledgerPinSwitch).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        h.see("先输现在的密码", hasText("先输入这本账本现在的密码"))
        h.enterPin("246810")
        h.see("回到投资设置页", hasTestTag(INVEST_SETTINGS_TAG))
        h.until("账本密码关了") { ledgerLockRows().isEmpty() }
        tapAppLock()
        h.until("应用锁关了，lock.* 行都删掉") { h.files.lockRows(LedgerFiles.META).isEmpty() }
        rule.onNode(appLockSwitch).performScrollTo().assertIsOff()
    }

    // ---------- M-04 / M-05 ----------

    /** 把手机现在的全部账本整机备份到一个文件（和 App 里写成后一样记下时间，首页不出提醒）。 */
    private fun backupFile(): File {
        val file = tmp.newFile("full.json")
        val backup = (runBlocking { h.hub.backupAll() } as HubBackup.Ok).backup
        file.writeText(AppBackupCodec.encode(backup))
        runBlocking { h.hub.markBackedUp() }
        return file
    }

    private fun openCashbookBackup() {
        rule.openFromSettings("备份与恢复")
        h.see("备份页", tappable("从文件恢复"))
    }

    @Test
    fun `M-04 with a ledger lock the restore dialog says PINs must be set again, and afterwards the ledger opens with no PIN`() {
        u.setUp(startOnA = false)
        val file = backupFile()
        u.launchPastAppLock()
        openCashbookBackup()

        h.pick("从文件恢复", file)
        h.see("确认框", inDialog(hasText("从备份恢复？")))
        h.see("要重新设密码那一行", inDialog(hasText(restoreLine, substring = true)))
        h.tap("恢复", inDialog(tappable("恢复")))
        h.see("恢复完成", inDialog(tappable("知道了")))
        h.tap("知道了", inDialog(tappable("知道了")))
        h.until("账本密码清掉了") { ledgerLockRows().isEmpty() }

        h.goHome()
        h.switchLedger("生活账本", "我的投资")
        h.see("总览", INVEST_OVERVIEW)
        u.seeOverviewWithData()
        assertEquals("恢复后不要账本密码", 0, h.count(u.lockPage))
    }

    @Test
    fun `M-04 without any ledger lock the restore dialog has no such line`() {
        u.setUpWithoutPin(appLock = true)
        val file = backupFile()
        u.launchPastAppLock()
        h.see("总览", INVEST_OVERVIEW)
        h.switchLedger("我的投资", "生活账本")
        openCashbookBackup()

        h.pick("从文件恢复", file)
        h.see("确认框", inDialog(hasText("从备份恢复？")))
        h.see("会覆盖", inDialog(hasText("会覆盖现有数据", substring = true)))
        assertEquals(0, h.count(hasText(restoreLine, substring = true)))
        h.tap("取消", inDialog(tappable("取消")))
    }

    @Test
    fun `M-04 an old backup that adds a new ledger also says PINs must be set again`() {
        u.setUp(startOnA = false)
        // 旧版备份只认“生活账本”（或 1 号收支账本）；手机上删掉它、另留一本收支账本，恢复时就会新建一本（这条路也清掉全部账本密码）
        val daily = h.create("日常账本")
        h.switchTo(daily)
        runBlocking { assertTrue(h.hub.delete(1) is app.tally.core.ledger.LedgerDeleteResult.Deleted) }
        val source = app.tally.data.inMemoryDb()
        val file = tmp.newFile("v5.json")
        runBlocking {
            UiFixture.seedFDec(source)
            app.tally.data.BackupRepository(source, h.app.contentResolver, clock = { UiFixture.at(2026, 11, 3, 21, 5) })
                .writeTo(android.net.Uri.fromFile(file))
            h.hub.markBackedUp()
        }
        source.close()
        u.launchPastAppLock()
        rule.openFromSettings("备份与恢复")
        h.see("备份页", tappable("从文件恢复"))

        h.pick("从文件恢复", file)
        h.see("确认框", inDialog(hasText("从备份恢复？")))
        h.see("走的是新建一本", inDialog(hasText("恢复会新建账本", substring = true)))
        h.see("要重新设密码那一行", inDialog(hasText(restoreLine, substring = true)))
        h.tap("恢复", inDialog(tappable("恢复")))
        h.until("账本密码清掉了") { ledgerLockRows().isEmpty() }
    }

    @Test
    fun `M-05 cancelling the restore dialog keeps the ledger locks`() {
        u.setUp(startOnA = false)
        val file = backupFile()
        u.launchPastAppLock()
        val before = ledgerLockRows()
        assertTrue(before.isNotEmpty())
        openCashbookBackup()

        h.pick("从文件恢复", file)
        h.see("要重新设密码那一行", inDialog(hasText(restoreLine, substring = true)))
        h.tap("取消", inDialog(tappable("取消")))
        h.until("确认框关了") { h.count(inDialog(hasText("从备份恢复？"))) == 0 }
        assertEquals("取消不动账本密码", before, ledgerLockRows())

        h.goHome()
        // 锁着的账本切进来是锁页、没有账本名按钮，所以不用 switchLedger（它要等左上角变成“我的投资”）
        h.tap("账本名按钮 生活账本", ledgerButton("生活账本"))
        h.tap("面板里的 我的投资", panelRow("我的投资"))
        u.assertLockedNoData("取消恢复后切进来")
    }
}
