package app.tally.ui

import android.app.Application
import android.content.ActivityNotFoundException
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.IngestResult
import app.tally.data.inMemoryDb
import app.tally.notify.PaymentNotificationListener
import app.tally.notify.PaymentScreenService
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** “自动记账”页的读屏开关（PRD F10-15、F10-21）。无障碍授权和打开系统页面用 Robolectric 模拟。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h4000dp")
class AutoRecordScreenReadingTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val db = inMemoryDb()
    private val container = UiFixture.container(db)

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun setting(key: String) = runBlocking { db.settingDao().get(key) }

    private fun accessibility(value: String) {
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, value)
    }

    private val ownService get() = ComponentName(app, PaymentScreenService::class.java).flattenToString()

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

    private val notifySwitch = tappable("开启自动记账")
    private val screenSwitch = tappable("读取付款页面（扫码付款用）")
    private val warning = hasText("读屏还没授权", substring = true)
    private val grantButton = tappable("去开启无障碍授权")

    private fun openPage(wrap: Context? = null) {
        rule.setContent {
            if (wrap == null) TallyApp(container)
            else CompositionLocalProvider(LocalContext provides wrap) { TallyApp(container) }
        }
        see(homeTab)
        rule.openFromSettings("自动记账")
        see(notifySwitch)
    }

    private fun pauseAndResume() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    private fun assertNoWarning() {
        rule.waitForIdle()
        assertEquals(0, count(warning))
        assertEquals(0, count(grantButton))
    }

    // U-01
    @Test
    fun `the screen reading switch starts off, is saved and leaves the notification switch alone`() {
        openPage()
        see(screenSwitch)
        rule.onNode(screenSwitch).assertIsOff()
        assertEquals(null, setting("auto.screen.enabled"))

        tap(screenSwitch)
        until("读屏开关存下") { setting("auto.screen.enabled") == "true" }
        rule.onNode(screenSwitch).assertIsOn()
        rule.onNode(notifySwitch).assertIsOff()
        assertEquals(null, setting("auto.enabled"))

        tap(screenSwitch)
        until("读屏开关关掉") { setting("auto.screen.enabled") == "false" }
        rule.onNode(screenSwitch).assertIsOff()
        assertEquals(null, setting("auto.enabled"))
    }

    // U-01
    @Test
    fun `a screen reading switch that was already on shows as on`() {
        runBlocking { container.notifications.setScreenEnabled(true) }
        openPage()
        see(screenSwitch)
        rule.onNode(screenSwitch).assertIsOn()
        rule.onNode(notifySwitch).assertIsOff()
    }

    // U-02
    @Test
    fun `the warning shows only when the switch is on and this service is not authorized`() {
        openPage()
        see(screenSwitch)
        assertNoWarning() // 关、没授权
        accessibility(ownService)
        pauseAndResume()
        assertNoWarning() // 关、已授权
        tap(screenSwitch)
        until("读屏开关存下") { setting("auto.screen.enabled") == "true" }
        assertNoWarning() // 开、已授权

        for (other in listOf(
            "",
            ComponentName(app, PaymentNotificationListener::class.java).flattenToString(),
            "com.example.other/${PaymentScreenService::class.java.name}",
        )) {
            accessibility(ownService)
            pauseAndResume()
            gone(warning)
            accessibility(other)
            pauseAndResume()
            see(warning)
            see(grantButton)
        }
    }

    // U-03
    @Test
    fun `the button opens accessibility settings and the warning goes away after granting`() {
        openPage()
        tap(screenSwitch)
        see(warning)
        while (shadowOf(app).nextStartedActivity != null) Unit
        tap(grantButton)
        rule.waitForIdle()
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(app).nextStartedActivity?.action)

        accessibility("com.example.other/com.example.other.Service:$ownService")
        pauseAndResume()
        gone(warning)
        gone(grantButton)
    }

    // U-04
    @Test
    fun `a missing accessibility settings page does not crash`() {
        openPage(object : ContextWrapper(rule.activity) {
            override fun startActivity(intent: Intent?) = throw ActivityNotFoundException("none")
            override fun startActivity(intent: Intent?, options: Bundle?) = throw ActivityNotFoundException("none")
        })
        tap(screenSwitch)
        tap(grantButton)
        see(text("打不开这个系统页面"))
        see(screenSwitch)
    }

    // U-05
    @Test
    fun `the page says which apps are read and what is kept`() {
        openPage()
        see(text("微信、支付宝、淘宝、京东、美团、美团外卖、拼多多、抖音、云闪付、vivo 钱包"))
        see(text("只留下金额、收支、商户和时间"))
        see(text("成功字样和带金额的行"))
        see(text("直到你删掉"))
    }

    // U-05
    @Test
    fun `turning it on shows how to keep the service allowed and running`() {
        openPage()
        tap(screenSwitch)
        for (part in listOf("应用信息", "允许受限制的设置", "最近任务", "锁", "自启动", "后台耗电", "OriginOS")) {
            see(text(part))
        }
    }

    // U-06
    @Test
    fun `each unrecognized card names the app it came from`() {
        val names = mapOf(
            "com.tencent.mm" to "微信",
            "com.eg.android.AlipayGphone" to "支付宝",
            "com.taobao.taobao" to "淘宝",
            "com.jingdong.app.mall" to "京东",
            "com.sankuai.meituan" to "美团",
            "com.sankuai.meituan.takeoutnew" to "美团外卖",
            "com.xunmeng.pinduoduo" to "拼多多",
            "com.ss.android.ugc.aweme" to "抖音",
            "com.unionpay" to "云闪付",
            "com.vivo.wallet" to "vivo 钱包",
        )
        runBlocking {
            container.notifications.setScreenEnabled(true)
            for (packageName in names.keys) {
                val result = container.notifications.ingestScreen(
                    packageName, listOf("支付成功", "¥12.50", "优惠 ¥2.00"), ZoneId.of("Asia/Shanghai"),
                )
                assertEquals(IngestResult.Unrecognized, result)
            }
        }
        val rows = runBlocking { container.notifications.unrecognized() }
        assertEquals(names.keys, rows.map { it.source }.toSet())
        openPage()
        for (row in rows) {
            val card = hasAnyAncestor(hasTestTag("unrecognized-${row.id}"))
            see(hasText("${names[row.source]} · 付款页面", substring = true) and card)
        }
    }
}
