package app.tally.ui

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.ledger.LedgerType
import app.tally.ledger.LedgerFiles.Companion.TALLY
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * 桌面小部件“记一笔”（M6-8.07～8.09）：先切到“自动记账和小部件记到”的那本，再进记账页；开着锁先解锁；
 * 一本收支账本都没有时正常打开当前账本，不进记账页、不写任何文件。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerWidgetRoutingTest {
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

    private val save = tappable("保存")
    private val lockTitle = hasText("输入密码")
    private val b = "ledger_2.db"

    private fun recordIntent() = Intent(h.app, MainActivity::class.java).setAction(MainActivity.ACTION_RECORD)

    /** 生活账本（当前）和旅行（目标），都是收支账本。 */
    private fun targetIsB(pin: String? = null) {
        val id = h.create("旅行")
        assertEquals(2L, id)
        runBlocking { checkNotNull(h.hub.registry).setTarget(id) }
        if (pin != null) runBlocking { h.hub.lockSettings.setPin(pin) }
    }

    /** 在记账页输入 12、选餐饮、保存，等它落进旅行的库。 */
    private fun record12IntoB() {
        h.see("记账页", save)
        h.tap("1", tappable("1"))
        h.tap("2", tappable("2"))
        h.tap("餐饮", tappable("餐饮"))
        h.tap("保存", save)
        h.until("旅行的库里有一笔") { h.files.count(b, "entry") == 1 }
        assertEquals(listOf(1200L), h.files.cents(b))
        assertEquals("生活账本里不该有", 0, h.files.count(TALLY, "entry"))
    }

    @Test
    fun `M6-8_07 widget RECORD goes to the target ledger even when another is current`() {
        targetIsB()
        h.launch(recordIntent())
        h.see("记账页", save)
        assertEquals(0, h.count(homeTab))
        record12IntoB()
        h.see("回到首页", homeTab)
        h.see("当前账本换成了旅行", ledgerButton("旅行"))
    }

    @Test
    fun `M6-8_08 widget RECORD with the lock on shows the lock first, then the target's record screen`() {
        targetIsB(pin = "123456")
        h.launch(recordIntent())
        h.see("锁屏", lockTitle)
        assertEquals(0, h.count(save))
        assertEquals(0, h.count(homeTab))
        assertEquals(0, h.count(hasText("旅行")))

        h.enterPin("123456")
        record12IntoB()
    }

    @Test
    fun `M6-8_08 app already open, away 61 s, a RECORD intent locks first and then records into the target`() {
        targetIsB(pin = "123456")
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(h.app, MainActivity::class.java)).setup()
        controller = c
        h.see("锁屏", lockTitle)
        h.enterPin("123456")
        h.see("生活账本首页", ledgerButton("生活账本"))

        c.pause().stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        h.files.now += 61_000
        c.restart()
        c.newIntent(Intent(MainActivity.ACTION_RECORD))
        c.resume()
        rule.waitForIdle()

        h.see("锁屏", lockTitle)
        assertEquals(0, h.count(save))
        assertEquals(0, h.count(homeTab))
        h.enterPin("123456")
        record12IntoB()
    }

    /** 小部件进来时切账本是在后台做的，可能在输密码中途才完成：已经输的几位不能丢。 */
    @Test
    fun `M6-8_08 the digits already typed survive a ledger switch behind the lock screen`() {
        targetIsB(pin = "123456")
        h.launch()
        h.see("锁屏", lockTitle)

        h.enterPin("123")
        h.switchTo(2)
        rule.waitForIdle()
        h.enterPin("456")

        h.see("解锁后是旅行的首页", ledgerButton("旅行"))
    }

    @Test
    fun `M6-8_09 widget RECORD with no cashbook ledger opens the current ledger normally and writes nothing`() {
        val invest = h.create("投资", type = LedgerType.INVESTMENT)
        runBlocking { h.hub.delete(1) }
        assertEquals(invest, h.hub.current.value.id)
        val before = h.files.listing()
        val investBefore = h.files.dump("ledger_$invest.db")

        h.launch(recordIntent())
        h.see("投资账本总览", INVEST_OVERVIEW)
        // 给“偷偷进记账页”留出时间
        Thread.sleep(300)
        rule.waitForIdle()
        assertEquals(0, h.count(save))
        assertEquals(1, h.count(INVEST_OVERVIEW))
        assertEquals(before, h.files.listing())
        assertEquals(investBefore, h.files.dump("ledger_$invest.db"))
    }
}
