package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.ledger.LedgerType
import app.tally.data.BudgetRepository
import app.tally.data.category
import app.tally.data.invest.okId
import app.tally.data.meta.LedgerCreateResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * F21-6、F21-7：收支首页和投资总览上的备份提醒卡。真的 MainActivity 和账本中心，系统的选文件界面是假的。全部假数据。
 * 颜色只能看手机，这里只查文字、位置和点击。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class BackupReminderUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val h = LedgerUiHarness(rule)

    private val day = 24 * 3600_000L

    @Before
    fun setUp() {
        h.setUp()
        h.files.now = UiFixture.at(2026, 12, 21, 10, 0)
    }

    @After
    fun tearDown() = h.tearDown()

    // ---------- 数据 ----------

    /** 假装 [days] 天前备份过一次。 */
    private fun backedUpDaysAgo(days: Int) {
        val now = h.files.now
        h.files.now = now - days * day
        runBlocking { h.hub.markBackedUp() }
        h.files.now = now
    }

    private fun investWithPortfolio(): Long {
        val id = runBlocking { (h.hub.create(LedgerType.INVESTMENT, "投资", baseCurrency = CNY.code) as LedgerCreateResult.Created).id }
        h.on(id) { l -> okId(l.invest.createPortfolio("组合A", CNY, 100)) }
        h.switchTo(id)
        return id
    }

    private fun emptyInvest(): Long {
        val id = runBlocking { (h.hub.create(LedgerType.INVESTMENT, "投资", baseCurrency = CNY.code) as LedgerCreateResult.Created).id }
        h.switchTo(id)
        return id
    }

    // ---------- 界面 ----------

    /** 提醒卡：整张卡可点，标题和小字在一起。 */
    private fun reminder(title: String): SemanticsMatcher =
        hasText(title) and hasText("手机丢了或卸载，账会跟着没", substring = true) and hasText("点这里去备份", substring = true) and hasClickAction()

    private val anyReminder: SemanticsMatcher = hasText("点这里去备份", substring = true)

    private fun top(m: SemanticsMatcher): Float = rule.onNode(m).fetchSemanticsNode().positionInRoot.y

    /** 页面出现、稍等读库之后仍没有提醒卡。 */
    private fun noReminder(what: String) {
        rule.waitForIdle()
        assertFalse("不该有提醒卡：$what", h.appears(anyReminder, timeoutMs = 1_500))
    }

    private fun back() {
        checkNotNull(h.scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private val backupPage = tappable("从文件恢复")

    // ---------- 收支首页（F21-6） ----------

    // F21-5、F21-6：从没备份过（含刚从旧版升级上来）：首页出现“还没备份过”
    @Test
    fun `cashbook home shows the card when never backed up`() {
        h.launch()
        h.see("首页", homeTab)
        h.see("还没备份过", reminder("还没备份过"))
    }

    // F21-6：6 天前备份过，不提醒，也不占地方
    @Test
    fun `cashbook home shows nothing six days after a backup`() {
        backedUpDaysAgo(6)
        h.launch()
        h.see("首页", homeTab)
        h.see("汇总卡", hasText("结余"))
        noReminder("6 天前备份过")
    }

    // F21-6：满 7 天（含）提醒，标题写天数
    @Test
    fun `cashbook home says seven days on the seventh day`() {
        backedUpDaysAgo(7)
        h.launch()
        h.see("首页", homeTab)
        h.see("已 7 天没备份", reminder("已 7 天没备份"))
        assertEquals("天数提醒和“还没备份过”不能同时出现", 0, h.count(hasText("还没备份过")))
    }

    // F21-6：点整张卡进备份页
    @Test
    fun `tapping the card on cashbook home opens the backup page`() {
        h.launch()
        h.tap("提醒卡", reminder("还没备份过"))
        h.see("备份页", backupPage)
    }

    // F21-6：备份成功后返回首页，卡片消失
    @Test
    fun `after a backup the cashbook card is gone`() {
        h.launch()
        h.tap("提醒卡", reminder("还没备份过"))
        h.see("备份页", backupPage)
        h.pick("备份到文件", tmp.newFile("f21-6.json"))
        h.see("备份完成", hasText("已备份到文件"))

        // 从首页进的备份页，按一次返回就回首页（不是设置页）
        back()
        h.see("回到首页", homeTab)
        noReminder("刚备份完")
    }

    // F21-6：待确认卡在汇总卡上面，提醒卡在汇总卡下面、预算卡上面
    @Test
    fun `pending, summary, reminder and budget come in that order`() {
        val id = h.hub.current.value.id
        h.on(id) { l ->
            BudgetRepository(l.db).save(10_000, listOf("餐饮", "居住", "交通", "购物", "学习", "娱乐").associate<String, Long, Long?> { l.db.category(it).id to 10_000L })
            l.db.openHelper.writableDatabase.execSQL(
                "INSERT INTO pending_payment (identity, type, cents, merchant, occurredAt, createdAt, source) " +
                    "VALUES ('fake-r1', 'EXPENSE', 100, '假商户', ${h.files.now}, ${h.files.now}, 'WECHAT')",
            )
        }
        h.launch()
        val pending = hasText("待确认 1 笔")
        val summary = hasText("结余")
        val card = reminder("还没备份过")
        val budget = hasText("本月预算", substring = true)
        h.see("待确认卡", pending)
        h.see("提醒卡", card)
        h.see("预算卡", budget)
        val tops = listOf(top(pending), top(summary), top(card), top(budget))
        assertEquals("顺序应是待确认、汇总、提醒、预算：$tops", tops.sorted(), tops)
    }

    // ---------- 投资总览（F21-7） ----------

    // F21-7：从没备份过：总览出现提醒，在蓝色大卡下面、资产分布上面
    @Test
    fun `invest overview shows the card under the hero and above the distribution`() {
        investWithPortfolio()
        h.launch()
        val hero = hasText("总资产", substring = true)
        val card = reminder("还没备份过")
        val distribution = hasText("资产分布")
        h.see("大卡", hero)
        h.see("提醒卡", card)
        h.see("资产分布", distribution)
        val tops = listOf(top(hero), top(card), top(distribution))
        assertEquals("顺序应是大卡、提醒、资产分布：$tops", tops.sorted(), tops)
    }

    // F21-7：6 天前不提醒，7 天前提醒
    @Test
    fun `invest overview shows nothing at six days`() {
        backedUpDaysAgo(6)
        investWithPortfolio()
        h.launch()
        h.see("资产分布", hasText("资产分布"))
        noReminder("投资总览，6 天前备份过")
    }

    @Test
    fun `invest overview says seven days on the seventh day`() {
        backedUpDaysAgo(7)
        investWithPortfolio()
        h.launch()
        h.see("已 7 天没备份", reminder("已 7 天没备份"))
    }

    // F21-7：还没有组合时，放在“先建一个组合”那张卡下面
    @Test
    fun `empty invest overview shows the card under the new portfolio card`() {
        emptyInvest()
        h.launch()
        val create = tappable("先建一个组合")
        val card = reminder("还没备份过")
        h.see("先建一个组合", create)
        h.see("提醒卡", card)
        assertEquals(true, top(create) < top(card))
    }

    // F21-7：点卡进备份页；备份成功后回到总览，卡片消失
    @Test
    fun `tapping the invest card opens backup, and after a backup it is gone`() {
        investWithPortfolio()
        h.launch()
        h.tap("提醒卡", reminder("还没备份过"))
        h.see("备份页", backupPage)
        h.pick("备份到文件", tmp.newFile("f21-7.json"))
        h.see("备份完成", hasText("已备份到文件"))

        back()
        h.see("回到总览", hasText("资产分布"))
        noReminder("投资总览，刚备份完")
    }
}
