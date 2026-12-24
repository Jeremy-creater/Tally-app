package app.tally.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ActivityScenario
import app.tally.MainActivity
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.savedId
import app.tally.ledger.LedgerFiles
import app.tally.security.LedgerPinOutcome
import app.tally.ui.invest.INVEST_SETTINGS_TAG
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf

/**
 * 投资账本密码（F22）界面测试共用。全部假数据：投资账本“我的投资”里有组合“示例ETF组合”、标的“示例ETF”，
 * 买了 100 份、现价 12.3456，市值 ¥1,234.56。应用锁密码 123456，“我的投资”的账本密码 246810。
 *
 * 进程的前后台用 ProcessLifecycleOwner 自己的初始化接上（同 LedgerLockLifecycleTest），不用别的测试的“转发”办法：
 * 转发会把转屏重建也当成一次离开，而账本密码离开就上锁，那样测不出“重建不上锁”。
 */
class LedgerPinUi(private val rule: ComposeTestRule) {
    val h = LedgerUiHarness(rule)
    var a = 0L
        private set

    val lockPage: SemanticsMatcher = hasText("输入这本账本的密码")
    val forgot: SemanticsMatcher = tappable("忘了密码")
    val switchOther: SemanticsMatcher = tappable("切到别的账本")
    val appLock: SemanticsMatcher = hasText("输入密码")
    val holding: SemanticsMatcher = hasText("示例ETF", substring = true)
    val amount: SemanticsMatcher = hasText("1,234.56", substring = true)
    val anyReview: SemanticsMatcher = hasText("认出", substring = true)

    /** 锁着时界面上一样都不能有的东西。 */
    private val ledgerData: List<Pair<String, SemanticsMatcher>> = listOf(
        "标的名" to holding,
        "金额" to amount,
        "总览" to INVEST_OVERVIEW,
        "投资设置页" to hasTestTag(INVEST_SETTINGS_TAG),
        "识别核对页" to anyReview,
        "备份提醒卡" to hasText("点这里去备份", substring = true),
    )

    /** [startOnA] 为假时停在“生活账本”。 */
    fun setUp(startOnA: Boolean = true) {
        h.files.cleanUp()
        realProcessLifecycle()
        h.start()
        a = seedInvest("我的投资", "246810")
        if (startOnA) h.switchTo(a)
    }

    fun tearDown() {
        h.tearDown()
        idle()
    }

    /** 建一本投资账本、记上假数据、开账本密码 [pin]；返回 id。第一次调用时也设好应用锁密码。 */
    fun seedInvest(name: String, pin: String, withData: Boolean = true): Long = runBlocking {
        val hub = h.hub
        if (!hub.lockSettings.isEnabled()) hub.lockSettings.setPin("123456")
        val id = h.create(name, type = LedgerType.INVESTMENT)
        if (withData) {
            h.on(id) { l ->
                val p = okId(l.invest.createPortfolio("示例ETF组合", InvestCurrency.CNY))
                val s = okId(l.invest.createSecurity(p, "示例ETF", "159000"))
                savedId(l.invest.saveTrade(TradeDraft(TradeType.BUY, s, "100", "12.3456", "0", UiFixture.at(2026, 12, 1, 10, 0))))
                priceId(l.invest.enterPrice(s, 1_234_560_000))
            }
        }
        hub.ledgerLock.load()
        assertEquals(LedgerPinOutcome.Done, hub.ledgerLock.enable(id, pin, pin))
        id
    }

    /**
     * 只建一本没开账本密码的投资账本“我的投资”（没有账目）并停在它上面；[appLock] 为真时设好应用锁密码 123456。
     * 给“在设置里开账本密码”的测试用。
     */
    fun setUpWithoutPin(appLock: Boolean) {
        h.files.cleanUp()
        realProcessLifecycle()
        h.start()
        runBlocking {
            if (appLock) h.hub.lockSettings.setPin("123456")
            h.hub.ledgerLock.load()
        }
        a = h.create("我的投资", type = LedgerType.INVESTMENT)
        h.switchTo(a)
    }

