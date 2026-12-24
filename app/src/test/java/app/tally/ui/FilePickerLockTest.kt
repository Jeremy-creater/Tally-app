package app.tally.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.export.DateRangeFilter
import app.tally.core.lock.PinHasher
import app.tally.core.money.Currency
import app.tally.data.BackupRepository
import app.tally.data.EntryRepository
import app.tally.data.ExportRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.security.LockSettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.time.LocalDate

/**
 * FX-2：开着应用锁时在系统文件选择界面停留超过 60 秒。结果经系统的 onActivityResult 交回真实的 MainActivity：
 * 锁着时不写文件、不显示任何账目；解锁后备份/导出/恢复照常完成。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class FilePickerLockTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)
    private var now = UiFixture.now
    private val container = AppContainer(db, clock = { now }, zone = UiFixture.zone, pinHasher = hasher)
    private var scenario: ActivityScenario<MainActivity>? = null
    private val resolver get() = ApplicationProvider.getApplicationContext<Context>().contentResolver

    /** 同 AppLockTest：Robolectric 里由测试把界面的开始/停止转给 ProcessLifecycleOwner。 */
    @Before
    fun forwardActivityLifecycleToProcess() {
        val registry = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            override fun onActivityResumed(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            override fun onActivityPaused(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            override fun onActivityStopped(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    @After
    fun close() {
        scenario?.close()
        AppContainer.install(null)
        db.close()
    }

    private val lockTitle = hasText("输入密码")
    private val restoreDialog = hasText("会覆盖现有数据", substring = true)

    private fun ComposeTestRule.waitForNode(matcher: SemanticsMatcher) =
        waitUntil(5_000) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun appears(matcher: SemanticsMatcher): Boolean = try {
        rule.waitForNode(matcher)
        true
    } catch (e: ComposeTimeoutException) {
        false
    }

    private fun assertAppears(what: String, matcher: SemanticsMatcher) = assertTrue("没有出现：$what", appears(matcher))

    private fun count(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().size

    private fun enterPin() {
        for (ch in "123456") rule.onNode(tappable(ch.toString())).performClick()
    }

    private fun launch(withLock: Boolean): ActivityScenario<MainActivity> {
        if (withLock) runBlocking { LockSettingsRepository(db, hasher).setPin("123456") }
        AppContainer.install(container)
        val s = ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
        if (withLock) {
            rule.waitForNode(lockTitle)
            enterPin()
        }
        rule.waitForNode(homeTab)
        return s
    }

    private fun openMenuPage(item: String, ready: String) {
        rule.openFromSettings(item)
        rule.waitForNode(tappable(ready))
    }

    /** 点按钮打开系统文件界面，返回它发出的请求。 */
    private fun startPicker(s: ActivityScenario<MainActivity>, button: String): Intent {
        rule.onNode(tappable(button)).performClick()
        rule.waitForIdle()
        var request: Intent? = null
        s.onActivity { request = shadowOf(it).nextStartedActivityForResult?.intent }
        assertNotNull("没有打开系统文件界面", request)
        return request!!
    }

    private fun deliver(s: ActivityScenario<MainActivity>, request: Intent, file: File) = s.onActivity {
        shadowOf(it).receiveResult(request, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
    }

    /** 在文件界面里停留 61 秒后带着结果回来；[resultFirst] 表示结果在界面回到前台之前就送到。停在锁屏上。 */
    private fun stayAwayAndReturn(s: ActivityScenario<MainActivity>, request: Intent, file: File, resultFirst: Boolean) {
        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        now += 61_000
        if (resultFirst) deliver(s, request, file)
        s.moveToState(Lifecycle.State.RESUMED)
        rule.waitForNode(lockTitle)
        if (!resultFirst) deliver(s, request, file)
        // 读写在后台线程：给“锁着时偷偷干活”留出时间，好让下面的断言抓得到
        Thread.sleep(500)
        rule.waitForIdle()
    }

    private fun assertNothingReachable() {
        assertEquals(1, count(lockTitle))
        assertEquals(0, count(hasText("已备份", substring = true)))
        assertEquals(0, count(hasText("已导出", substring = true)))
        assertEquals(0, count(restoreDialog))
        assertEquals(0, count(tappable("备份到文件")))
        assertEquals(0, count(tappable("选择保存位置并导出")))
    }

    private fun backupCompletesAfterUnlock(resultFirst: Boolean) {
        runBlocking { UiFixture.seedFDec(db) }
        val s = launch(withLock = true)
        openMenuPage("备份与恢复", "备份到文件")
        val request = startPicker(s, "备份到文件")
        val file = tmp.newFile("backup.json")

        stayAwayAndReturn(s, request, file, resultFirst)
        assertNothingReachable()
        assertEquals("锁着时不应写出账目", 0L, file.length())

        enterPin()
        assertAppears("已备份到文件", hasText("已备份到文件"))
        val decoded = AppBackupCodec.decode(file.readText(Charsets.UTF_8)) as AppBackupDecodeResult.Full
        val snapshot = decoded.backup.ledgers.single().cashbook!!
        assertEquals(10, snapshot.entries.size)
        assertEquals(runBlocking { BackupRepository(db, resolver, clock = { now }).snapshot() }, snapshot)
    }

    @Test
    fun `backup picked after 61 s is written after unlocking`() = backupCompletesAfterUnlock(resultFirst = false)

    @Test
    fun `backup result that arrives before the app is foreground again also waits for unlock`() =
        backupCompletesAfterUnlock(resultFirst = true)

    @Test
    fun `CSV export picked after 61 s writes the range chosen before leaving`() {
        runBlocking { UiFixture.seedFDec(db) }
        val s = launch(withLock = true)
        openMenuPage("导出 CSV", "本月")
        rule.onNode(tappable("上月")).performClick()
        val request = startPicker(s, "选择保存位置并导出")
        val file = tmp.newFile("out.csv")

        stayAwayAndReturn(s, request, file, resultFirst = false)
        assertNothingReachable()
        assertEquals("锁着时不应写出账目", 0L, file.length())

        enterPin()
        assertAppears("已导出 1 条", hasText("已导出 1 条"))
        val expected = tmp.newFile("expected.csv")
        val november = DateRangeFilter(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), UiFixture.zone)
        runBlocking { ExportRepository(db, resolver, UiFixture.zone).export(Uri.fromFile(expected), november) }
        assertArrayEquals(expected.readBytes(), file.readBytes())
    }

    @Test
    fun `restore file picked after 61 s still asks for confirmation after unlocking`() {
        runBlocking { UiFixture.seedFDec(db) }
        val file = tmp.newFile("backup.json")
        runBlocking {
            BackupRepository(db, resolver, clock = { now }).writeTo(Uri.fromFile(file))
            EntryRepository(db, clock = { now }).add(
                ValidEntry(EntryType.EXPENSE, 100, Currency.CNY, 100, 1_000_000, db.category("三餐").id, now, "", emptySet()),
            )
        }
        val s = launch(withLock = true)
        openMenuPage("备份与恢复", "从文件恢复")
        val request = startPicker(s, "从文件恢复")

        stayAwayAndReturn(s, request, file, resultFirst = false)
        assertNothingReachable()

        enterPin()
        assertAppears("恢复确认框", restoreDialog)
        assertEquals(11, runBlocking { db.entryDao().count() })
        rule.onNode(tappable("恢复")).performClick()
        assertAppears("已恢复", hasText("已恢复 10 笔账"))
        assertEquals(10, runBlocking { db.entryDao().count() })
    }

    @Test
    fun `reopening the backup page does not show the previous result`() {
        val s = launch(withLock = false)
        openMenuPage("备份与恢复", "备份到文件")
        val request = startPicker(s, "备份到文件")
        deliver(s, request, tmp.newFile("backup.json"))
        assertAppears("已备份到文件", hasText("已备份到文件"))

        s.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForNode(selectedTab("设置"))
        openMenuPage("备份与恢复", "备份到文件")
        assertEquals(0, count(hasText("已备份", substring = true)))
    }
}
