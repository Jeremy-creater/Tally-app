package app.tally.ui

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import app.tally.ui.invest.INVEST_FLOW_TAG
import app.tally.ui.invest.INVEST_KEYPAD_TAG
import app.tally.ui.invest.INVEST_TRADE_ENTRY_TAG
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
 * 点 ＋ 得到的一定是空白的新表单：以前打开过的那一笔不能再冒出来，保存不能盖掉旧记录。
 * 切账本、进“管理账本”、锁屏再解锁之后都一样；旋转屏幕则保留正在填的内容。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class StaleFormTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)
    private var controller: ActivityController<MainActivity>? = null

    @Before
    fun setUp() {
        h.setUp()
        h.files.now = UiFixture.at(2026, 12, 11, 10, 0)
    }

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        h.tearDown()
    }

    private val flow = hasTestTag(INVEST_FLOW_TAG)
    private val entry = hasTestTag(INVEST_TRADE_ENTRY_TAG)
    private val lockTitle = hasText("输入密码")
    private val delete = tappable("删除")

    // ---------- 通用操作 ----------

    private fun back() {
        val c = controller
        if (c != null) {
            c.get().onBackPressedDispatcher.onBackPressed()
        } else {
            checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        }
        rule.waitForIdle()
    }

    /** 开着应用锁启动（要能离开再回来，所以自己管 Activity）。 */
    private fun launchLocked() {
        runBlocking { h.hub.lockSettings.setPin("123456") }
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(h.app, MainActivity::class.java)).setup()
        h.see("锁屏", lockTitle)
        h.enterPin("123456")
    }

    /** 离开 61 秒再回来，解锁。 */
    private fun lockAndUnlock() {
        val c = checkNotNull(controller)
        c.pause().stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        h.files.now += 61_000
        c.restart()
        c.resume()
        rule.waitForIdle()
        h.see("锁屏", lockTitle)
        h.enterPin("123456")
        rule.waitForIdle()
    }

    // ---------- 收支账本 ----------

    private fun entries(): List<String> = h.on(1) { it.db.rawRows("SELECT * FROM entry ORDER BY id") }

    private fun seedEntry(): Long = h.add(1, 3000, note = "旧账")

    private fun openOldEntryAndLeave() {
        h.tap("旧账那一行", hasText("旧账", substring = true) and hasClickAction())
        h.see("修改页", delete)
        back()
        h.see("回到首页", homeTab)
    }

    @Test
    fun `cashbook - after opening an old record and switching ledgers, plus opens a blank new record`() {
        h.create("旅行")
        seedEntry()
        val old = entries().single()
        h.launch()
        h.see("首页", homeTab)
        openOldEntryAndLeave()
        h.switchLedger("生活账本", "旅行")
        h.switchLedger("旅行", "生活账本")

        h.tap("加号", plusButton)
        h.see("记一笔页", tappable("保存"))
        assertEquals("新记的页面上不该有“删除”", 0, h.count(delete))
        h.see("金额是空的", hasText("¥0"))
        assertEquals("旧备注不该带过来", 0, h.count(hasText("旧账")))

        h.tap("5", tappable("5"))
        h.tap("保存", tappable("保存"))
        h.until("多了一笔") { entries().size == 2 }
        assertEquals("旧记录一点没变", old, entries().first())
    }

    @Test
    fun `cashbook - rotating the screen keeps what was typed`() {
        h.launch()
        h.see("首页", homeTab)
        h.tap("加号", plusButton)
        h.see("记一笔页", tappable("保存"))
        h.tap("7", tappable("7"))
        h.see("填了 7", hasText("¥7"))
        checkNotNull(h.scenario).recreate()
        rule.waitForIdle()
        h.see("旋转后还是 7", hasText("¥7"))
    }

    // ---------- 投资账本 ----------

    private fun key(label: String): SemanticsMatcher =
        hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag(INVEST_KEYPAD_TAG))

    private fun fieldRow(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and hasAnyAncestor(entry)

    private fun quantity(text: String): SemanticsMatcher = fieldRow("数量") and hasText(text)

    private fun trades(id: Long): List<String> = h.on(id) { it.db.rawRows("SELECT * FROM invest_trade ORDER BY id") }

    /** 建投资账本（一个组合、一个标的、一笔买入）并切过去。 */
    private fun investWithTrade(): Long {
        val id = h.create("投资", type = LedgerType.INVESTMENT)
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", InvestCurrency.CNY))
            val s = okId(l.invest.createSecurity(p, "沪深300ETF"))
            savedId(l.invest.saveTrade(TradeDraft(TradeType.BUY, s, "100", "4", "0", UiFixture.at(2026, 12, 1, 9, 30), "旧交易")))
        }
        h.switchTo(id)
        return id
    }

    private fun openOldTradeAndLeave() {
        h.tap("流水", bottomTab("流水"))
        h.tap("旧交易那一行", hasText("沪深300ETF", substring = true) and hasClickAction() and hasAnyAncestor(flow))
        h.see("改交易页", entry)
        h.see("改交易页有删除", delete)
        back()
        h.see("回到流水页", flow)
    }

    /** 点 ＋：必须是空白的新交易；填一笔保存后旧的那笔一点没变。 */
    private fun plusIsBlankAndSavingKeepsTheOldTrade(id: Long) {
        val old = trades(id).single()
        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
        h.see("保存键", tappable("保存"))
        h.see("读完了", hasText("沪深300ETF") and isSelectable() and hasAnyAncestor(entry))
        assertEquals("新记的页面上不该有“删除”", 0, h.count(delete))
        assertEquals("旧数量不该带过来", 0, h.count(quantity("100")))
        assertEquals("旧备注不该带过来", 0, h.count(hasText("旧交易")))

        h.tap("标的", hasText("沪深300ETF") and isSelectable() and hasAnyAncestor(entry))
        h.tap("键盘 7", key("7"))
        h.tap("成交价那一行", fieldRow("成交价"))
        h.tap("键盘 5", key("5"))
        h.tap("保存", tappable("保存"))
        h.until("多了一笔") { trades(id).size == 2 }
        assertEquals("旧交易一点没变", old, trades(id).first())
    }

    @Test
    fun `invest - after opening an old trade and switching ledgers, plus opens a blank new trade`() {
        val id = investWithTrade()
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        openOldTradeAndLeave()
        h.switchLedger("投资", "生活账本")
        h.switchLedger("生活账本", "投资")
        h.see("总览", INVEST_OVERVIEW)
        plusIsBlankAndSavingKeepsTheOldTrade(id)
    }

    @Test
    fun `invest - after opening an old trade and visiting manage ledgers, plus opens a blank new trade`() {
        val id = investWithTrade()
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        openOldTradeAndLeave()
        h.tap("账本名", ledgerButton("投资"))
        h.tap("管理账本", tappable("管理账本"))
        h.see("管理页", hasText("管理账本"))
        back()
        h.see("回到投资账本", ledgerButton("投资"))
        plusIsBlankAndSavingKeepsTheOldTrade(id)
    }

    @Test
    fun `invest - after opening an old trade and locking and unlocking, plus opens a blank new trade`() {
        val id = investWithTrade()
        launchLocked()
        h.see("总览", INVEST_OVERVIEW)
        openOldTradeAndLeave()
        lockAndUnlock()
        h.see("解锁后回到投资账本", plusButton)
        plusIsBlankAndSavingKeepsTheOldTrade(id)
    }

    @Test
    fun `invest - unlocking returns to the same page`() {
        investWithTrade()
        launchLocked()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("流水", bottomTab("流水"))
        h.see("流水页", flow)
        lockAndUnlock()
        h.see("解锁后还在流水页", flow)
        assertEquals(0, h.count(INVEST_OVERVIEW))
    }

    @Test
    fun `invest - unlocking returns to the open form with what was typed`() {
        val id = investWithTrade()
        launchLocked()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
        h.tap("标的", hasText("沪深300ETF") and isSelectable() and hasAnyAncestor(entry))
        h.tap("键盘 7", key("7"))
        h.see("填了 7", quantity("7"))
        lockAndUnlock()
        h.see("解锁后还在记一笔页", entry)
        h.see("填的还在", quantity("7"))
        assertEquals("什么都没存", 1, trades(id).size)
    }

    @Test
    fun `invest - rotating the screen keeps what was typed`() {
        investWithTrade()
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.tap("加号", plusButton)
        h.see("记一笔页", entry)
        h.tap("标的", hasText("沪深300ETF") and isSelectable() and hasAnyAncestor(entry))
        h.tap("键盘 7", key("7"))
        h.see("填了 7", quantity("7"))
        checkNotNull(h.scenario).recreate()
        rule.waitForIdle()
        h.see("旋转后还是 7", quantity("7"))
    }
}
