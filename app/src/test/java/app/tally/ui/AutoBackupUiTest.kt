package app.tally.ui

import android.os.Looper
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AutoBackupRules
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.TempDirAutoBackupFolder
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * F21-10：打开 App、回到前台时自动备份（今天备过就不再写），锁屏挡着也照做；备份成功后首页和投资总览的提醒卡消失。
 * 真的 MainActivity 和账本中心，整个进程的前后台（ProcessLifecycleOwner）照 AppLockTest 的做法驱动；
 * 文件夹用临时目录代替。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class AutoBackupUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)
    private lateinit var dir: File
    private lateinit var folder: TempDirAutoBackupFolder
    private val day = 24 * 3600_000L

    @Before
    fun setUp() {
        h.setUp()
        h.files.now = UiFixture.at(2026, 12, 21, 10, 0)
        dir = Files.createTempDirectory("tally-auto-ui").toFile()
        folder = TempDirAutoBackupFolder(dir)
        checkNotNull(h.container).autoBackupFolder = { _, _ -> folder }
        runBlocking { h.hub.setAutoFolder(URI) }
    }

    @After
    fun tearDown() {
        folder.duringWrite = null
        h.tearDown()
        dir.deleteRecursively()
    }

    private fun name(d: Int) = AutoBackupRules.fileName(LocalDate.of(2026, 12, d))

    private fun autoLastAt(): Long? = runBlocking { h.hub.autoBackupSettings().lastAt }

    /** 切到后台（整个进程 ON_STOP）再回到前台（ON_START）。 */
    private fun leaveAndReturn() {
        val s = checkNotNull(h.scenario)
        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        s.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    /** 等一会儿 [condition] 会不会成立（用来确认“没有多写”）。 */
    private fun happens(timeoutMs: Long, condition: () -> Boolean): Boolean = try {
        rule.waitUntil(timeoutMs) { rule.waitForIdle(); condition() }
        true
    } catch (e: ComposeTimeoutException) {
        false
    }

    private fun backedUpDaysAgo(days: Int) {
        val now = h.files.now
        h.files.now = now - days * day
        runBlocking { h.hub.markBackedUp() }
        h.files.now = now
    }

    // 7.U1：打开就写今天的；同一天切后台再回来不写第二次；第二天回到前台写新的一份
    @Test
    fun `launch writes today, same-day return does not, next-day return does`() {
        h.launch()
        h.until("打开后写出今天的自动备份") { folder.names() == listOf(name(21)) }
        val written = folder.file(name(21))
        val modified = written.lastModified()
        val bytes = written.readBytes().toList()
        val lastAt = autoLastAt()
        assertEquals(h.files.now, lastAt)

        leaveAndReturn()
        assertFalse("同一天回到前台不该再写", happens(1_500) { folder.writeLog.size > 1 })
        assertEquals(listOf(name(21)), folder.names())
        assertEquals(modified, written.lastModified())
        assertEquals(bytes, written.readBytes().toList())
        assertEquals(lastAt, autoLastAt())

        h.files.now += day
        leaveAndReturn()
        h.until("第二天回到前台写出新的一份") { folder.names() == listOf(name(21), name(22)) }
        assertEquals(h.files.now, autoLastAt())
    }

    // 7.U2：开着应用锁，锁屏挡着时也照样备份
    @Test
    fun `runs behind the lock screen`() {
        runBlocking { h.hub.lockSettings.setPin("123456") }
        h.launch()
        h.see("锁屏", hasText("输入密码"))
        h.until("锁着也写出今天的自动备份") { folder.names() == listOf(name(21)) }
        assertEquals(1, h.count(hasText("输入密码")))
    }

    // 7.U3（收支首页）：8 天没备份，自动备份写成后提醒卡消失
    @Test
    fun `the cashbook home reminder goes away after the auto backup`() {
        backedUpDaysAgo(8)
        val gate = CountDownLatch(1)
        folder.duringWrite = { gate.await(10, TimeUnit.SECONDS) }
        h.launch()
        h.see("首页", homeTab)
        h.see("提醒卡", hasText("已 8 天没备份"))
        gate.countDown()
        h.until("自动备份写成") { folder.names() == listOf(name(21)) }
        h.until("提醒卡消失") { h.count(hasText("已 8 天没备份")) == 0 }
        rule.onNode(hasText("已 8 天没备份")).assertDoesNotExist()
    }

    // 7.U3（投资总览）：同上
    @Test
    fun `the invest overview reminder goes away after the auto backup`() {
        val id = runBlocking { (h.hub.create(LedgerType.INVESTMENT, "投资", baseCurrency = CNY.code) as LedgerCreateResult.Created).id }
        h.on(id) { l -> okId(l.invest.createPortfolio("组合A", CNY, 100)) }
        h.switchTo(id)
        backedUpDaysAgo(8)
        val gate = CountDownLatch(1)
        folder.duringWrite = { gate.await(10, TimeUnit.SECONDS) }
        h.launch()
        h.see("资产分布", hasText("资产分布"))
        h.see("提醒卡", hasText("已 8 天没备份"))
        gate.countDown()
        h.until("自动备份写成") { folder.names() == listOf(name(21)) }
        h.until("提醒卡消失") { h.count(hasText("已 8 天没备份")) == 0 }
        rule.onNode(hasText("已 8 天没备份")).assertDoesNotExist()
    }

    private companion object {
        const val URI = "content://com.example.docs/tree/primary%3AUi"
    }
}
