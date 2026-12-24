package app.tally.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.BackupCrypto
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.BackupRepository
import app.tally.data.EntryRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * 从“设置”进入“备份与恢复”。系统的“保存文件 / 打开文件”界面用一个假的结果登记处代替（直接返回一个临时文件），
 * 其余（读写文件、数据库）都是真的。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class BackupScreenTest {
    @get:Rule
    val rule = createComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    /** 代替系统的文件选择界面：记下请求的输入（默认文件名或文件类型），马上返回 [next]。 */
    private class FakePicker : ActivityResultRegistry() {
        var next: Uri? = null
        val inputs = mutableListOf<Any?>()
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            inputs += input
            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(next))
        }
    }

    private val picker = FakePicker()

    private fun open() {
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = picker
        }
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TallyApp(UiFixture.container(db)) }
        }
        rule.waitForNode(homeTab)
        rule.openFromSettings("备份与恢复")
        rule.waitForNode(tappable("备份到文件"))
    }

    private fun entryCount() = runBlocking { db.entryDao().count() }

    private fun addOne() = runBlocking {
        EntryRepository(db, clock = { UiFixture.now }).add(
            ValidEntry(EntryType.EXPENSE, 100, Currency.CNY, 100, 1_000_000, db.category("三餐").id, UiFixture.now, "", emptySet()),
        )
    }

    private fun backupFile(): File {
        val file = tmp.newFile("tally-backup-2026-12-08.json")
        picker.next = Uri.fromFile(file)
        rule.onNode(tappable("备份到文件")).performClick()
        rule.waitForNode(hasText("已备份", substring = true))
        return file
    }

    // W9-12
    @Test
    fun `screen says plainly the file is not encrypted and the lock password is not included`() {
        open()
        rule.waitForNode(hasText("未加密", substring = true))
        rule.waitForNode(hasText("拿到这个文件的人都能看到", substring = true))
        rule.waitForNode(hasText("不包含应用锁密码", substring = true))
        rule.waitForNode(tappable("从文件恢复"))
    }

    @Test
    fun `backup writes a decodable file with the default dated name`() {
        runBlocking { UiFixture.seedFDec(db) }
        open()
        val file = backupFile()
        assertEquals("tally-backup-2026-12-08.json", picker.inputs.single())
        val decoded = AppBackupCodec.decode(file.readText(Charsets.UTF_8)) as AppBackupDecodeResult.Full
        val snapshot = decoded.backup.ledgers.single().cashbook!!
        assertEquals(10, snapshot.entries.size)
        assertEquals(runBlocking { BackupRepository(db, rule.activityResolver(), clock = { UiFixture.now }).snapshot() }, snapshot)
    }

    // W9-12
    @Test
    fun `restore asks first, cancel leaves the data alone, confirm restores`() {
        runBlocking { UiFixture.seedFDec(db) }
        open()
        val file = backupFile()
        addOne()
        assertEquals(11, entryCount())

        picker.next = Uri.fromFile(file)
        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("会覆盖现有数据", substring = true))
        rule.onNode(tappable("取消")).performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("会覆盖现有数据", substring = true)).fetchSemanticsNodes().isEmpty() }
        assertEquals(11, entryCount())
        assertTrue(picker.inputs.last() is Array<*>)

        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("会覆盖现有数据", substring = true))
        rule.onNode(tappable("恢复")).performClick()
        rule.waitForNode(hasText("已恢复", substring = true))
        assertEquals(10, entryCount())
    }

    @Test
    fun `files that cannot be restored show the reason and change nothing`() {
        runBlocking { UiFixture.seedFDec(db) }
        open()
        val file = tmp.newFile("x.json")

        file.writeText("hello")
        picker.next = Uri.fromFile(file)
        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("文件已损坏", substring = true))

        file.writeText("""{"magic":"other","formatVersion":1}""")
        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("不是 Tally 备份文件", substring = true))

        file.writeText("""{"magic":"tally-backup","formatVersion":11}""")
        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("这个备份来自更新版本的 Tally，请先升级", substring = true))

        assertEquals(0, rule.onAllNodes(hasText("会覆盖现有数据", substring = true)).fetchSemanticsNodes().size)
        assertEquals(10, entryCount())
    }

    private fun field(label: String) = hasText(label) and hasSetTextAction()

    private fun setBackupPassword(pw: String, confirm: String = pw) {
        rule.onNode(field("备份密码（选填，至少 6 位）")).performTextInput(pw)
        rule.onNode(field("再输一次密码")).performTextInput(confirm)
    }

    // F17
    @Test
    fun `with a password the backup file is encrypted and says so`() {
        runBlocking { UiFixture.seedFDec(db) }
        open()
        setBackupPassword("pw-123456")
        val file = backupFile()
        rule.waitForNode(hasText("已加密", substring = true))
        val text = file.readText(Charsets.UTF_8)
        assertTrue(BackupCrypto.isEncrypted(text))
        assertTrue(!text.contains("三餐"))
        assertEquals(AppBackupDecodeResult.NeedsPassword, AppBackupCodec.decode(text))
        assertTrue(AppBackupCodec.decode(text, "pw-123456") is AppBackupDecodeResult.Full)
    }

    @Test
    fun `a short password or two different passwords stop the backup before the file picker opens`() {
        runBlocking { UiFixture.seedFDec(db) }
        open()
        setBackupPassword("abc")
        rule.onNode(tappable("备份到文件")).performClick()
        rule.waitForNode(hasText("密码至少 6 位", substring = true))
        assertTrue(picker.inputs.isEmpty())

        rule.onNode(field("备份密码（选填，至少 6 位）")).performTextInput("def456")
        rule.onNode(tappable("备份到文件")).performClick()
        rule.waitForNode(hasText("两次输入的密码不一致", substring = true))
        assertTrue(picker.inputs.isEmpty())
    }

    @Test
    fun `restoring an encrypted backup asks for the password, a wrong one says so, the right one goes on to confirm`() {
        runBlocking { UiFixture.seedFDec(db) }
        open()
        setBackupPassword("pw-123456")
        val file = backupFile()
        addOne()
        assertEquals(11, entryCount())

        picker.next = Uri.fromFile(file)
        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("这个备份加了密码", substring = true))
        rule.onNode(field("备份密码")).performTextInput("wrong-pw")
        rule.onNode(tappable("确定")).performClick()
        rule.waitForNode(hasText("密码不对，或文件已损坏", substring = true))
        assertEquals(11, entryCount())

        rule.onNode(field("备份密码")).performTextInput("pw-123456")
        rule.onNode(tappable("确定")).performClick()
        rule.waitForNode(hasText("会覆盖现有数据", substring = true))
        assertEquals(11, entryCount())
        rule.onNode(tappable("恢复")).performClick()
        rule.waitForNode(hasText("已恢复", substring = true))
        assertEquals(10, entryCount())
    }

    @Test
    fun `cancelling the password box changes nothing`() {
        runBlocking { UiFixture.seedFDec(db) }
        open()
        setBackupPassword("pw-123456")
        val file = backupFile()
        picker.next = Uri.fromFile(file)
        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("这个备份加了密码", substring = true))
        rule.onNode(tappable("取消")).performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("这个备份加了密码", substring = true)).fetchSemanticsNodes().isEmpty() }
        assertEquals(10, entryCount())
    }

    @Test
    fun `an unencrypted backup restores without asking for a password`() {
        runBlocking { UiFixture.seedFDec(db) }
        open()
        val file = backupFile()
        picker.next = Uri.fromFile(file)
        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("会覆盖现有数据", substring = true))
        assertEquals(0, rule.onAllNodes(hasText("这个备份加了密码", substring = true)).fetchSemanticsNodes().size)
    }
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.activityResolver() =
    androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
