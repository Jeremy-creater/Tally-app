package app.tally.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.data.IncomingNotification
import app.tally.data.IngestResult
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.notify.PaymentNotificationListener
import app.tally.notify.WECHAT
import app.tally.notify.notification
import app.tally.notify.posted
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** M38-*：“自动记账”页。通知使用权和打开系统页面用 Robolectric 模拟，真机上另行验收（M38-06）。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h2400dp")
class AutoRecordScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val db = inMemoryDb()
    private val container = UiFixture.container(db)
    private val t = UiFixture.at(2026, 12, 8, 9, 30)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    // --- 数据 ---

    private fun enable() = runBlocking { container.notifications.setEnabled(true) }
    private fun enabledSetting() = runBlocking { db.settingDao().get("auto.enabled") }

    private fun ingest(text: String, at: Long = t): IngestResult = runBlocking {
        container.notifications.ingest(IncomingNotification(WECHAT, "微信支付", text, whenMillis = at, postTime = at))
    }

    private fun id(name: String) = runBlocking { db.category(name).id }
    private fun pending() = runBlocking { container.notifications.pending() }
    private fun unrecognized() = runBlocking { container.notifications.unrecognized() }
    private fun rules() = runBlocking { db.notificationDao().merchantRules() }

    private fun merchant(name: String, category: String, trusted: Boolean) {
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO merchant_rule VALUES ('$name', 'EXPENSE', ${id(category)}, ${if (trusted) 1 else 0})",
        )
    }

    private fun grantAccess() {
        val component = ComponentName(app, PaymentNotificationListener::class.java).flattenToString()
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", component)
    }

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
    private fun text(part: String) = hasText(part, substring = true)

    private fun tap(m: SemanticsMatcher) {
        see(m)
        rule.onNode(m).performScrollTo().performClick()
    }

    private val switch = tappable("开启自动记账")
    private val missingStep = hasText("还差一步", substring = true)
    private val grantButton = tappable("去开启通知使用权")

    private fun openPage(wrap: Context? = null) {
        rule.setContent {
            if (wrap == null) TallyApp(container)
            else CompositionLocalProvider(LocalContext provides wrap) { TallyApp(container) }
        }
        see(homeTab)
        enterPage()
    }

    private fun enterPage() {
        rule.openFromSettings("自动记账")
        see(switch)
    }

    private fun leave() {
        rule.onNodeWithContentDescription("返回").performClick()
        see(selectedTab("设置"))
        rule.openTab("记账")
    }

    private fun pauseAndResume() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    // M38-01
    @Test
    fun `the switch starts off, is saved, and turning it off keeps what is pending`() {
        openPage()
        rule.onNode(switch).assertIsOff()
        assertEquals(null, enabledSetting())

        tap(switch)
        until("开关存下") { enabledSetting() == "true" }
        rule.onNode(switch).assertIsOn()
        assertEquals(0, pending().size)
        leave()
        enterPage()
        rule.onNode(switch).assertIsOn()

        assertEquals(IngestResult.Pending, ingest("已支付¥12.50"))
        tap(switch)
        until("开关关掉") { enabledSetting() == "false" }
        rule.onNode(switch).assertIsOff()
        leave()
        see(hasText("待确认 1 笔"))
    }

    // M38-01
    @Test
    fun `a switch that was already on shows as on`() {
        enable()
        openPage()
        see(switch)
        rule.onNode(switch).assertIsOn()
    }

    // M38-02
    @Test
    fun `without access the page says what else to do and follows the system setting on return`() {
        openPage()
        see(text("通知使用权：还没开"))
        assertEquals(0, count(missingStep))

        tap(switch)
        see(missingStep)
        see(text("找到“Tally”"))

        while (shadowOf(app).nextStartedActivity != null) Unit
        tap(grantButton)
        rule.waitForIdle()
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, shadowOf(app).nextStartedActivity?.action)

        grantAccess()
        pauseAndResume()
        see(text("通知使用权：已开"))
        gone(missingStep)
    }

    // M38-02
    @Test
    fun `with access already given the status says so`() {
        grantAccess()
        enable()
        openPage()
        see(text("通知使用权：已开"))
        assertEquals(0, count(missingStep))
        assertEquals(0, count(text("通知使用权：还没开")))
    }

    // M38-01
    @Test
    fun `the page says what is read and what is not kept`() {
        openPage()
        see(text("只看微信、支付宝的支付通知"))
        see(text("聊天内容不保存"))
        see(text("改成假的"))
    }

    // M38-03
    @Test
    fun `cancelling trust removes the merchant and its next payment waits for confirmation`() {
        enable()
        merchant("虚构超市", "购物", trusted = true)
        merchant("虚构书店", "学习", trusted = false)
        openPage()
        see(hasText("虚构超市"))
        see(hasText("记到：购物"))
        assertEquals(0, count(hasText("虚构书店")))

        tap(hasText("虚构超市"))
        tap(tappable("取消信任"))
        gone(hasText("虚构超市"))
        assertEquals(
            listOf(Triple("虚构超市", id("购物"), false)),
            rules().filter { it.merchant == "虚构超市" }.map { Triple(it.merchant, it.categoryId, it.trusted) },
        )
        assertEquals(IngestResult.Pending, ingest("向虚构超市付款¥45.60"))
        assertEquals(id("购物"), pending().single().categoryId)
        assertEquals(EntryType.EXPENSE, pending().single().type)
    }

    // F10-3
    @Test
    fun `changing a trusted merchant's category enters its next payment under the new one`() {
        enable()
        merchant("虚构超市", "购物", trusted = true)
        merchant("虚构书店", "学习", trusted = true)
        openPage()
        fun inMerchant(name: String, label: String) = tappable(label) and hasAnyAncestor(hasTestTag("trusted-$name"))

        tap(inMerchant("虚构超市", "记到：购物"))
        see(tappable("餐饮·三餐"))
        assertEquals("only expense categories", 0, count(tappable("工资")))
        tap(tappable("餐饮·三餐"))
        see(inMerchant("虚构超市", "记到：餐饮·三餐"))
        see(inMerchant("虚构书店", "记到：学习"))

        assertEquals(
            setOf(Triple("虚构超市", id("三餐"), true), Triple("虚构书店", id("学习"), true)),
            rules().map { Triple(it.merchant, it.categoryId, it.trusted) }.toSet(),
        )
        assertEquals(IngestResult.AutoEntered, ingest("向虚构超市付款¥45.60"))
        assertEquals(listOf(id("三餐")), runBlocking { db.entryDao().getAll() }.map { it.categoryId })
    }

    // F10-3
    @Test
    fun `a merchant cannot be moved to an income or missing category`(): Unit = runBlocking {
        merchant("虚构超市", "购物", trusted = true)
        val before = rules()
        container.notifications.setMerchantCategory("虚构超市", id("工资"))
        container.notifications.setMerchantCategory("虚构超市", 999_999L)
        assertEquals(before, rules())
    }

    // M38-04
    @Test
    fun `copy takes that title and text on two lines and delete removes only that row`() {
        enable()
        assertEquals(IngestResult.Unrecognized, ingest("零钱余额¥356.20", t))
        openPage()
        see(hasText("零钱余额¥356.20"))
        // 页面开着时又进来一条
        container.notificationIntake.receive(listOf(posted(WECHAT, notification("微信支付", "零钱余额¥99.01", t + 60_000))))
        see(hasText("零钱余额¥99.01"))

        val (newer, older) = unrecognized()
        fun inItem(itemId: Long, label: String) = tappable(label) and hasAnyAncestor(hasTestTag("unrecognized-$itemId"))

        tap(inItem(older.id, "复制"))
        see(text("已复制"))
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip
        assertEquals("微信支付\n零钱余额¥356.20", clip?.getItemAt(0)?.text?.toString())

        tap(inItem(newer.id, "删除"))
        gone(hasText("零钱余额¥99.01"))
        see(hasText("零钱余额¥356.20"))
        assertEquals(listOf(older.id), unrecognized().map { it.id })
    }

    // M38-05
    @Test
    fun `the guide covers the phone settings and each button opens a system page`() {
        openPage()
        tap(tappable("手机设置指引"))
        for (part in listOf("自启动", "不受限制", "允许受限设置", "微信", "支付宝", "通知详情")) {
            see(text(part))
        }
        for ((button, action) in listOf(
            "打开本应用的系统页面" to Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "打开电池优化设置" to Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
        )) {
            while (shadowOf(app).nextStartedActivity != null) Unit
            tap(tappable(button))
            rule.waitForIdle()
            val started = shadowOf(app).nextStartedActivity
            assertEquals(button, action, started?.action)
            if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
                assertEquals("package:${app.packageName}", started?.dataString)
            }
        }
        assertEquals(0, count(text("打不开这个系统页面")))
    }

    private fun refusing(error: () -> RuntimeException): Context = object : ContextWrapper(rule.activity) {
        override fun startActivity(intent: Intent?) = throw error()
        override fun startActivity(intent: Intent?, options: Bundle?) = throw error()
    }

    private fun everyButtonFallsBack() {
        tap(tappable("手机设置指引"))
        for (button in listOf("去开启通知使用权", "打开本应用的系统页面", "打开电池优化设置")) {
            tap(tappable(button))
            see(text("打不开这个系统页面"))
        }
        see(switch)
    }

    // M38-05
    @Test
    fun `a missing settings page does not crash and says where to go`() {
        openPage(refusing { ActivityNotFoundException("none") })
        everyButtonFallsBack()
    }

    // M38-05
    @Test
    fun `a forbidden settings page does not crash either`() {
        openPage(refusing { SecurityException("denied") })
        everyButtonFallsBack()
    }
}
