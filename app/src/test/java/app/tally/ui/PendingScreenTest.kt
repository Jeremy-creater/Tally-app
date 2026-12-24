package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.data.IncomingNotification
import app.tally.data.IngestResult
import app.tally.data.category
import app.tally.data.cnyEntry
import app.tally.data.inMemoryDb
import app.tally.notify.ALIPAY
import app.tally.notify.WECHAT
import app.tally.notify.notification
import app.tally.notify.posted
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** M37-*：首页的待确认笔数，和确认/忽略的页面。全部假数据；“现在”是 2026-12-08 10:00（上海时间）。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class PendingScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private val container = UiFixture.container(db)
    private val t = UiFixture.at(2026, 12, 8, 9, 30)

    @Before
    fun switchOn() = runBlocking { container.notifications.setEnabled(true) }

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    // --- 数据 ---

    private fun ingest(pkg: String, title: String, text: String, at: Long): IngestResult = runBlocking {
        container.notifications.ingest(IncomingNotification(pkg, title, text, whenMillis = at, postTime = at))
    }

    private fun paidTo(merchant: String, yuan: String, at: Long = t) = ingest(WECHAT, "微信支付", "向${merchant}付款¥$yuan", at)
    private fun paid(yuan: String, at: Long = t) = ingest(WECHAT, "微信支付", "已支付¥$yuan", at)
    private fun received(yuan: String, at: Long = t) = ingest(WECHAT, "微信支付", "微信支付收款${yuan}元", at)

    private fun id(name: String) = runBlocking { db.category(name).id }
    private fun entries() = runBlocking { db.entryDao().getAll() }
    private fun rows() = runBlocking { db.notificationDao().pending() }
    private fun idOfCents(cents: Long) = rows().single { it.cents == cents }.id

    private fun rule(merchant: String, category: String, trusted: Boolean) {
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO merchant_rule VALUES ('$merchant', 'EXPENSE', ${id(category)}, ${if (trusted) 1 else 0})",
        )
    }

    private fun manual(cents: Long, at: Long) = runBlocking { db.entryDao().insert(cnyEntry(id("三餐"), cents).copy(occurredAt = at)) }

    // --- 界面 ---

    private fun count(m: SemanticsMatcher) = rule.onAllNodes(m).fetchSemanticsNodes().size

    private fun until(what: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(5_000, condition)
        } catch (e: Throwable) {
            fail("等不到：$what")
        }
    }

    private fun see(m: SemanticsMatcher) = until("出现 ${m.description}") { count(m) > 0 }
    private fun gone(m: SemanticsMatcher) = until("消失 ${m.description}") { count(m) == 0 }

    private fun home() {
        rule.setContent { TallyApp(container) }
        see(homeTab)
    }

    private fun badge(n: Int) = hasText("待确认 $n 笔")
    private val anyBadge = hasText("待确认 ", substring = true)

    private fun homeShows(n: Int) {
        see(badge(n))
        assertEquals(n, rows().size)
    }

    private fun openPending() {
        see(anyBadge)
        rule.onNode(anyBadge).performClick()
        see(hasText("待确认"))
    }

    private fun back() {
        rule.onNodeWithContentDescription("返回").performClick()
        see(homeTab)
    }

    private fun card(id: Long) = hasTestTag("pending-$id")
    private fun inCard(id: Long, m: SemanticsMatcher) = m and hasAnyAncestor(card(id))

    private fun tap(id: Long, text: String) {
        val m = inCard(id, tappable(text))
        see(m)
        rule.onNode(m).performScrollTo().performClick()
    }

    private fun field(id: Long, label: String) = inCard(id, hasSetTextAction() and hasText(label))
    private fun type(id: Long, label: String, text: String) {
        see(field(id, label))
        rule.onNode(field(id, label)).performScrollTo().performTextReplacement(text)
    }

    private fun categoryButton(id: Long, name: String) = inCard(id, tappable("分类：$name"))

    private fun trustBox(id: Long) = inCard(id, tappable("信任此商户，以后直接入账"))

    private val hint = hasText("可能已经记过", substring = true)

    private fun pauseAndResume() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    // M37-01
    @Test
    fun `the home count equals the pending rows in every month and is hidden at zero`() {
        home()
        see(summaryCell("支出", "0.00"))
        rule.waitForIdle()
        assertEquals(0, count(anyBadge))

        // 首页开着时通知进来
        container.notificationIntake.receive(
            listOf(posted(WECHAT, notification("微信支付", "已支付¥1.00", UiFixture.at(2026, 10, 3, 8, 0)))),
        )
        see(badge(1))
        paid("2.00")
        container.notificationIntake.receive(listOf(posted(WECHAT, notification("微信支付", "已支付¥3.00", t))))
        homeShows(3)

        rule.onNodeWithContentDescription("上一月").performClick()
        see(hasText("2026年11月"))
        rule.waitForIdle()
        homeShows(3)
        rule.onNodeWithContentDescription("下一月").performClick()

        openPending()
        tap(idOfCents(300), "忽略")
        until("忽略后剩 2 笔") { rows().size == 2 }
        back()
        homeShows(2)

        openPending()
        tap(idOfCents(200), "确认记账")
        until("确认后剩 1 笔") { rows().size == 1 }
        back()
        homeShows(1)

        container.notificationIntake.receive(
            listOf(posted(ALIPAY, notification("支付宝", "你向虚构超市付款4.00元", t))),
        )
        homeShows(2)

        openPending()
        tap(idOfCents(400), "忽略")
        until("剩 1 笔") { rows().size == 1 }
        tap(idOfCents(100), "忽略")
        until("没有了") { rows().isEmpty() }
        see(hasText("没有待确认的记录"))
        back()
        see(summaryCell("支出", "2.00"))
        gone(anyBadge)
    }

    // M37-02
    @Test
    fun `each item shows amount, merchant, time, type and the guessed category`() {
        rule("星星便利店", "三餐", trusted = false)
        paidTo("星星便利店", "8.00", UiFixture.at(2026, 12, 8, 9, 30))
        received("12.00", UiFixture.at(2026, 12, 7, 18, 5))
        home()
        openPending()
        val expense = idOfCents(800)
        val income = idOfCents(1200)

        see(inCard(expense, hasText("¥8.00")))
        see(inCard(expense, hasText("星星便利店")))
        see(inCard(expense, hasText("支出 · 12月8日 周二 09:30")))
        see(categoryButton(expense, "餐饮·三餐"))
        see(field(expense, "备注") and hasText("星星便利店"))
        see(field(expense, "金额（元）") and hasText("8.00"))

        see(inCard(income, hasText("¥12.00")))
        see(inCard(income, hasText("没写商户")))
        see(inCard(income, hasText("收入 · 12月7日 周一 18:05")))
        see(categoryButton(income, "其他"))

        tap(income, "分类：其他")
        see(tappable("工资"))
        assertEquals(0, count(tappable("餐饮")))
        assertEquals(0, count(tappable("餐饮·三餐")))
    }

    // M37-03
    @Test
    fun `edited amount, category and note are what gets recorded`() {
        paidTo("星星便利店", "8.00")
        home()
        openPending()
        val item = idOfCents(800)

        type(item, "金额（元）", "9.50")
        type(item, "备注", "午饭")
        tap(item, "分类：其他")
        see(tappable("餐饮·三餐"))
        rule.onNode(tappable("餐饮·三餐")).performScrollTo().performClick()
        see(categoryButton(item, "餐饮·三餐"))
        // 又进来一条通知，正在改的内容不丢
        container.notificationIntake.receive(listOf(posted(WECHAT, notification("微信支付", "已支付¥3.00", t - 60_000))))
        until("第二笔进来") { rows().size == 2 }
        see(card(idOfCents(300)))
        see(field(item, "金额（元）") and hasText("9.50"))
        see(field(item, "备注") and hasText("午饭"))
        see(categoryButton(item, "餐饮·三餐"))

        tap(item, "确认记账")
        gone(card(item))
        val e = entries().single()
        assertEquals(
            listOf<Any>(EntryType.EXPENSE, 950L, 950L, id("三餐"), t, "午饭"),
            listOf<Any>(e.type, e.cnyCents, e.originalCents, e.categoryId, e.occurredAt, e.note),
        )
        back()
        see(summaryCell("支出", "9.50"))
        homeShows(1)
    }

    @Test
    fun `edits that were not confirmed are discarded after leaving and reopening`() {
        paidTo("星星便利店", "8.00")
        home()
        openPending()
        val item = idOfCents(800)

        type(item, "金额（元）", "9.50")
        type(item, "备注", "午饭")
        tap(item, "分类：其他")
        see(tappable("餐饮·三餐"))
        rule.onNode(tappable("餐饮·三餐")).performScrollTo().performClick()
        tap(item, "信任此商户，以后直接入账")
        see(categoryButton(item, "餐饮·三餐"))
        back()
        openPending()

        see(field(item, "金额（元）") and hasText("8.00"))
        see(field(item, "备注") and hasText("星星便利店"))
        see(categoryButton(item, "其他"))
        rule.onNode(trustBox(item)).assertIsOff()
        assertEquals(0, entries().size)
    }

    @Test
    fun `edits survive a newer notification arriving above and are what gets stored`() {
        paidTo("星星便利店", "8.00")
        home()
        openPending()
        val item = idOfCents(800)

        type(item, "金额（元）", "7.25")
        type(item, "备注", "早饭")
        tap(item, "信任此商户，以后直接入账")
        container.notificationIntake.receive(listOf(posted(WECHAT, notification("微信支付", "已支付¥3.00", t + 60_000))))
        until("第二笔进来") { rows().size == 2 }
        see(card(idOfCents(300)))
        see(field(item, "金额（元）") and hasText("7.25"))
        see(field(item, "备注") and hasText("早饭"))
        rule.onNode(trustBox(item)).assertIsOn()

        tap(item, "确认记账")
        gone(card(item))
        assertEquals(listOf(725L to "早饭"), entries().map { it.cnyCents to it.note })
        assertEquals(listOf(true), runBlocking { db.notificationDao().merchantRules() }.map { it.trusted })
    }

    // M37-04
    @Test
    fun `an amount that cannot be read shows an error and writes nothing`() {
        paidTo("星星便利店", "8.00")
        home()
        openPending()
        val item = idOfCents(800)
        val before = rows()

        val cases = listOf(
            "0" to "金额要大于 0",
            "" to "请填写金额",
            "1.234" to "最多 2 位小数",
            "10000000.01" to "金额太大了",
            "1,2.5" to "请输入数字",
        )
        for ((text, message) in cases) {
            type(item, "金额（元）", text)
            tap(item, "确认记账")
            see(hasText(message))
            rule.waitForIdle()
            runBlocking { db.withTransaction { } }
            assertEquals(text, 0, entries().size)
            assertEquals(text, before, rows())
        }
    }

    // M37-05
    @Test
    fun `the possibly recorded hint follows the entries and does not block confirming`() {
        paidTo("星星便利店", "8.00")
        home()
        openPending()
        val item = idOfCents(800)
        see(card(item))
        rule.waitForIdle()
        assertEquals(0, count(hint))

        val manualId = manual(800, t + 120_000)
        pauseAndResume()
        see(inCard(item, hint))

        runBlocking { db.entryDao().delete(db.entryDao().getAll().single { it.id == manualId }) }
        pauseAndResume()
        gone(hint)

        manual(800, t - 60_000)
        back()
        openPending()
        see(inCard(item, hint))
        tap(item, "确认记账")
        gone(card(item))
        assertEquals(2, entries().size)
    }

    // M37-06
    @Test
    fun `the trust box appears only for an expense with a merchant and starts unchecked`() {
        paidTo("星星便利店", "8.00")
        paid("2.00")
        received("3.00")
        home()
        openPending()
        val shop = idOfCents(800)

        see(trustBox(shop))
        rule.onNode(trustBox(shop)).assertIsOff()
        assertEquals(0, count(trustBox(idOfCents(200))))
        assertEquals(0, count(trustBox(idOfCents(300))))

        tap(shop, "信任此商户，以后直接入账")
        rule.onNode(trustBox(shop)).assertIsOn()
        tap(shop, "确认记账")
        gone(card(shop))
        assertEquals(IngestResult.AutoEntered, paidTo("星星便利店", "6.00", t + 600_000))
    }

    // M37-06
    @Test
    fun `a trusted merchant starts checked and ignoring records nothing`() {
        rule("虚构超市", "购物", trusted = true)
        manual(4500, t)
        assertEquals(IngestResult.Pending, paidTo("虚构超市", "45.00"))
        home()
        openPending()
        val item = idOfCents(4500)

        see(trustBox(item))
        rule.onNode(trustBox(item)).assertIsOn()
        tap(item, "忽略")
        gone(card(item))
        assertEquals(1, entries().size)
        assertEquals(0, rows().size)
    }

    // M37-02 / R4
    @Test
    fun `a remembered category that is now hidden is still guessed and can be confirmed`() {
        rule("星星便利店", "三餐", trusted = false)
        runBlocking { db.categoryDao().update(db.category("三餐").copy(hidden = true)) }
        paidTo("星星便利店", "8.00")
        home()
        openPending()
        val item = idOfCents(800)

        see(categoryButton(item, "餐饮·三餐"))
        tap(item, "确认记账")
        gone(card(item))
        assertEquals(id("三餐"), entries().single().categoryId)
    }
}
