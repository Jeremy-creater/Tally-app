package app.tally.ui

import androidx.activity.compose.setContent
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.lock.BootTime
import app.tally.core.lock.PinHasher
import app.tally.data.inMemoryDb
import app.tally.security.BiometricGate
import app.tally.security.LockSettingsRepository
import app.tally.ui.lock.LockScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 锁屏上的等待倒计时（F6-4）：真实的 MainActivity，开机时间是假的。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LockoutUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val db = inMemoryDb()
    private val hasher = PinHasher(1000)

    @Volatile
    private var boot = BootTime("1", 10_000)
    private val container = AppContainer(db, clock = { UiFixture.now }, zone = UiFixture.zone, pinHasher = hasher, bootClock = { boot })
    private var scenario: ActivityScenario<MainActivity>? = null

    /** 先关界面，再等数据库空下来，最后关库。 */
    @After
    fun close() {
        scenario?.close()
        runBlocking { db.withTransaction { } }
        AppContainer.install(null)
        db.close()
    }

    private val lockTitle = hasText("输入密码")
    private val home = homeTab
    private fun waiting(time: String) = hasText("密码错误次数过多，请 ${time}后再试")
    private val anyWaiting = hasText("密码错误次数过多", substring = true)

    private fun count(m: SemanticsMatcher) = rule.onAllNodes(m).fetchSemanticsNodes().size

    private fun assertAppears(what: String, m: SemanticsMatcher) {
        val found = try {
            rule.waitUntil(5_000) { count(m) > 0 }
            true
        } catch (e: ComposeTimeoutException) {
            false
        }
        assertTrue("没有出现：$what", found)
    }

    private fun enterPin(pin: String) {
        for (ch in pin) rule.onNode(tappable(ch.toString())).performClick()
    }

    private fun advance(ms: Long) {
        boot = boot.copy(elapsedMs = boot.elapsedMs + ms)
    }

    private fun launch(failedBefore: Int): ActivityScenario<MainActivity> {
        runBlocking {
            container.lockSettings.setPin("123456")
            repeat(failedBefore) { container.lockSettings.attemptPin("000000") }
            // 超过 5 次时，上面多出的尝试会因为在等待中而不计数：等完一轮再错一次，直到次数够
            while (failedBefore > 5 && container.lockSettings.failureCount() < failedBefore) {
                advance(900_000)
                container.lockSettings.attemptPin("000000")
            }
        }
        AppContainer.install(container)
        return ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
    }

    @Test
    fun `M211-07 the fifth wrong PIN starts a countdown that reaches zero, then the right PIN works`() {
        launch(failedBefore = 4)
        assertAppears("锁屏", lockTitle)
        enterPin("000000")
        assertAppears("30 秒", waiting("30 秒"))
        rule.onNode(tappable("1")).assertIsNotEnabled()

        advance(18_000)
        assertAppears("12 秒", waiting("12 秒"))
        advance(12_000)
        assertAppears("倒计时结束", hasText("可以再试了"))
        assertEquals(0, count(anyWaiting))
        rule.onNode(tappable("1")).assertIsEnabled()

        enterPin("123456")
        assertAppears("首页", home)
    }

    @Test
    fun `M211-05 a recreated screen is still waiting`() {
        val s = launch(failedBefore = 7)
        assertAppears("5 分", waiting("5 分 0 秒"))
        s.recreate()
        assertAppears("仍在等待", waiting("5 分 0 秒"))
        rule.onNode(tappable("1")).assertIsNotEnabled()
        assertEquals(0, count(home))
        assertEquals(7, runBlocking { LockSettingsRepository(db, hasher, { boot }).failureCount() })
    }

    @Test
    fun `M211-07 the fingerprint button stays usable during a wait`() {
        val s = launch(failedBefore = 5)
        assertAppears("锁屏", lockTitle)
        s.onActivity { a ->
            a.setContent {
                LockScreen(
                    verifyPin = { false },
                    biometric = BiometricGate(a),
                    onBiometricSuccess = {},
                    waitRemainingMs = { 30_000L },
                )
            }
        }
        assertAppears("倒计时", waiting("30 秒"))
        rule.onNode(tappable("用指纹解锁")).assertIsEnabled()
        rule.onNode(tappable("1")).assertIsNotEnabled()
    }
}
