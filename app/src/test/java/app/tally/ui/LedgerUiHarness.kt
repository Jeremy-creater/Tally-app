package app.tally.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.tally.MainActivity
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.ledger.LedgerColor
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.data.category
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerContainer
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerHub
import app.tally.ui.invest.INVEST_OVERVIEW_TAG
import app.tally.ui.ledger.LEDGER_BUTTON_TAG
import app.tally.ui.ledger.LEDGER_PANEL_TAG
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf

/** 首页左上角的账本名按钮，写着 [name]。 */
fun ledgerButton(name: String): SemanticsMatcher = hasTestTag(LEDGER_BUTTON_TAG) and hasText(name) and hasClickAction()

/** “我的账本”面板里的一行账本。 */
fun panelRow(name: String): SemanticsMatcher = hasText(name) and isSelectable() and hasAnyAncestor(hasTestTag(LEDGER_PANEL_TAG))

/** 投资账本的总览页（M7 起取代占位页；总览的文字随数据变，按标记找）。 */
val INVEST_OVERVIEW: SemanticsMatcher = hasTestTag(INVEST_OVERVIEW_TAG)

/**
 * 多账本界面测试共用（全部假数据）：真文件上的正式接线（meta.db + 每本账本一个库），真的 MainActivity。
 * 每个测试前后删掉全部库文件。
 */
class LedgerUiHarness(private val rule: ComposeTestRule) {
    val app: Application = ApplicationProvider.getApplicationContext()
    val files = LedgerFiles(app)
    var container: AppContainer? = null
        private set
    var scenario: ActivityScenario<MainActivity>? = null
        private set
    val hub: LedgerHub get() = checkNotNull(container).hub

    /** Robolectric 不跑 androidx.startup，替它把界面的开始/停止转发给 ProcessLifecycleOwner（同 AppLockTest）。 */
    fun setUp() {
        val registry = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            override fun onActivityResumed(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            override fun onActivityPaused(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            override fun onActivityStopped(a: Activity) = registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        files.cleanUp()
        start()
    }

    fun tearDown() {
        scenario?.close()
        scenario = null
        files.cleanUp()
    }

    /** 像正式运行一样打开 hub（测试用时钟、哈希），装成全局容器。 */
    fun start(): AppContainer = files.start().also { container = it }

    fun launch(intent: Intent = Intent(app, MainActivity::class.java)): ActivityScenario<MainActivity> =
        ActivityScenario.launch<MainActivity>(intent).also { scenario = it }

    /** 像进程结束再打开：关界面、关库，重新打开 hub 和界面。 */
    fun restart(): ActivityScenario<MainActivity> {
        scenario?.close()
        scenario = null
        files.stop(checkNotNull(container))
        start()
        return launch()
    }

    fun create(name: String, type: LedgerType = LedgerType.CASHBOOK, color: LedgerColor = LedgerPalette.colors[0]): Long =
        runBlocking { (hub.create(type, name, colorKey = color.key) as LedgerCreateResult.Created).id }

    fun <T> on(id: Long, block: suspend (LedgerContainer) -> T): T = runBlocking { checkNotNull(hub.withLedger(id, block)) }

    fun switchTo(id: Long) = runBlocking { hub.switchTo(id) }

    /** 往账本 [id] 记一笔人民币账。 */
    fun add(
        id: Long,
        cents: Long,
        note: String = "",
        category: String = "三餐",
        at: Long = UiFixture.at(2026, 12, 5, 12, 0),
        tags: Set<String> = emptySet(),
        type: EntryType = EntryType.EXPENSE,
    ): Long = on(id) { l ->
        l.entries.add(ValidEntry(type, cents, Currency.CNY, cents, 1_000_000, l.db.category(category).id, at, note, tags))
    }

    fun count(m: SemanticsMatcher): Int = rule.onAllNodes(m).fetchSemanticsNodes().size

    fun appears(m: SemanticsMatcher, timeoutMs: Long = 5_000): Boolean = try {
        rule.waitUntil(timeoutMs) { count(m) > 0 }
        true
    } catch (e: ComposeTimeoutException) {
        false
    }

    fun see(what: String, m: SemanticsMatcher) = assertTrue("没有出现：$what", appears(m))

    /**
     * 等到 [condition] 成立。每次查之前先让主线程跑到空闲：只查库文件或标志的条件自己不会推进主线程，
     * 后台做完要回主线程接着做的事（比如 ViewModel 查完库再保存）就永远停在那儿。
     */
    fun until(what: String, condition: () -> Boolean) {
        val ok = try {
            rule.waitUntil(5_000) { rule.waitForIdle(); condition() }
            true
        } catch (e: ComposeTimeoutException) {
            false
        }
        assertTrue("等不到：$what", ok)
    }

    fun tap(what: String, m: SemanticsMatcher) {
        see(what, m)
        rule.onNode(m).performClick()
        rule.waitForIdle()
    }

    fun enterPin(pin: String) {
        for (ch in pin) rule.onNode(tappable(ch.toString())).performClick()
    }

    /** 点左上角的账本名 [from]，在“我的账本”里点 [to]，等到左上角变成 [to]。 */
    fun switchLedger(from: String, to: String) {
        tap("账本名按钮 $from", ledgerButton(from))
        see("我的账本面板", hasText("我的账本"))
        tap("面板里的 $to", panelRow(to))
        see("切到 $to", ledgerButton(to))
    }

    /** 按系统返回键，直到回到收支账本首页。 */
    fun goHome() {
        repeat(4) {
            if (count(homeTab) > 0) return
            checkNotNull(scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitForIdle()
        }
        see("首页", homeTab)
    }

    /** 点 [button] 打开系统文件界面，用 [file] 作为选中的结果交回。 */
    fun pick(button: String, file: File) {
        tap(button, tappable(button))
        var request: Intent? = null
        checkNotNull(scenario).onActivity { request = shadowOf(it).nextStartedActivityForResult?.intent }
        assertNotNull("没有打开系统文件界面", request)
        checkNotNull(scenario).onActivity {
            shadowOf(it).receiveResult(request!!, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        }
        rule.waitForIdle()
    }
}
