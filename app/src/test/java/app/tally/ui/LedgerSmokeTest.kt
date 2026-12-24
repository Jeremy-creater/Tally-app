package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ledger.LedgerHub
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 多账本冒烟（M6-11.01）：全新安装、真文件、正式启动路径（不预先装容器，由 MainActivity 自己
 * 第一次打开账本中心），只把时钟、时区、密码哈希换成测试用的。设了密码 → 解锁 → 建投资账本看到占位页 →
 * 建旅行（收支）记 12.00 → 进程重开 → 解锁 → 还是旅行、12.00 还在、面板顺序对 →
 * 在管理页删旅行（它是最后一本 → 回到前一本投资）→ 锁还在、ledger_3.db 没了。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerSmokeTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)
    private val defaultOpen = AppContainer.openHub
    private var scenario: ActivityScenario<MainActivity>? = null
    private val pin = "123456"
    private val lockTitle = hasText("输入密码")
    private val nameField = hasSetTextAction()

    @Before
    fun setUp() {
        h.setUp()
        // 全新安装：先设好密码（只写 meta.db），再像进程结束一样全部关掉，不留任何装好的容器
        runBlocking { h.hub.lockSettings.setPin(pin) }
        h.files.stop(checkNotNull(h.container))
        AppContainer.openHub = {
            LedgerHub.open(
                it,
                clock = { h.files.now },
                zone = UiFixture.zone,
                pinHasher = h.files.hasher,
                alarmZone = { UiFixture.zone },
                bootClock = { h.files.boot },
            )
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        AppContainer.openHub = defaultOpen
        h.tearDown()
    }

    /** 冷启动：MainActivity 自己调 AppContainer.get 打开账本中心；测试记下它，结束时关掉。 */
    private fun coldLaunch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        h.files.track(AppContainer.get(h.app))
    }

    /** 进程结束再打开：关界面、关库、清掉全局容器，再冷启动。 */
    private fun restartProcess() {
        scenario?.close()
        scenario = null
        h.files.stop(AppContainer.get(h.app))
        coldLaunch()
    }

    private fun unlock() {
        h.see("锁屏", lockTitle)
        h.enterPin(pin)
        h.until("解锁了") { h.count(lockTitle) == 0 }
    }

    private fun scrollTap(what: String, m: SemanticsMatcher) {
        h.see(what, m)
        rule.onNode(m).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun top(m: SemanticsMatcher) = rule.onNode(m).fetchSemanticsNode().boundsInRoot.top

    private fun newLedger(from: String, typeLabel: String, name: String) {
        h.tap("账本名 $from", ledgerButton(from))
        h.tap("新建账本", tappable("新建账本"))
        h.see("新建账本页", hasText("账本类型"))
        scrollTap(typeLabel, hasText(typeLabel) and isSelectable())
        h.see("名字输入框", nameField)
        rule.onNode(nameField).performTextReplacement(name)
        rule.waitForIdle()
        h.tap("创建", tappable("创建"))
        h.see("切到 $name", ledgerButton(name))
    }

    private fun inDialog(m: SemanticsMatcher) = m and hasAnyAncestor(isDialog())

    @Test
    fun `M6-11_01 create, switch, record, restart and delete end to end on real files`() {
        val lockBefore = h.files.lockRows(META)
        assertTrue("先设好了密码", lockBefore.isNotEmpty())

        coldLaunch()
        unlock()
        h.see("首页", homeTab)
        h.see("生活账本", ledgerButton("生活账本"))

        // 建投资账本：看到总览
        newLedger("生活账本", "投资账本", "投资")
        h.see("投资总览", INVEST_OVERVIEW)

        // 建旅行（收支账本），记一笔 12.00
        newLedger("投资", "收支账本", "旅行")
        h.see("旅行首页", homeTab)
        h.tap("记一笔", plusButton)
        h.see("餐饮", tappable("餐饮"))
        for (k in listOf("1", "2")) rule.onNode(tappable(k)).performClick()
        rule.onNode(tappable("餐饮")).performClick()
        h.tap("保存", tappable("保存"))
        h.see("回到旅行首页，支出 12.00", summaryCell("支出", "12.00"))
        assertEquals(listOf("生活账本", "投资", "旅行"), h.files.ledgerNames())
        assertEquals(listOf(1L, 2L, 3L), h.files.ledgerIds())
        assertEquals("这笔记在旅行自己的库里", listOf(1200L), h.files.cents("ledger_3.db"))
        assertEquals("生活账本没记", emptyList<Long>(), h.files.cents(TALLY))

        // 进程重开：要先解锁，回到旅行，12.00 还在
        restartProcess()
        assertEquals("锁着时不显示首页", 0, h.count(homeTab))
        unlock()
        h.see("重开后还是旅行", ledgerButton("旅行"))
        h.see("旅行的支出 12.00", summaryCell("支出", "12.00"))
        assertEquals("3", h.files.setting(META, "ledger.lastId"))

        // 面板顺序：生活账本、投资、旅行；旅行是当前
        h.tap("账本名 旅行", ledgerButton("旅行"))
        h.see("面板", hasText("我的账本"))
        for (n in listOf("生活账本", "投资", "旅行")) h.see("面板里的 $n", panelRow(n))
        assertTrue("生活账本在投资上面", top(panelRow("生活账本")) < top(panelRow("投资")))
        assertTrue("投资在旅行上面", top(panelRow("投资")) < top(panelRow("旅行")))
        assertEquals(1, h.count(panelRow("旅行") and isSelected()))

        // 在管理页删旅行（确认两次）：它是最后一本，回到前一本投资
        h.tap("管理账本", tappable("管理账本"))
        scrollTap("删除 旅行", hasContentDescription("删除 旅行"))
        h.see("第一个确认框", inDialog(hasText("删除“旅行”？")))
        h.tap("继续", inDialog(tappable("继续")))
        h.see("第二个确认框", inDialog(hasText("再确认一次")))
        h.tap("确定删除", inDialog(tappable("确定删除")))
        h.see("切到投资", ledgerButton("投资"))
        h.see("投资总览", INVEST_OVERVIEW)
        h.until("ledger_3.db 删掉了") { !h.files.exists("ledger_3.db") }
        assertEquals(listOf("生活账本", "投资"), h.files.ledgerNames())
        assertEquals("2", h.files.setting(META, "ledger.lastId"))
        assertTrue("生活账本的库还在", h.files.exists(TALLY))
        assertTrue("投资的库还在", h.files.exists("ledger_2.db"))
        assertFalse(h.files.listing().any { it.startsWith("ledger_3.db") })

        // 锁还开着：锁设置没变，再重开仍要密码，解锁后是投资
        assertEquals("应用锁一点没变", lockBefore, h.files.lockRows(META))
        restartProcess()
        h.see("重开仍要密码", lockTitle)
        unlock()
        h.see("重开后是投资", ledgerButton("投资"))
        h.see("投资总览", INVEST_OVERVIEW)
    }
}
