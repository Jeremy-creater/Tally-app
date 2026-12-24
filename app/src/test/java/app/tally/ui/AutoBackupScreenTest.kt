package app.tally.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.tally.core.backup.AutoBackupRules
import app.tally.core.backup.AutoBackupSettings
import app.tally.ledger.TempDirAutoBackupFolder
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * F21-8～F21-12：备份页最下面的“自动备份”一块（效果图 .claude/design/auto-backup-0.18.html）：没开、开着、上次失败三种样子；
 * 选文件夹、换文件夹、关掉。真的 MainActivity 和账本中心；系统的“选择文件夹”界面用假的结果代替，
 * 文件夹用临时目录代替（名字就是界面上显示的文件夹名）。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class AutoBackupScreenTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)
    private lateinit var root: File
    private lateinit var a: TempDirAutoBackupFolder
    private lateinit var b: TempDirAutoBackupFolder
    private val day = 24 * 3600_000L
    private val resolver get() = h.app.contentResolver

    private val explanation = "每天第一次打开 App 时，自动备份一份到你选的文件夹，只留最近 7 份。选一个会同步出手机的文件夹（网盘 App 的同步文件夹、SD 卡），手机丢了也找得回。"
    private val warning = "自动备份没有加密，拿到这个文件夹的人都能看到你的账目。"
    private val turnOn = "选择文件夹，开启自动备份"
    private val subText = "每天第一次打开 App 时备份，只留最近 7 份"

    @Before
    fun setUp() {
        h.setUp()
        h.files.now = UiFixture.at(2026, 12, 21, 10, 0)
        root = Files.createTempDirectory("tally-auto-screen").toFile()
        a = TempDirAutoBackupFolder(File(root, "a/Tally备份"))
        b = TempDirAutoBackupFolder(File(root, "b/网盘同步"))
        resolver.persistedUriPermissions.forEach { resolver.releasePersistableUriPermission(it.uri, READ_WRITE) }
        useFakeFolders()
    }

    @After
    fun tearDown() {
        h.tearDown()
        root.deleteRecursively()
    }

    /** 记下的地址换成临时目录；不认识的地址当成拿不到的文件夹。每次新开容器都要再装一次。 */
    private fun useFakeFolders() {
        checkNotNull(h.container).autoBackupFolder = { _, uri ->
            when (uri) {
                TREE_A.toString() -> a
                TREE_B.toString() -> b
                else -> throw SecurityException("unknown folder $uri")
            }
        }
    }

    private fun today() = AutoBackupRules.fileName(LocalDate.of(2026, 12, 21))

    private fun settings(): AutoBackupSettings = runBlocking { h.hub.autoBackupSettings() }

    private fun persisted(): List<Uri> = resolver.persistedUriPermissions.map { it.uri }

    private fun persistedReadWrite(uri: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }

    private fun openBackupPage() {
        h.see("首页", homeTab)
        rule.openFromSettings("备份与恢复")
        h.see("备份页", tappable("从文件恢复"))
    }

    private fun tapScrolled(text: String) {
        h.see(text, tappable(text))
        rule.onNode(tappable(text)).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** 点 [button] 打开系统的“选择文件夹”界面，交回 [tree]；null 表示用户按了返回、什么都没选。 */
    private fun pickFolder(button: String, tree: Uri?) {
        tapScrolled(button)
        val scenario = checkNotNull(h.scenario)
        var request: Intent? = null
        scenario.onActivity { request = shadowOf(it).nextStartedActivityForResult?.intent }
        assertNotNull("没有打开系统的选择文件夹界面", request)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, request!!.action)
        scenario.onActivity {
            if (tree == null) {
                shadowOf(it).receiveResult(request!!, Activity.RESULT_CANCELED, null)
            } else {
                shadowOf(it).receiveResult(request!!, Activity.RESULT_OK, Intent().setData(tree))
            }
        }
        rule.waitForIdle()
    }

    /** 等一会儿 [condition] 会不会成立（用来确认“没有多写”）。 */
    private fun happens(timeoutMs: Long, condition: () -> Boolean): Boolean = try {
        rule.waitUntil(timeoutMs) { rule.waitForIdle(); condition() }
        true
    } catch (e: ComposeTimeoutException) {
        false
    }

    private fun assertOffState() {
        h.see("标题", hasText("自动备份"))
        h.see("说明", hasText(explanation))
        h.see("没加密的提醒", hasText(warning))
        h.see("开启按钮", tappable(turnOn))
        assertEquals(0, h.count(hasText("换文件夹")))
        assertEquals(0, h.count(hasText("关闭自动备份")))
        assertEquals(0, h.count(hasText("上次自动备份", substring = true)))
        assertEquals(0, h.count(hasText("自动备份：已开启")))
    }

    // 8.1：默认没开：标题、说明、没加密的提醒和开启按钮；上面原来的按钮还在
    @Test
    fun `off state shows the heading, explanation, warning and the button`() {
        h.launch()
        openBackupPage()

        assertOffState()
        assertEquals(1, h.count(tappable("备份到文件")))
        assertEquals(1, h.count(tappable("从文件恢复")))
    }

    // 8.2：选好文件夹：长期授权记下了，页面变成“已开启”并写着文件夹名，今天的自动备份马上写进去
    @Test
    fun `choosing a folder keeps the permission, shows it on and writes today's file`() {
        h.launch()
        openBackupPage()

        pickFolder(turnOn, TREE_A)

        h.until("今天的自动备份写进文件夹") { a.names() == listOf(today()) }
        assertTrue("没记下文件夹的读写授权：${persisted()}", persistedReadWrite(TREE_A))
        assertEquals(TREE_A.toString(), settings().folder)
        h.see("已开启", hasText("自动备份：已开启"))
        h.see("文件夹名", hasText("文件夹：Tally备份"))
        h.see("说明", hasText(subText))
        h.see("上次自动备份", hasText("上次自动备份：今天"))
        h.see("没加密的提醒", hasText(warning))
        h.see("换文件夹", tappable("换文件夹"))
        h.see("关闭", tappable("关闭自动备份"))
        assertEquals(0, h.count(tappable(turnOn)))
    }

    // 8.3：开 → 换 → 关：新文件夹当天写一份，旧文件不动；关掉后授权放掉、回到没开的样子、文件都还在，第二天打开不再写
    @Test
    fun `change folder then turn off keeps every file and writes nothing afterwards`() {
        h.launch()
        openBackupPage()
        pickFolder(turnOn, TREE_A)
        h.until("文件夹 A 写出今天的") { a.names() == listOf(today()) }
        h.see("文件夹名 A", hasText("文件夹：Tally备份"))
        val inA = a.contents()

        pickFolder("换文件夹", TREE_B)

        h.until("文件夹 B 写出今天的") { b.names() == listOf(today()) }
        h.see("文件夹名 B", hasText("文件夹：网盘同步"))
        assertEquals("旧文件夹里的文件不该动", inA, a.contents())
        assertTrue("没记下新文件夹的授权", persistedReadWrite(TREE_B))
        assertFalse("旧文件夹的授权该放掉：${persisted()}", TREE_A in persisted())
        assertEquals(TREE_B.toString(), settings().folder)
        val inB = b.contents()

        tapScrolled("关闭自动备份")

        h.until("关掉后设置全清") { settings() == AutoBackupSettings() }
        assertOffState()
        assertEquals("授权都该放掉", emptyList<Uri>(), persisted())
        assertEquals(inA, a.contents())
        assertEquals(inB, b.contents())

        // 第二天重新打开 App：已经关了，什么都不写
        checkNotNull(h.scenario).close()
        h.files.stop(checkNotNull(h.container))
        h.files.now += day
        h.start()
        useFakeFolders()
        h.launch()
        h.see("首页", homeTab)
        assertFalse("关了以后不该再写", happens(1_500) { a.writeLog.size > 1 || b.writeLog.size > 1 })
        assertEquals(inA, a.contents())
        assertEquals(inB, b.contents())
        assertEquals(AutoBackupSettings(), settings())
    }

    // 8.4：文件夹的授权被收回：红字写失败日期和原因，“换文件夹”还在（颜色测不了，只测文字）
    @Test
    fun `a failed auto backup shows the reason and date`() {
        a.failList = { SecurityException("revoked") }
        runBlocking { h.hub.setAutoFolder(TREE_A.toString()) }
        h.launch()
        h.until("记下失败") { settings().error != null }

        openBackupPage()

        h.see("失败一行", hasText("上次自动备份失败（12月21日）：找不到这个文件夹或没有权限了，请换个文件夹"))
        h.see("已开启", hasText("自动备份：已开启"))
        h.see("换文件夹", tappable("换文件夹"))
        h.see("关闭", tappable("关闭自动备份"))
        assertEquals(0, h.count(hasText("上次自动备份：今天")))
    }

    // 8.5：设置在进备份页时读，不是在 App 一打开时读
    @Test
    fun `the settings are read when the backup page opens`() {
        h.launch()
        h.see("首页", homeTab)
        rule.waitForIdle()
        runBlocking {
            h.hub.setAutoFolder(TREE_A.toString())
            h.hub.markAutoBackedUp(h.files.now, TREE_A.toString())
        }

        openBackupPage()

        h.see("已开启", hasText("自动备份：已开启"))
        h.see("文件夹名", hasText("文件夹：Tally备份"))
        h.see("上次自动备份", hasText("上次自动备份：今天"))
    }

    // 8.6：打开选文件夹界面后什么都没选就回来：什么都不变
    @Test
    fun `cancelling the folder picker changes nothing`() {
        h.launch()
        openBackupPage()

        pickFolder(turnOn, null)

        assertOffState()
        assertEquals(emptyList<Uri>(), persisted())
        assertEquals(AutoBackupSettings(), settings())
        assertEquals(emptyList<String>(), a.names())
        assertEquals(emptyList<String>(), b.names())
    }

    private companion object {
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val TREE_A: Uri = Uri.parse("content://com.example.docs/tree/primary%3ATally%E5%A4%87%E4%BB%BD")
        val TREE_B: Uri = Uri.parse("content://com.example.docs/tree/primary%3ASync")
    }
}
