package app.tally.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.ledger.HubBackup
import app.tally.ledger.TempDirAutoBackupFolder
import app.tally.ui.invest.FakePages
import app.tally.ui.invest.FakeScan
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import app.tally.ui.invest.InvestExportKind
import app.tally.ui.invest.SCAN_CACHE_DIR
import app.tally.ui.invest.scanEngineOverride
import androidx.compose.ui.test.hasTestTag
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 在投资账本里打开 App 自己的系统界面（导出、备份、恢复、自动备份选文件夹、选图片、拍照）再回来：
 * 不再要账本密码，选的结果照常处理；用掉这一次以后，普通的离开再回来照样上锁（F22-3，表格第 4 行）。
 * 真的 MainActivity 和进程生命周期；系统界面的结果由测试交回，识别引擎是假的。全部假数据（见 [LedgerPinUi]）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LedgerPinPickerReturnTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val u = LedgerPinUi(rule)
    private val h get() = u.h
    private val scan = FakeScan(FakePages.fills(FakePages.buyEtf))
    private val settingsPage = hasTestTag(INVEST_SETTINGS_TAG)
    private val cacheDir: File get() = File(h.app.cacheDir, SCAN_CACHE_DIR)

    @Before
    fun setUp() {
        scanEngineOverride = scan.engine
        forgetProviderRoots()
        u.setUp()
        cacheDir.deleteRecursively()
    }

    @After
    fun tearDown() {
        u.tearDown()
        cacheDir.deleteRecursively()
        scanEngineOverride = null
    }

    /** FileProvider 把缓存目录记在静态表里，Robolectric 每个测试换一个目录，要清掉。 */
    private fun forgetProviderRoots() {
        val field = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        field.isAccessible = true
        (field.get(null) as MutableMap<*, *>).clear()
    }

    private fun openUnlocked() {
        u.launchPastAppLock()
        u.unlockA()
    }

    /** 投资账本“设置”页里的一项（设置页内容陆续读出，直接触发点击）。 */
    private fun openFromInvestSettings(item: String, page: androidx.compose.ui.test.SemanticsMatcher) {
        h.tap("设置", bottomTab("设置"))
        h.see("投资设置页", settingsPage)
        h.see(item, tappable(item))
        rule.onNode(tappable(item)).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        h.see("$item 页", page)
    }

    private fun tapScrolled(text: String) {
        h.see(text, tappable(text))
        rule.onNode(tappable(text)).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    /** 点了按钮、离开去系统界面、回来、交回结果：锁页不出。 */
    private fun leaveAndReturnWith(request: Intent, data: Intent?) {
        u.leave()
        u.back()
        u.deliverOk(request, data)
        assertEquals("从自己的系统界面回来不该要账本密码", 0, h.count(u.lockPage))
        assertEquals(0, h.count(u.forgot))
    }

    /** 用掉这一次以后，普通的离开再回来照样上锁。 */
    private fun plainTripLocks(where: String) {
        u.leave()
        u.back()
        u.assertLockedNoData("$where 之后普通的离开再回来")
    }

    private fun requestOf(what: String): Intent {
        var request: Intent? = null
        u.scenario().onActivity { request = org.robolectric.Shadows.shadowOf(it).nextStartedActivityForResult?.intent }
        assertNotNull("没有打开系统界面：$what", request)
        return request!!
    }

    // ---------- 导出 CSV（三种） ----------

    @Test
    fun `E-05 each investment CSV export comes back unlocked and writes the file`() {
        openUnlocked()
        openFromInvestSettings("导出 CSV", tappable(InvestExportKind.TRADES.button))
        for (kind in InvestExportKind.entries) {
            val file = tmp.newFile("${kind.name}.csv")
            tapScrolled(kind.button)
            assertEquals("上一次的结果清掉了", 0, h.count(hasText("已导出", substring = true)))
            val request = requestOf(kind.button)
            leaveAndReturnWith(request, Intent().setData(Uri.fromFile(file)))
            h.see("${kind.button} 写好了", hasText("已导出", substring = true))
            h.until("${kind.button} 的文件有内容") { file.length() > 0 }
            plainTripLocks(kind.button)
            // 解锁后回到导出页（停在原来的页面）
            h.enterPin("246810")
            h.see("回到导出页", tappable(kind.button))
        }
    }

    // ---------- 备份到文件 ----------

    @Test
    fun `E-05 backup to a file comes back unlocked and writes a readable backup`() {
        openUnlocked()
        openFromInvestSettings("备份与恢复", tappable("从文件恢复"))
        val file = tmp.newFile("backup.json")
        tapScrolled("备份到文件")
        val request = requestOf("备份到文件")
        leaveAndReturnWith(request, Intent().setData(Uri.fromFile(file)))
        h.see("备份完成", hasText("已备份到文件"))
        assertTrue(file.length() > 0)
        assertTrue(AppBackupCodec.decode(file.readText(Charsets.UTF_8)) is AppBackupDecodeResult.Full)
        plainTripLocks("备份到文件")
    }

    // ---------- 从文件恢复 ----------

    @Test
    fun `E-05 restore from a file comes back unlocked and shows the confirm dialog`() {
        val file = tmp.newFile("full.json")
        file.writeText(AppBackupCodec.encode(runBlocking { (h.hub.backupAll() as HubBackup.Ok).backup }))
        openUnlocked()
        openFromInvestSettings("备份与恢复", tappable("从文件恢复"))
        tapScrolled("从文件恢复")
        val request = requestOf("从文件恢复")
        leaveAndReturnWith(request, Intent().setData(Uri.fromFile(file)))
        h.see("恢复确认框", hasText("从备份恢复？") and hasAnyAncestor(isDialog()))
        h.tap("取消", tappable("取消"))
        plainTripLocks("从文件恢复")
    }

    // ---------- 自动备份选文件夹 ----------

    @Test
    fun `E-05 choosing the auto-backup folder comes back unlocked and turns auto backup on`() {
        val folder = TempDirAutoBackupFolder(tmp.newFolder("Tally备份"))
        val tree = Uri.parse("content://com.example.docs/tree/primary%3ATally%E5%A4%87%E4%BB%BD")
        checkNotNull(h.container).autoBackupFolder = { _, uri ->
            if (uri == tree.toString()) folder else throw SecurityException("unknown folder $uri")
        }
        openUnlocked()
        openFromInvestSettings("备份与恢复", tappable("从文件恢复"))
        tapScrolled("选择文件夹，开启自动备份")
        val request = requestOf("选择文件夹")
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, request.action)
        leaveAndReturnWith(request, Intent().setData(tree))
        h.see("自动备份开了", hasText("自动备份：已开启"))
        h.until("今天的自动备份写进文件夹") { folder.names().isNotEmpty() }
        plainTripLocks("选文件夹")
        // 先按副本放掉授权（边遍历边放会改到正在遍历的列表）
        val granted = h.app.contentResolver.persistedUriPermissions.toList()
        granted.forEach { h.app.contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        h.app.contentResolver.persistedUriPermissions.forEach {
            h.app.contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    // ---------- 识别图片：选图片、拍照 ----------

    private fun writeImage(file: File): File {
        file.parentFile?.mkdirs()
        val bitmap = Bitmap.createBitmap(1100, 2400, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun openEntry() {
        h.tap("＋", plusButton)
        h.see("记一笔页的拍照按钮", tappable("拍照识别"))
    }

    @Test
    fun `E-05 picking images to scan comes back unlocked and the image is recognised`() {
        openUnlocked()
        openEntry()
        tapScrolled("选图片识别")
        val request = requestOf("选图片识别")
        leaveAndReturnWith(request, Intent().setData(Uri.fromFile(writeImage(tmp.newFile("pick.png")))))
        h.see("核对页", hasText("认出 1 笔"))
        plainTripLocks("选图片识别")
    }

    @Suppress("DEPRECATION")
    @Test
    fun `E-05 taking a photo to scan comes back unlocked and the photo is recognised`() {
        openUnlocked()
        openEntry()
        tapScrolled("拍照识别")
        val request = requestOf("拍照识别")
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, request.action)
        val output = checkNotNull(request.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT))
        writeImage(File(cacheDir, checkNotNull(output.lastPathSegment)))
        leaveAndReturnWith(request, Intent())
        h.see("核对页", hasText("认出 1 笔"))
        plainTripLocks("拍照识别")
    }

    // ---------- 附加 A-4：取消也用掉这一次 ----------

    @Test
    fun `A-4 a cancelled export with no trip away uses up the pass, the next trip locks`() {
        openUnlocked()
        openFromInvestSettings("导出 CSV", tappable(InvestExportKind.TRADES.button))
        tapScrolled(InvestExportKind.TRADES.button)
        val request = requestOf("导出交易记录")
        u.deliverCanceled(request)
        assertEquals(0, h.count(u.lockPage))
        plainTripLocks("取消导出")
    }

    // ---------- WI-18 Fix A：在系统界面里待超过 60 秒，应用锁重新锁上，账本也要重新锁上 ----------

    /** 打开导出、去系统界面待 61 秒（应用锁超时）、回来、交回结果：先是应用锁，解开后是账本锁页。 */
    private fun exportTripPastAppLockTimeout(): File {
        openUnlocked()
        openFromInvestSettings("导出 CSV", tappable(InvestExportKind.TRADES.button))
        val file = tmp.newFile("timeout.csv")
        tapScrolled(InvestExportKind.TRADES.button)
        val request = requestOf(InvestExportKind.TRADES.button)
        u.leave()
        h.files.now += 61_000
        u.back()
        u.deliverOk(request, Intent().setData(Uri.fromFile(file)))
        h.see("应用锁", u.appLock)
        return file
    }

    @Test
    fun `R-10 an app lock timeout during a picker trip shows the ledger lock page after the app PIN`() {
        exportTripPastAppLockTimeout()
        h.enterPin("123456")
        rule.waitForIdle()
        u.assertLockedNoData("应用锁超时、输应用锁密码之后")
        h.enterPin("246810")
        h.see("解锁后回到导出页", tappable(InvestExportKind.TRADES.button))
    }

    @Test
    fun `R-11 an app lock timeout during a picker trip shows the ledger lock page after a verified unlock`() {
        exportTripPastAppLockTimeout()
        u.scenario().onActivity { h.hub.appLock.unlockVerified() }
        rule.waitForIdle()
        u.assertLockedNoData("应用锁超时、指纹解锁之后")
    }
}
