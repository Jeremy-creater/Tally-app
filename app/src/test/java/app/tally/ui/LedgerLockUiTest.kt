package app.tally.ui

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * 应用锁和多账本（M6-8.05、8.06、8.15）：全 App 一把锁，放在 meta.db；锁着时任何账本的东西都不画；
 * 切账本不开锁也不多锁；在哪本账本里开关锁都一样。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerLockUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)
    private var controller: ActivityController<MainActivity>? = null

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        h.tearDown()
    }

    private val lockTitle = hasText("输入密码")
    private val lockSwitch = hasText("启用应用锁") and isToggleable()

    private fun twoLedgers(): Long {
        val b = h.create("旅行")
        h.add(1, 3000)
        h.add(b, 1234)
        return b
    }

    @Test
    fun `M6-8_05 while locked nothing of any ledger is drawn, including the ledger name`() {
        val b = twoLedgers()
        runBlocking { h.hub.lockSettings.setPin("123456") }
        h.switchTo(b)
        h.launch()
        h.see("锁屏", lockTitle)
        for (text in listOf("旅行", "生活账本", "我的账本")) {
            assertEquals("锁着时不该画出“$text”", 0, h.count(hasText(text, substring = true)))
        }
        assertEquals(0, h.count(hasText("12.34", substring = true)))

        h.enterPin("123456")
        h.see("解锁后是旅行", ledgerButton("旅行"))
        h.see("旅行的账", summaryCell("支出", "12.34"))
    }

    @Test
    fun `M6-8_06 switching ledgers neither unlocks nor double-locks`() {
        twoLedgers()
        runBlocking { h.hub.lockSettings.setPin("123456") }
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(h.app, MainActivity::class.java)).setup()
        controller = c
        h.see("锁屏", lockTitle)
        h.enterPin("123456")
        h.see("生活账本", ledgerButton("生活账本"))

        val path = listOf("生活账本" to "旅行", "旅行" to "生活账本", "生活账本" to "旅行")
        for ((from, to) in path) {
            h.switchLedger(from, to)
            assertEquals("切到 $to 时不该锁", 0, h.count(lockTitle))
        }

        c.pause().stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        h.files.now += 61_000
        c.restart()
        c.resume()
        rule.waitForIdle()

        h.see("离开 61 秒后锁屏", lockTitle)
        assertEquals("只有一个锁屏", 1, h.count(lockTitle))
        h.enterPin("123456")
        h.see("一次密码就回到旅行", ledgerButton("旅行"))
        h.see("旅行的账", summaryCell("支出", "12.34"))
        assertEquals(0, h.count(lockTitle))
    }

    private fun lockRows(name: String) = h.files.lockRows(name).map { it.first }

    private fun openSettingsSwitch() {
        rule.openTab("设置")
        h.see("应用锁开关", lockSwitch)
        rule.onNode(lockSwitch).performScrollTo()
    }

    @Test
    fun `M6-8_15 the lock lives in meta whatever ledger is current`() {
        val b = twoLedgers()
        h.switchTo(b)
        h.launch()
        h.see("旅行首页", ledgerButton("旅行"))

        // 在旅行里打开应用锁
        openSettingsSwitch()
        rule.onNode(lockSwitch).performClick()
        h.see("设密码", hasText("设置 6 位密码"))
        h.enterPin("123456")
        h.see("再输一次", hasText("再输入一次"))
        h.enterPin("123456")
        h.see("回到设置", lockSwitch)
        h.until("锁写进 meta.db") { lockRows(META).containsAll(listOf("lock.enabled", "lock.pinHash")) }
        assertEquals("旅行的库里没有锁", emptyList<String>(), lockRows("ledger_$b.db"))
        assertEquals("生活账本的库里没有锁", emptyList<String>(), lockRows(TALLY))
        val metaLock = h.files.lockRows(META)

        // 切到生活账本，重开：要解锁
        rule.openTab("记账")
        h.switchLedger("旅行", "生活账本")
        h.restart()
        h.see("重开后锁屏", lockTitle)
        h.enterPin("123456")
        h.see("生活账本", ledgerButton("生活账本"))

        // 删掉旅行，锁不受影响
        runBlocking { h.hub.delete(b) }
        assertFalse(h.files.exists("ledger_$b.db"))
        assertEquals(metaLock, h.files.lockRows(META))
        h.restart()
        h.see("删账本后重开仍锁屏", lockTitle)
        h.enterPin("123456")
        h.see("生活账本", ledgerButton("生活账本"))

        // 在生活账本里关锁
        openSettingsSwitch()
        rule.onNode(lockSwitch).performClick()
        h.until("meta.db 里没有锁了") { lockRows(META).isEmpty() }
        assertEquals(emptyList<String>(), lockRows(TALLY))
        h.restart()
        h.see("直接到生活账本首页", ledgerButton("生活账本"))
        assertEquals(0, h.count(lockTitle))
        assertTrue(h.count(homeTab) > 0)
    }
}
