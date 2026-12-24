package app.tally.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.lock.LedgerGate
import app.tally.ledger.LedgerHub
import app.tally.ui.invest.FakePages
import app.tally.ui.invest.FakeScan
import app.tally.ui.invest.scanEngineOverride
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager

/**
 * 投资账本密码的锁页和每一条进到锁着的账本的路（F22-2、F22-3、F22-4，效果图 ④⑤⑥）。
 * 真的 MainActivity、多账本库和进程生命周期；只有识别引擎是假的。全部假数据（见 [LedgerPinUi]）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LedgerPinEntryUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val u = LedgerPinUi(rule)
    private val h get() = u.h
    private val scan = FakeScan(FakePages.fills(FakePages.buyEtf))

    @Before
    fun setUp() {
        scanEngineOverride = scan.engine
    }

    @After
    fun tearDown() {
        u.tearDown()
        scanEngineOverride = null
    }

    private fun gate() = h.hub.ledgerLock.gate.value

    private fun image(): Uri {
        val file = tmp.newFile("shared.png")
        val bitmap = Bitmap.createBitmap(1100, 2400, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(file)
    }

    private fun share(uri: Uri): Intent =
        Intent(h.app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)

    private fun dots(n: Int) = hasContentDescription("已输入 $n 位")

    // ---------- E-01 ----------

    @Test
    fun `E-01 switching in shows the lock page and no data, the right PIN shows the overview`() {
        u.setUp(startOnA = false)
        u.launchPastAppLock()
        h.see("生活账本首页", homeTab)
        h.switchLedgerTo("生活账本", "我的投资")

        h.see("账本名", hasText("我的投资"))
        h.see("提示", u.lockPage)
        h.see("忘了密码", u.forgot)
        h.see("切到别的账本", u.switchOther)
        assertEquals(0, h.count(tappable("用指纹解锁")))
        u.assertLockedNoData("切进来")
        assertEquals(LedgerGate.Locked(u.a), gate())

        h.enterPin("246810")
        u.seeOverviewWithData()
        assertEquals(LedgerGate.Unlocked(u.a), gate())
    }

    // ---------- E-02 ----------

    @Test
    fun `E-02 nothing of the ledger is visible while it is locked, on every route in`() {
        u.setUp(startOnA = false)
        u.launchPastAppLock()

        // 1. 从别的账本切进来
        h.switchLedgerTo("生活账本", "我的投资")
        u.assertLockedNoData("切进来")
        u.unlockA()

        // 2. 关掉再打开（上次用的就是它）
        h.restart()
        u.idle()
        u.passAppLock()
        u.assertLockedNoData("重新打开")
        u.unlockA()

        // 3. 离开 0 秒就回来
        u.leave()
        u.back()
        u.assertLockedNoData("离开再回来")
        u.unlockA()

        // 4. 从相册分享图片进来
        h.scenario?.close()
        h.launch(share(image()))
        u.idle()
        u.passAppLock()
        u.assertLockedNoData("分享进来")
        assertEquals("锁着时不识别", 0, scan.closed)

        // 5. 锁着时没有底栏可点
        assertEquals(0, h.count(bottomTab("总览")))
        assertEquals(0, h.count(bottomTab("设置")))
    }

    // ---------- E-03 ----------

    @Test
    fun `E-03 a relaunch asks for the app lock first, then the ledger PIN`() {
        u.setUp()
        h.launch()
        u.idle()
        h.see("应用锁", u.appLock)
        assertEquals(0, h.count(u.lockPage))
        assertEquals(0, h.count(u.forgot))

        h.enterPin("123456")
        u.assertLockedNoData("过了应用锁")
        h.enterPin("123456")
        h.see("密码不对", hasText("密码不对，还能再试 4 次就要等待"))
        u.assertLockedNoData("输了应用锁密码当账本密码")

        h.enterPin("246810")
        u.seeOverviewWithData()
    }

    // ---------- E-04 ----------

    @Test
    fun `E-04 any trip to the background re-locks, even with no time passing`() {
        u.setUp()
        u.launchPastAppLock()
        u.unlockA()
        val before = h.files.now

        u.leave()
        u.back()

        assertEquals("时间没走", before, h.files.now)
        h.see("账本锁页", u.lockPage)
        assertEquals("不到 60 秒，应用锁不出", 0, h.count(u.appLock))
        u.assertLockedNoData("离开再回来")
        assertEquals(LedgerGate.Locked(u.a), gate())
    }

    // ---------- E-06 ----------

    @Test
    fun `E-06 a shared image into a locked ledger shows the lock page first and the review only after the PIN`() {
        u.setUp(startOnA = false)
        h.launch(share(image()))
        u.idle()
        u.passAppLock()

        u.assertLockedNoData("分享进来，过了应用锁")
        assertEquals("已切到要记的那本", u.a, h.hub.current.value.id)
        assertEquals(0, scan.closed)

        h.enterPin("246810")
        h.see("核对页", hasText("认出 1 笔"))
        h.until("识别做完") { scan.closed == 1 }
        assertEquals("只有一页核对", 1, h.count(hasText("认出 1 笔")))
        assertEquals("只识别一次", 1, scan.closed)
    }

    // ---------- E-07 ----------

    @Test
    fun `E-07 wrong and waiting messages count for each ledger on its own`() {
        u.setUp()
        val b = u.seedInvest("另一本投资", "112233", withData = false)
        u.launchPastAppLock()
        h.see("账本锁页", u.lockPage)

        for (left in listOf(4, 3, 2, 1)) {
            h.enterPin("000000")
            h.see("还能再试 $left 次", hasText("密码不对，还能再试 $left 次就要等待"))
        }
        h.enterPin("000000")
        h.see("要等待", hasText("输错太多次，请 30 秒后再试"))
        u.assertLockedNoData("输错 5 次")
        assertTrue("这本的错误次数记在它自己那一行", u.ledgerLockRow(u.a, "lockout") != null)
        assertTrue("应用锁的错误次数不动：${u.metaLockRows()}", u.metaLockRows().none { it.first == "lock.lockout" })

        h.tap("切到别的账本", u.switchOther)
        h.tap("面板里的另一本投资", panelRow("另一本投资"))
        h.see("另一本的锁页", hasText("另一本投资"))
        h.see("另一本的锁页提示", u.lockPage)
        assertEquals("另一本不用等待", 0, h.count(hasText("输错太多次", substring = true)))
        h.enterPin("112233")
        h.see("另一本打开了", INVEST_OVERVIEW)
        assertEquals(LedgerGate.Unlocked(b), gate())
    }

    // ---------- E-08 ----------

    @Test
    fun `E-08 forgotten PIN - app PIN then a new PIN, data unchanged, cancel goes back`() {
        u.setUp()
        val file = LedgerHub.fileName(u.a)
        val dump0 = h.files.dump(file)
        u.launchPastAppLock()
        h.see("账本锁页", u.lockPage)

        h.tap("忘了密码", u.forgot)
        h.see("输入应用锁密码", hasText("输入应用锁密码"))
        h.see("说明", hasText("输对后给“我的投资”设新密码，账目不动"))
        h.tap("取消", tappable("取消"))
        h.see("回到锁页", u.lockPage)
        assertEquals(0, h.count(hasText("输入应用锁密码")))

        h.tap("忘了密码", u.forgot)
        h.see("输入应用锁密码", hasText("输入应用锁密码"))
        h.enterPin("000000")
        h.see("应用锁密码不对", hasText("密码不对，还能再试 4 次就要等待"))
        u.assertNoData("应用锁密码输错")
        assertTrue("应用锁密码输错记在应用锁上", u.metaLockRows().any { it.first == "lock.lockout" })
        h.enterPin("123456")

        h.see("设新密码", hasText("设置“我的投资”的密码"))
        u.assertNoData("设新密码时")
        h.enterPin("998877")
        h.see("再输一次", hasText("再输一次确认"))
        h.enterPin("998877")

        u.seeOverviewWithData()
        assertEquals("账目一点没变", dump0, h.files.dump(file))
        assertTrue("应用锁的错误次数清零：${u.metaLockRows()}", u.metaLockRows().none { it.first == "lock.lockout" })

        // 换走再回来：旧密码不行，新密码可以
        h.switchLedgerTo("我的投资", "生活账本")
        h.see("生活账本首页", homeTab)
        h.switchLedgerTo("生活账本", "我的投资")
        h.see("锁页", u.lockPage)
        h.enterPin("246810")
        h.see("旧密码不对", hasText("密码不对，还能再试 4 次就要等待"))
        h.enterPin("998877")
        u.seeOverviewWithData()
    }

    @Test
    fun `E-08 a new PIN equal to the app PIN is refused and nothing changes`() {
        u.setUp()
        val hash0 = u.ledgerLockRow(u.a, "pinHash")
        u.launchPastAppLock()
        h.tap("忘了密码", u.forgot)
        h.enterPin("123456")
        h.see("设新密码", hasText("设置“我的投资”的密码"))
        h.enterPin("123456")
        h.enterPin("123456")
        h.see("不能和应用锁一样", hasText("不能和应用锁密码相同"))
        u.assertNoData("新密码被拒")
        assertEquals("密码没换", hash0, u.ledgerLockRow(u.a, "pinHash"))
        assertEquals(LedgerGate.Locked(u.a), gate())
    }

    // ---------- E-09 ----------

    @Test
    fun `E-09 switch to another ledger opens the panel and goes there without showing this one`() {
        u.setUp()
        // 生活账本首页有它自己的备份提醒卡（全 App 一张，不是“我的投资”的数据）：先当作刚备份过，免得和锁着的账本混淆
        runBlocking { h.hub.markBackedUp() }
        u.launchPastAppLock()
        h.see("账本锁页", u.lockPage)
        h.tap("切到别的账本", u.switchOther)
        h.tap("面板里的生活账本", panelRow("生活账本"))
        h.see("生活账本首页", homeTab)
        assertEquals(1L, h.hub.current.value.id)
        u.assertNoData("切走以后")
    }

    @Test
    fun `E-09 with only one ledger there is no switch button`() {
        u.setUp()
        runBlocking { h.hub.delete(1L) }
        assertEquals(listOf(u.a), h.files.ledgerIds())
        h.restart()
        u.idle()
        u.passAppLock()
        h.see("账本锁页", u.lockPage)
        h.see("忘了密码", u.forgot)
        assertEquals(0, h.count(u.switchOther))
    }

    // ---------- E-10 ----------

    @Test
    fun `E-10 re-creating the screen while unlocked does not re-lock`() {
        u.setUp()
        u.launchPastAppLock()
        u.unlockA()
        u.scenario().recreate()
        u.idle()
        u.seeOverviewWithData()
        assertEquals(0, h.count(u.lockPage))
        assertEquals(LedgerGate.Unlocked(u.a), gate())
    }

    @Test
    fun `E-10 re-creating the lock page keeps it locked and half a PIN never makes a wrong entry`() {
        u.setUp()
        u.launchPastAppLock()
        h.see("账本锁页", u.lockPage)
        h.enterPin("24")
        h.see("输了两位", dots(2))
        u.scenario().recreate()
        u.idle()
        u.assertLockedNoData("重建后")
        val kept = h.count(dots(2)) > 0
        assertTrue("重建后的位数要么留着，要么清零", kept || h.count(dots(0)) > 0)
        h.enterPin(if (kept) "6810" else "246810")
        u.seeOverviewWithData()
    }

    // ---------- 附加 A-1 ----------

    @Test
    fun `A-1 with a fingerprint available the ledger lock page offers none and launches no prompt`() {
        u.setUp()
        val manager = h.app.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(manager).setCanAuthenticate(true)
        h.launch()
        u.idle()
        // 对照：这台“手机”上指纹确实能用（应用锁上有按钮）
        h.see("应用锁的指纹按钮", tappable("用指纹解锁"))
        // 去掉应用锁弹的验证框，再像指纹验证成功一样解开应用锁
        u.scenario().onActivity { act ->
            val fm = (act as FragmentActivity).supportFragmentManager
            fm.fragments.filter { it.javaClass.name.startsWith("androidx.biometric") }.forEach { fm.beginTransaction().remove(it).commitNow() }
            h.hub.appLock.unlockVerified()
        }
        u.idle()

        u.assertLockedNoData("指纹解开应用锁后")
        assertEquals(0, h.count(tappable("用指纹解锁")))
        var prompts = -1
        u.scenario().onActivity { act ->
            prompts = (act as FragmentActivity).supportFragmentManager.fragments.count { it.javaClass.name.startsWith("androidx.biometric") }
        }
        assertEquals("锁页弹了指纹验证框", 0, prompts)
        assertEquals(LedgerGate.Locked(u.a), gate())
    }

    // ---------- 附加 A-3 ----------

    @Test
    fun `A-3 while the ledger locks are still being read nothing of the ledger is drawn`() {
        u.setUp()
        // 像进程结束再打开，这次读“哪些账本开着密码”卡住不返回
        h.scenario?.close()
        h.files.stop(checkNotNull(h.container))
        h.start()
        val held = CompletableDeferred<Unit>()
        h.hub.ledgerLock.beforeLoad = { held.await() }
        h.launch()
        u.idle()
        u.passAppLock()

        assertEquals(LedgerGate.Loading, gate())
        assertEquals(u.a, h.hub.current.value.id)
        u.assertNoData("还在读账本密码")
        assertEquals(0, h.count(INVEST_OVERVIEW))
        assertEquals(0, h.count(u.holding))
        assertEquals(0, h.count(u.amount))

        held.complete(Unit)
        u.assertLockedNoData("读完了")
        assertEquals(LedgerGate.Locked(u.a), gate())
    }
}

/** 在锁页之外换账本：点左上角的账本名 [from]，在面板里点 [to]。 */
fun LedgerUiHarness.switchLedgerTo(from: String, to: String) {
    tap("账本名按钮 $from", ledgerButton(from))
    see("我的账本面板", hasText("我的账本"))
    tap("面板里的 $to", panelRow(to))
}
