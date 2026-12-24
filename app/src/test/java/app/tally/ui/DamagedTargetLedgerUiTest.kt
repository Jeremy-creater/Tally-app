package app.tally.ui

import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ledger.LedgerHub
import app.tally.notify.PaymentNotificationListener
import app.tally.notify.WECHAT
import app.tally.notify.notification
import app.tally.notify.posted
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * “自动记账和小部件记到”的那本读不出来、当前账本是好的：自动记账页、通知监听、小部件都不能闪退，
 * 也不能动那个坏文件。真文件（乱码、页面坏、版本太新）、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class DamagedTargetLedgerUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() {
        h.container?.let { c -> runBlocking { c.notificationIntake.awaitIdle() } }
        h.tearDown()
    }

    private val switch = tappable("开启自动记账")
    private fun unreadable(name: String) = hasText("记到的账本「$name」读不出来")

    private fun garbled() = ByteArray(8192) { (it * 31 + 7).toByte() }

    private fun dropSideFiles(name: String) {
        for (suffix in listOf("-wal", "-shm", "-journal")) h.files.path(name + suffix).delete()
    }

    /** 建“旅行”并切过去或留在生活账本，目标设成 [target]，关掉后做 [damage]，再打开。返回坏文件的内容。 */
    private fun prepare(target: Long, current: Long, damage: (String) -> Unit): ByteArray {
        val name = LedgerHub.fileName(target)
        runBlocking { checkNotNull(h.hub.registry).setTarget(target) }
        h.switchTo(current)
        h.files.stop(checkNotNull(h.container))
        damage(name)
        val bytes = h.files.path(name).readBytes()
        h.start()
        return bytes
    }

    private val garble: (String) -> Unit = { name ->
        dropSideFiles(name)
        h.files.path(name).writeBytes(garbled())
    }

    private fun assertUntouched(target: Long, bytes: ByteArray) =
        assertArrayEquals("坏文件被改过", bytes, h.files.path(LedgerHub.fileName(target)).readBytes())

    private fun openAutoRecord() {
        h.launch()
        h.see("首页", homeTab)
        rule.openFromSettings("自动记账")
    }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test
    fun `the auto record page says the target ledger cannot be read and leaves the file alone`() {
        val travel = h.create("旅行")
        val bytes = prepare(target = travel, current = 1, damage = garble)

        openAutoRecord()

        h.see("说清楚是哪一本", unreadable("旅行"))
        h.see("文件没动、不会自动记", hasText("这个文件原样留在手机里", substring = true))
        assertEquals("读不出来就没有开关可点", 0, h.count(switch))
        assertUntouched(travel, bytes)

        back()
        h.see("回到设置页", selectedTab("设置"))
    }

    @Test
    fun `the same when the damaged target is the first ledger and another one is current`() {
        val travel = h.create("旅行")
        val bytes = prepare(target = 1, current = travel, damage = garble)

        openAutoRecord()

        h.see("说清楚是哪一本", unreadable("生活账本"))
        assertUntouched(1, bytes)
    }

    @Test
    fun `a target with a good header but damaged pages also shows the message`() {
        val travel = h.create("旅行")
        val bytes = prepare(target = travel, current = 1) { name ->
            val b = h.files.path(name).readBytes()
            for (i in 4096 until b.size) b[i] = 0xAB.toByte()
            dropSideFiles(name)
            h.files.path(name).writeBytes(b)
        }

        openAutoRecord()

        h.see("说清楚是哪一本", unreadable("旅行"))
        assertUntouched(travel, bytes)
    }

    @Test
    fun `a target made by a newer version shows the message`() {
        val travel = h.create("旅行")
        val bytes = prepare(target = travel, current = 1) { name ->
            h.files.raw(name) { it.version = 99 }
            // 真的新版 App 留下的文件是 WAL 模式；不这样的话，App 一打开就会改文件头里记的日志模式
            h.files.raw(name) { db -> db.rawQuery("PRAGMA journal_mode=WAL", null).use { it.moveToFirst() } }
        }

        openAutoRecord()

        h.see("说清楚是哪一本", unreadable("旅行"))
        // 先比字节：下面读版本号要用读写方式打开文件，会改文件头
        assertUntouched(travel, bytes)
        assertEquals(99, h.files.userVersion(LedgerHub.fileName(travel)))
    }

    @Test
    fun `a notification for a damaged target is dropped without crashing or touching any ledger`() {
        val travel = h.create("旅行")
        h.on(travel) { it.notifications.setEnabled(true) }
        h.on(1) { it.notifications.setEnabled(true) }
        val bytes = prepare(target = travel, current = 1, damage = garble)
        val component = ComponentName(h.app, PaymentNotificationListener::class.java).flattenToString()
        Settings.Secure.putString(h.app.contentResolver, "enabled_notification_listeners", component)
        h.launch()
        h.see("首页", homeTab)

        val service = Robolectric.buildService(PaymentNotificationListener::class.java).create().get()
        service.onNotificationPosted(posted(WECHAT, notification("微信支付", "已支付¥12.00", h.files.now)))
        runBlocking { checkNotNull(h.container).notificationIntake.awaitIdle() }
        rule.waitForIdle()

        assertEquals(0, h.files.count(TALLY, "pending_payment"))
        assertEquals(0, h.files.count(TALLY, "entry"))
        assertUntouched(travel, bytes)
        h.see("App 还在", homeTab)
    }

    @Test
    fun `the widget on a damaged target shows the damaged screen instead of crashing`() {
        val travel = h.create("旅行")
        val bytes = prepare(target = travel, current = 1, damage = garble)

        h.launch(Intent(h.app, MainActivity::class.java).setAction(MainActivity.ACTION_RECORD))

        h.see("说明页", hasText("这本账本读不出来"))
        h.see("是记到的那本", ledgerButton("旅行"))
        assertUntouched(travel, bytes)
    }

    @Test
    fun `changing the target away from the damaged ledger brings the page back`() {
        val travel = h.create("旅行")
        val bytes = prepare(target = travel, current = 1, damage = garble)
        openAutoRecord()
        h.see("读不出来", unreadable("旅行"))
        back()

        runBlocking { checkNotNull(h.hub.registry).setTarget(1) }
        h.tap("自动记账", hasText("自动记账") and androidx.compose.ui.test.hasClickAction())

        h.see("开关回来了", switch)
        h.see("记到哪本", hasText("记到：生活账本"))
        rule.onNode(switch).performScrollTo().performClick()
        h.until("开关写进生活账本") { h.files.setting(TALLY, "auto.enabled") == "true" }
        assertUntouched(travel, bytes)
    }
}
