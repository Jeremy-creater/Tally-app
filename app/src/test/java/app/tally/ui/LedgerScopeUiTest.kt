package app.tally.ui

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ledger.LedgerHub
import app.tally.ledger.backed
import app.tally.ledger.liveIds
import app.tally.ledger.liveNames
import app.tally.ui.settings.WIPE_INPUT_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * M6-8.13：切到另一本账本后，通过界面导出、清空只作用于新的当前账本；原来那本（文件备份页是在它当前时打开过的）
 * 一行都不变，meta.db 也不变。备份和恢复从 M8 起是整机范围：备份含全部账本，恢复把每一本换回备份时的内容。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerScopeUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val b = "ledger_2.db"

    private fun assertAUnchanged(step: String, a: List<String>, meta: List<String>) {
        assertEquals("$step：生活账本不该变", a, h.files.dump(TALLY))
        assertEquals("$step：meta.db 不该变", meta, h.files.dump(META))
    }

    @Test
    fun `M6-8_13 backup, export, wipe and restore through the UI after switching act on the new ledger only`() {
        h.on(1) { UiFixture.seedFDec(it.db) }
        h.add(1, 100, note = "A-only")
        val id = h.create("旅行")
        assertEquals(2L, id)
        h.add(id, 1500, note = "B1", at = UiFixture.at(2026, 12, 2, 9, 0))
        h.add(id, 2500, note = "B2", at = UiFixture.at(2026, 12, 6, 9, 0))

        h.launch()
        h.see("首页", homeTab)
        // 在生活账本是当前账本时打开过备份页
        rule.openFromSettings("备份与恢复")
        h.see("备份页", tappable("备份到文件"))
        h.goHome()
        h.switchLedger("生活账本", "旅行")
        val a = h.files.dump(TALLY)
        val meta = h.files.dump(META)
        assertEquals(11, h.files.count(TALLY, "entry"))

        // (1) 导出 CSV（本月）
        rule.openFromSettings("导出 CSV")
        h.see("导出页", tappable("本月"))
        val csv = tmp.newFile("out.csv")
        h.pick("选择保存位置并导出", csv)
        h.see("导出完成", hasText("已导出 2 条"))
        val lines = csv.readText(Charsets.UTF_8).lines().filter { it.isNotBlank() }
        assertEquals("表头加两行：$lines", 3, lines.size)
        assertTrue(lines.any { "B1" in it })
        assertTrue(lines.any { "B2" in it })
        assertFalse(lines.any { "A-only" in it })
        assertAUnchanged("导出", a, meta)
        h.goHome()

        // (2) 备份到文件
        rule.openFromSettings("备份与恢复")
        h.see("备份页", tappable("备份到文件"))
        val backup = tmp.newFile("backup.json")
        h.pick("备份到文件", backup)
        h.see("备份完成", hasText("已备份到文件"))
        val decoded = AppBackupCodec.decode(backup.readText(Charsets.UTF_8)) as AppBackupDecodeResult.Full
        assertEquals(10, decoded.backup.formatVersion)
        val books = decoded.backup.ledgers
        assertEquals(listOf("生活账本", "旅行"), books.map { it.name })
        assertEquals(11, books[0].cashbook!!.entries.size)
        assertEquals(listOf("B1", "B2"), books[1].cashbook!!.entries.map { it.note }.sorted())
        assertEquals(emptyList<String>(), books.flatMap { it.cashbook!!.settings.keys }.filter { it.startsWith("lock.") })
        // F21-1：备份写成功后 meta.db 只多一行“上次备份”的时间，别的一点不变；生活账本照旧不变
        val metaAfterBackup = h.files.dump(META)
        assertEquals("备份：meta.db 只多一行上次备份时间", (meta + "setting: backup.lastAt|${h.files.now}").sorted(), metaAfterBackup.sorted())
        assertAUnchanged("备份", a, metaAfterBackup)
        h.goHome()

        // (3) 清空全部记录
        rule.openTab("设置")
        h.see("清空按钮", tappable("清空全部记录"))
        rule.onNode(tappable("清空全部记录")).performScrollTo().performClick()
        h.tap("继续", tappable("继续"))
        h.see("输入框", hasTestTag(WIPE_INPUT_TAG))
        rule.onNode(hasTestTag(WIPE_INPUT_TAG)).performScrollTo().performTextInput("清空")
        rule.waitForIdle()
        h.tap("清空", tappable("清空") and !hasSetTextAction())
        h.until("旅行清空了") { h.files.count(b, "entry") == 0 }
        assertEquals(11, h.files.count(TALLY, "entry"))
        assertAUnchanged("清空", a, metaAfterBackup)

        // (4) 从文件恢复：整机范围，两本都换回备份时的内容
        val aBacked = h.files.backed(TALLY)
        rule.openFromSettings("备份与恢复")
        h.see("恢复按钮", tappable("从文件恢复"))
        h.pick("从文件恢复", backup)
        h.see("恢复确认", hasText("会覆盖现有数据", substring = true))
        h.tap("恢复", tappable("恢复"))
        h.see("恢复完成", hasText("已恢复 2 本账本"))
        val (newA, newB) = h.files.liveIds().map { LedgerHub.fileName(it) }
        assertEquals(listOf("生活账本", "旅行"), h.files.liveNames())
        assertEquals(listOf("B1", "B2"), h.files.notes(newB))
        assertEquals("生活账本内容和备份时一样", aBacked, h.files.backed(newA))
    }
}
