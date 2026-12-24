package app.tally.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.ledger.LedgerType
import app.tally.data.BackupRepository
import app.tally.data.inMemoryDb
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ledger.LedgerHub
import app.tally.ledger.M4
import app.tally.ledger.Phone
import app.tally.ledger.RestoreStage
import app.tally.ledger.addEntry
import app.tally.ledger.assertNew
import app.tally.ledger.assertOld
import app.tally.ledger.expectedAfterRestore
import app.tally.ledger.liveIds
import app.tally.ledger.liveNames
import app.tally.ledger.mutate
import app.tally.ledger.phone
import app.tally.ledger.seedM4
import app.tally.ledger.snap
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * M8 WI-8：整机备份和恢复的界面（8.1～8.8 和 L3）。真的 MainActivity、真的账本中心和库文件，
 * 只有系统的选文件界面是假的。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class AppBackupUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() {
        h.container?.hub?.restoreHook = null
        h.tearDown()
    }

    private val resolver get() = h.app.contentResolver
    private val allNames = listOf("生活账本", "旅行", "A股", "港美股")
    private val entrySettings = hasTestTag(INVEST_SETTINGS_TAG)

    private fun inDialog(text: String) = hasText(text, substring = true) and hasAnyAncestor(isDialog())

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun decode(file: File) = AppBackupCodec.decode(file.readText(Charsets.UTF_8))

    private fun full(file: File) = (decode(file) as AppBackupDecodeResult.Full).backup

    private fun openCashbookBackup() {
        rule.openFromSettings("备份与恢复")
        h.see("备份页", tappable("从文件恢复"))
    }

    private fun openInvestBackup() {
        h.tap("设置", bottomTab("设置"))
        h.see("投资设置页", entrySettings)
        h.see("备份与恢复入口", tappable("备份与恢复"))
        // 设置页的组合、汇率等是陆续读出来的：滚到位后内容再变长，按坐标点会落空，所以直接触发点击动作。
        rule.onNode(tappable("备份与恢复")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        h.see("备份页", tappable("从文件恢复"))
    }

    private class Seeded(val m: M4, val file: File, val original: Phone, val oldIds: List<Long>)

    /** M4 → 整机备份到文件 →（[change] 时）改得面目全非 → 打开 App 并解锁。改过以后停在“旅行”。 */
    private fun seeded(change: Boolean = true): Seeded {
        val m = runBlocking { seedM4(checkNotNull(h.container)) }
        val original = h.files.phone()
        val file = tmp.newFile("full.json")
        file.writeText(AppBackupCodec.encode(runBlocking { (h.hub.backupAll() as app.tally.ledger.HubBackup.Ok).backup }))
        // 和 App 里备份写成功后一样记下时间（F21-1），首页就不出备份提醒、不把账挤出屏幕
        runBlocking { h.hub.markBackedUp() }
        if (change) runBlocking { mutate(h.hub, m) }
        val oldIds = h.files.liveIds()
        h.launch()
        h.see("锁屏", hasText("输入密码"))
        h.enterPin("123456")
        return Seeded(m, file, original, oldIds)
    }

    private fun pickFile(file: File) = h.pick("从文件恢复", file)

    private fun confirm() {
        h.see("确认框", inDialog("从备份恢复？"))
        h.tap("恢复", tappable("恢复"))
    }

    private fun dismissResult(text: String) {
        h.see("结果提示 $text", inDialog(text))
        assertEquals("结果提示只出现一处", 1, h.count(hasText(text, substring = true)))
        h.tap("知道了", tappable("知道了"))
        h.until("提示关掉了") { h.count(hasText(text, substring = true)) == 0 }
    }

    // ---------- 8.1 备份 ----------

    @Test
    fun `8_1 backup from cashbook settings writes every ledger and back returns to settings`() {
        h.create("旅行")
        h.create("A股", LedgerType.INVESTMENT)
        h.add(1, 100, note = "假午饭")
        h.launch()
        h.see("首页", homeTab)
        openCashbookBackup()
        h.see("范围说明", hasText("备份全部账本（收支和投资），不含应用锁"))

        val file = tmp.newFile("cash.json")
        h.pick("备份到文件", file)

        h.see("备份完成", hasText("已备份到文件"))
        val backup = full(file)
        assertEquals(listOf("生活账本", "旅行", "A股"), backup.ledgers.map { it.name })
        assertEquals(listOf("假午饭"), backup.ledgers[0].cashbook?.entries?.map { it.note })
        back()
        h.see("回到设置页", selectedTab("设置"))
    }

    @Test
    fun `8_1 backup from investment settings writes every ledger and back returns to investment settings`() {
        val id = h.create("A股", LedgerType.INVESTMENT)
        h.switchTo(id)
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        openInvestBackup()
        h.see("当前账本", hasText("当前账本：A股"))

        val file = tmp.newFile("invest.json")
        h.pick("备份到文件", file)

        h.see("备份完成", hasText("已备份到文件"))
        assertEquals(listOf("生活账本", "A股"), full(file).ledgers.map { it.name })
        back()
        h.see("回到投资设置页", entrySettings)
        assertEquals(0, h.count(tappable("备份到文件")))
        back()
        h.see("再返回到总览", INVEST_OVERVIEW)
    }

    // ---------- 8.2 整机恢复 ----------

    @Test
    fun `8_2 full restore lists both sides, cancel changes nothing, confirm lands on the backup's last used ledger`() {
        val s = seeded()
        openCashbookBackup()
        val before = h.files.snap()

        pickFile(s.file)
        h.see("将被删掉的账本", inDialog("将被删掉的账本：旅行、生活账本、A股、新账本"))
        h.see("备份里的账本", inDialog("备份里的账本：生活账本、旅行、A股、港美股"))
        h.see("笔数", inDialog("备份里有 3 笔账、4 笔投资交易、2 笔兑换"))
        h.see("备份时间", inDialog("备份时间：2026-12-08 10:00"))
        h.see("会覆盖", inDialog("会覆盖现有数据"))
        h.tap("取消", tappable("取消"))
        h.until("确认框关了") { h.count(inDialog("从备份恢复？")) == 0 }
        h.files.assertOld(before, "cancel")

        pickFile(s.file)
        confirm()

        h.see("恢复完成", inDialog("已恢复 4 本账本"))
        h.see("停在备份记的上次用的账本", ledgerButton("A股"))
        dismissResult("已恢复 4 本账本")
        h.files.assertNew(expectedAfterRestore(s.original), s.oldIds)

        h.switchLedger("A股", "生活账本")
        h.see("备份里的账", hasText("假午饭", substring = true))
        assertEquals(0, h.count(hasText("备份后记的", substring = true)))
        assertEquals(0, h.count(hasText("999.99", substring = true)))
        assertEquals("换账本后不再提示", 0, h.count(hasText("已恢复", substring = true)))
    }

    // ---------- 8.3 看过各页再恢复 ----------

    @Test
    fun `8_3 restoring after visiting every page shows new data without crashing`() {
        val s = seeded()
        h.switchLedger("旅行", "生活账本")
        fun cashbookPages(seen: String, gone: String) {
            rule.openTab("记账")
            h.see("首页数据", hasText(seen, substring = true))
            assertEquals(0, h.count(hasText(gone, substring = true)))
            rule.openTab("报表")
            rule.openTab("预算")
            rule.openTab("记账")
            rule.openSearch()
            h.see("搜索框", hasSetTextAction())
            back()
            h.see("首页", homeTab)
        }
        cashbookPages(seen = "备份后记的", gone = "假车票")
        h.switchLedger("生活账本", "A股")
        h.see("总览", INVEST_OVERVIEW)
        h.tap("流水", bottomTab("流水"))
        h.tap("总览", bottomTab("总览"))
        h.switchLedger("A股", "生活账本")

        openCashbookBackup()
        pickFile(s.file)
        confirm()
        dismissResult("已恢复 4 本账本")

        h.see("总览", INVEST_OVERVIEW)
        h.tap("流水", bottomTab("流水"))
        h.see("备份里的交易", hasText("甲ETF", substring = true))
        back()
        h.see("返回回到总览", INVEST_OVERVIEW)
        h.switchLedger("A股", "生活账本")
        cashbookPages(seen = "假午饭", gone = "备份后记的")

        // 再从投资账本里恢复一次
        h.switchLedger("生活账本", "A股")
        openInvestBackup()
        val ids = h.files.liveIds()
        pickFile(s.file)
        confirm()
        dismissResult("已恢复 4 本账本")
        h.see("总览", INVEST_OVERVIEW)
        assertNotEquals("账本换成了新的", ids, h.files.liveIds())
        h.tap("设置", bottomTab("设置"))
        h.see("投资设置页", entrySettings)
    }

    // ---------- 8.4 旧版备份 ----------

    private fun legacyFile(seed: suspend () -> Unit = {}): File {
        val source = inMemoryDb()
        val file = tmp.newFile("v5.json")
        runBlocking {
            UiFixture.seedFDec(source)
            seed()
            BackupRepository(source, resolver, clock = { UiFixture.at(2026, 11, 3, 21, 5) }).writeTo(android.net.Uri.fromFile(file))
        }
        source.close()
        return file
    }

    @Test
    fun `8_4 an old backup says which ledger is overwritten and leaves the others`() {
        val old = legacyFile()
        val travel = h.create("旅行")
        h.add(travel, 4500, note = "假车票")
        h.add(1, 100, note = "恢复前记的")
        h.launch()
        h.see("首页", homeTab)
        openCashbookBackup()
        val other = h.files.dump(LedgerHub.fileName(travel))

        pickFile(old)
        h.see("写明覆盖哪本", inDialog("账本「生活账本」"))
        h.see("会覆盖", inDialog("会覆盖现有数据"))
        h.see("别的账本不动", inDialog("其他账本不动"))
        h.see("笔数", inDialog("备份里有 10 笔账"))
        h.see("备份时间", inDialog("备份时间：2026-11-03 21:05"))
        confirm()

        dismissResult("已恢复 10 笔账")
        assertEquals(10, h.files.count(TALLY, "entry"))
        assertEquals(other, h.files.dump(LedgerHub.fileName(travel)))
        assertEquals(listOf(1L, travel), h.files.liveIds())
        h.goHome()
        rule.openTab("记账")
        h.until("首页换成恢复后的数据") { h.count(hasText("恢复前记的", substring = true)) == 0 }
        assertEquals(0, h.count(hasText("恢复前记的", substring = true)))
    }

    @Test
    fun `8_4 a v1 backup warns about the one ledger it is written into`() {
        val old = tmp.newFile("v1.json")
        File("../core/src/test/resources/backup/v1-sample.json").copyTo(old, overwrite = true)
        h.create("旅行")
        h.launch()
        h.see("首页", homeTab)
        openCashbookBackup()

        pickFile(old)

        h.see("预算和周期账提醒只说这一本", inDialog("恢复后「生活账本」里不会有任何预算和周期账"))
        h.see("自动记账提醒", inDialog("恢复后商户设置和待确认的账是空的"))
        h.tap("取消", tappable("取消"))
    }

    @Test
    fun `8_4 an old backup on a phone without that ledger says one will be created`() {
        val old = legacyFile()
        val travel = h.create("旅行")
        h.create("A股", LedgerType.INVESTMENT)
        h.switchTo(travel)
        runBlocking { h.hub.delete(1) }
        h.launch()
        h.see("首页", homeTab)
        openCashbookBackup()

        pickFile(old)
        h.see("写明会新建", inDialog("会新建账本「生活账本」"))
        h.see("现有账本不动", inDialog("现有账本都不动"))
        assertEquals(0, h.count(inDialog("会覆盖现有数据")))
        confirm()

        dismissResult("已恢复 10 笔账到「生活账本」")
        assertEquals(listOf("旅行", "A股", "生活账本"), h.files.liveNames())
        h.goHome()
        h.see("还停在原来的账本", ledgerButton("旅行"))
    }

    // ---------- 8.5 / 8.6 失败 ----------

    @Test
    fun `8_5 files that cannot be restored show the reason and change nothing`() {
        val s = seeded(change = false)
        h.switchLedger("A股", "生活账本")
        openCashbookBackup()
        val before = h.files.snap()
        val file = tmp.newFile("bad.json")
        val good = s.file.readText(Charsets.UTF_8)

        fun rejected(content: String, message: String) {
            file.writeText(content)
            pickFile(file)
            h.see(message, hasText(message, substring = true))
            assertEquals(message, 0, h.count(inDialog("从备份恢复？")))
        }
        rejected("hello", "文件已损坏，没法恢复")
        rejected("""{"magic":"other","formatVersion":1}""", "这不是 Tally 备份文件")
        rejected("""{"magic":"tally-backup","formatVersion":11}""", "这个备份来自更新版本的 Tally，请先升级")
        rejected(good.replace("港美股", "A股"), "文件已损坏：里面的数据前后对不上")

        h.files.assertOld(before, "rejected files")
    }

    @Test
    fun `8_5 a restore that fails says nothing changed`() {
        val s = seeded()
        openCashbookBackup()
        h.files.raw(META) { it.execSQL("CREATE TRIGGER t BEFORE UPDATE ON ledger WHEN NEW.deleting = 1 BEGIN SELECT RAISE(ABORT, 'x'); END") }
        val before = h.files.snap()

        pickFile(s.file)
        confirm()

        dismissResult("恢复失败，现有数据没有改动")
        assertEquals(0, h.count(hasText("已恢复", substring = true)))
        h.files.assertOld(before, "failed restore")
        h.see("还在备份页", tappable("备份到文件"))
    }

    @Test
    fun `8_6 a backup that fails names the unreadable ledger and writes nothing`() {
        val travel = h.create("旅行")
        h.files.stop(checkNotNull(h.container))
        val name = LedgerHub.fileName(travel)
        h.files.raw(name) { it.version = 99 }
        h.files.raw(name) { it.rawQuery("PRAGMA journal_mode=WAL", null).use { c -> c.moveToFirst() } }
        h.start()
        h.launch()
        h.see("首页", homeTab)
        openCashbookBackup()
        val file = tmp.newFile("out.json")
        file.writeText("之前的内容")

        h.pick("备份到文件", file)

        h.see("备份失败写出账本名", hasText("备份失败：账本「旅行」读不出来，没有写出备份，手机里的数据没有改动"))
        assertEquals(0, h.count(hasText("已备份到文件")))
        assertArrayEquals("之前的内容".toByteArray(), file.readBytes())
    }

    // ---------- 8.7 锁屏 ----------

    @Test
    fun `8_7 a picked file is not read while locked and then asks once`() {
        val s = seeded()
        openCashbookBackup()
        val before = h.files.snap()
        h.tap("从文件恢复", tappable("从文件恢复"))
        var request: android.content.Intent? = null
        checkNotNull(h.scenario).onActivity { request = org.robolectric.Shadows.shadowOf(it).nextStartedActivityForResult?.intent }
        checkNotNull(h.scenario).moveToState(Lifecycle.State.CREATED)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        h.files.now += 61_000
        checkNotNull(h.scenario).moveToState(Lifecycle.State.RESUMED)
        h.see("锁屏", hasText("输入密码"))
        // 锁着时这个文件里还不是备份：要是锁着就读了，读到的是这串字，解锁后就不会弹确认框
        val bytes = s.file.readBytes()
        s.file.writeText("不是备份")
        checkNotNull(h.scenario).onActivity {
            org.robolectric.Shadows.shadowOf(it).receiveResult(
                request!!,
                android.app.Activity.RESULT_OK,
                android.content.Intent().setData(android.net.Uri.fromFile(s.file)),
            )
        }
        Thread.sleep(500)
        rule.waitForIdle()
        assertEquals(0, h.count(hasText("从备份恢复？")))
        s.file.writeBytes(bytes)

        h.enterPin("123456")

        h.see("解锁后问一次", inDialog("将被删掉的账本"))
        assertEquals(1, h.count(inDialog("从备份恢复？")))
        assertEquals(before.dbs, h.files.snap().dbs)
        confirm()
        dismissResult("已恢复 4 本账本")
    }

    // ---------- 8.8 与 L3 ----------

    /** 让恢复停在第一步，返回放行用的开关；[starts] 数恢复开始了几次。 */
    private fun hold(starts: IntArray = IntArray(1), fail: Boolean = false): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        h.hub.restoreHook = { stage ->
            if (stage == RestoreStage.RowsStaged) {
                starts[0]++
                gate.await()
                if (fail) error("假故障")
            }
        }
        return gate
    }

    private val progress = hasText("正在恢复", substring = true)

    /** 进度层盖着时，点下面的返回箭头和按系统返回都没有用。 */
    private fun assertBlocked() {
        rule.onNodeWithContentDescription("返回").performClick()
        rule.waitForIdle()
        back()
        assertEquals("进度层还在", 1, h.count(progress))
        assertEquals("还停在备份页", 1, h.count(tappable("备份到文件")))
    }

    @Test
    fun `L3 a blocking layer covers the app until the restore succeeds`() {
        val s = seeded()
        openCashbookBackup()
        val gate = hold()
        pickFile(s.file)
        confirm()

        h.see("进度层", progress)
        assertBlocked()

        gate.complete(Unit)
        h.see("恢复完成", inDialog("已恢复 4 本账本"))
        assertEquals(0, h.count(progress))
    }

    @Test
    fun `L3 the layer goes away after a failed restore and the page works again`() {
        val s = seeded()
        openCashbookBackup()
        val gate = hold(fail = true)
        pickFile(s.file)
        confirm()
        h.see("进度层", progress)
        assertBlocked()

        gate.complete(Unit)

        dismissResult("恢复失败，现有数据没有改动")
        assertEquals(0, h.count(progress))
        h.tap("返回", hasContentDescription("返回"))
        h.see("回到设置页", selectedTab("设置"))
    }

    @Test
    fun `8_8 a double tap restores once and recreating the screen does not cancel it`() {
        val s = seeded()
        openCashbookBackup()
        val starts = IntArray(1)
        val gate = hold(starts)
        pickFile(s.file)
        h.see("确认框", inDialog("从备份恢复？"))
        val click = rule.onNode(tappable("恢复")).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        rule.runOnUiThread { click(); click() }
        h.see("进度层", progress)

        checkNotNull(h.scenario).recreate()
        h.see("重建后进度层还在", progress)
        gate.complete(Unit)

        dismissResult("已恢复 4 本账本")
        checkNotNull(h.scenario).recreate()
        h.see("总览", INVEST_OVERVIEW)
        assertEquals("重建后不再提示", 0, h.count(hasText("已恢复", substring = true)))
        assertEquals(1, starts[0])
        assertEquals(allNames, h.files.liveNames())
    }

    @Test
    fun `8_3 an entry recorded after the backup is gone from a ledger already open`() {
        val s = seeded(change = false)
        h.switchLedger("A股", "生活账本")
        runBlocking { addEntry(h.hub.current.value, 77_700, "备份后记的") }
        rule.openTab("报表")
        rule.openTab("记账")
        h.see("恢复前有", hasText("备份后记的", substring = true))
        openCashbookBackup()

        pickFile(s.file)
        confirm()
        dismissResult("已恢复 4 本账本")

        h.switchLedger("A股", "生活账本")
        h.see("备份里的账", hasText("假午饭", substring = true))
        assertEquals(0, h.count(hasText("备份后记的", substring = true)))
    }
}