    private fun realProcessLifecycle() {
        val plo = ProcessLifecycleOwner.get()
        fun set(name: String, value: Any) = plo.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(plo, value)
        set("startedCounter", 0); set("resumedCounter", 0); set("pauseSent", true); set("stopSent", true)
        ProcessLifecycleOwner::class.java.getMethod("init\$lifecycle_process", Context::class.java).invoke(null, h.app)
    }

    /** 让主线程把 2 秒内到期的事都做完（ProcessLifecycleOwner 的 ON_STOP 晚 700 毫秒发）。 */
    fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        rule.waitForIdle()
    }

    fun scenario(): ActivityScenario<MainActivity> = checkNotNull(h.scenario)

    /** 打开 App 并输应用锁密码（应用锁每次全新打开都锁）。 */
    fun launchPastAppLock(intent: Intent? = null) {
        if (intent == null) h.launch() else h.launch(intent)
        idle()
        passAppLock()
    }

    fun passAppLock() {
        h.see("应用锁", appLock)
        h.enterPin("123456")
        rule.waitForIdle()
    }

    /** 在锁页上输对“我的投资”的密码，看到总览和数据。 */
    fun unlockA() {
        h.see("账本锁页", lockPage)
        h.enterPin("246810")
        seeOverviewWithData()
    }

    fun seeOverviewWithData() {
        h.see("总览", INVEST_OVERVIEW)
        h.see("标的数据", holding)
        h.see("金额", amount)
        assertEquals(0, h.count(lockPage))
    }

    /** 离开 App（最后一个界面停下，进程 ON_STOP）。 */
    fun leave() {
        scenario().moveToState(Lifecycle.State.CREATED)
        idle()
    }

    /** 回到 App（进程 ON_START）。 */
    fun back() {
        scenario().moveToState(Lifecycle.State.RESUMED)
        idle()
    }

    /** 在给定时间里会不会出现任何一样账本数据；不会出现返回 null，否则返回出现的那一样。 */
    private fun leakedWithin(timeoutMs: Long): String? {
        var leaked: String? = null
        try {
            rule.waitUntil(timeoutMs) {
                leaked = ledgerData.firstOrNull { (_, m) -> h.count(m) > 0 }?.first
                leaked != null
            }
        } catch (e: ComposeTimeoutException) {
            return null
        }
        return leaked
    }

    /** 账本锁着：锁页在，账本里的东西一样都不在（等一会儿也不会冒出来）。 */
    fun assertLockedNoData(where: String) {
        h.see("$where：账本锁页", forgot)
        val leaked = leakedWithin(1_500)
        assertEquals("$where：锁着时露出了账本数据", null, leaked)
        assertTrue("$where：锁页不见了", h.count(forgot) > 0)
    }

    /** 账本数据一样都不在（不要求锁页在：比如还在读设置时什么都不画）。 */
    fun assertNoData(where: String) {
        assertEquals("$where：露出了账本数据", null, leakedWithin(1_500))
    }

    fun deliverOk(request: Intent, data: Intent?) {
        scenario().onActivity { shadowOf(it).receiveResult(request, Activity.RESULT_OK, data) }
        rule.waitForIdle()
    }

    fun deliverCanceled(request: Intent) {
        scenario().onActivity { shadowOf(it).receiveResult(request, Activity.RESULT_CANCELED, null) }
        rule.waitForIdle()
    }

    /** 点 [m] 打开系统界面，返回它要求结果的那个 Intent。 */
    fun startFor(what: String, m: SemanticsMatcher): Intent {
        h.tap(what, m)
        var request: Intent? = null
        scenario().onActivity { request = shadowOf(it).nextStartedActivityForResult?.intent }
        assertNotNull("没有打开系统界面：$what", request)
        return request!!
    }

    fun metaLockRows(): List<Pair<String, String>> = h.files.lockRows(LedgerFiles.META)

    fun ledgerLockRow(id: Long, key: String): String? = h.files.setting(LedgerFiles.META, "ledgerLock.$id.$key")

    fun assertNotShown(what: String, m: SemanticsMatcher) = assertFalse("不该出现：$what", h.count(m) > 0)
}
