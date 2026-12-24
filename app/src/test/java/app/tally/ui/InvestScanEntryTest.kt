package app.tally.ui

import android.app.Activity
import app.tally.ui.invest.INVEST_SCAN_SAVE_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_OPTION_TAG
import app.tally.ui.invest.INVEST_PORTFOLIO_CHIP_TAG
import androidx.compose.ui.test.hasTestTag
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.okId
import app.tally.ui.invest.FakePages
import app.tally.ui.invest.FakeScan
import app.tally.ui.invest.SCAN_CACHE_DIR
import app.tally.ui.invest.SCAN_MAX_SIDE
import app.tally.ui.invest.ScanEngine
import app.tally.ui.invest.ScanRecognizer
import app.tally.ui.invest.decodeScanImage
import app.tally.ui.invest.scanEngineOverride
import app.tally.ui.invest.scanSize
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/**
 * F20-1、F20-10、F20-15：三个入口（拍照、选图片、从相册分享）、应用锁、拍照缓存用完即丢。
 * 真的 MainActivity 和多账本库，只有识别引擎是假的；系统相机和照片选择器的结果由测试交回。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
// 默认的旧图形模式不会真的编解码图片
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InvestScanEntryTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val h = LedgerUiHarness(rule)
    private var controller: ActivityController<MainActivity>? = null

    private val onePage = FakePages.fills(FakePages.buyEtf)
    private val twoRows = FakePages.fills(FakePages.buyEtf, FakePages.sellOther)

    /** 图宽 1100+i 认出第 i 页。 */
    private val scan = FakeScan(onePage, onePage, onePage, twoRows)

    private val lockTitle = hasText("输入密码")
    private val camera = tappable("拍照识别")
    private val picker = tappable("选图片识别")
    private val row = hasText("买 示例ETF", substring = true)
    private fun review(n: Int) = hasText("认出 $n 笔")
    private val anyReview = hasText("认出", substring = true)
    private val back = hasContentDescription("返回")

    private val cacheDir: File get() = File(h.app.cacheDir, SCAN_CACHE_DIR)
    private fun cached(): List<String> = cacheDir.list().orEmpty().toList()

    @Before
    fun setUp() {
        scanEngineOverride = scan.engine
        forgetProviderRoots()
        h.setUp()
        cacheDir.deleteRecursively()
    }

    /** FileProvider 把缓存目录记在静态表里，Robolectric 每个测试换一个目录，要清掉。 */
    private fun forgetProviderRoots() {
        val field = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        field.isAccessible = true
        (field.get(null) as MutableMap<*, *>).clear()
    }

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        h.tearDown()
        cacheDir.deleteRecursively()
        scanEngineOverride = null
    }

    private fun invest(name: String = "投资", current: Boolean = true): Long =
        h.create(name, type = LedgerType.INVESTMENT).also { if (current) h.switchTo(it) }

    private fun writeImage(file: File, page: Int = 0): File {
        file.parentFile?.mkdirs()
        val bitmap = Bitmap.createBitmap(1100 + page, 2400, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun image(page: Int = 0): Uri = Uri.fromFile(writeImage(tmp.newFile(), page))

    private fun share(vararg uris: Uri, type: String = "image/png"): Intent {
        val intent = Intent(h.app, MainActivity::class.java).setType(type)
        return if (uris.size == 1) {
            intent.setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            intent.setAction(Intent.ACTION_SEND_MULTIPLE)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris.toList()))
        }
    }

    private fun close() {
        controller?.pause()?.stop()?.destroy()
        controller = null
        h.scenario?.close()
    }

    private fun settle(ms: Long = 600) {
        rule.waitForIdle()
        Thread.sleep(ms)
        rule.waitForIdle()
    }

    // ---------- C-01 ----------

    @Test
    fun `C-01 sharing one image opens the review page`() {
        invest()
        h.launch(share(image()))
        h.see("核对页", review(1))
        h.see("认出的那一笔", row)
    }

    @Test
    fun `C-01 sharing three images lists all of them together`() {
        invest()
        h.launch(share(image(0), image(1), image(2)))
        h.see("核对页", review(3))
    }

    @Test
    fun `C-01 text share and a share without a stream open nothing`() {
        invest()
        for (intent in listOf(
            share(image(), type = "text/plain"),
            Intent(h.app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("image/png"),
        )) {
            h.launch(intent)
            h.see("投资账本总览", INVEST_OVERVIEW)
            settle()
            assertEquals(0, h.count(anyReview))
            close()
        }
    }

    // ---------- C-02 ----------

    private fun sharedInto(expected: Long) {
        h.launch(share(image()))
        h.see("核对页", review(1))
        assertEquals(expected, h.hub.current.value.id)
    }

    @Test
    fun `C-02 the current investment ledger is used`() {
        invest("甲", current = false)
        val b = invest("乙")
        sharedInto(b)
    }

    @Test
    fun `C-02 from a cashbook the last used investment ledger is used, also after a restart`() {
        invest("甲", current = false)
        val b = invest("乙")
        h.switchTo(1)
        close()
        h.files.stop(checkNotNull(h.container))
        h.start()
        sharedInto(b)
    }

    @Test
    fun `C-02 with no record the first investment ledger is used`() {
        val a = invest("甲", current = false)
        invest("乙", current = false)
        sharedInto(a)
    }

    @Test
    fun `C-02 without an investment ledger it says so and processes nothing`() {
        h.launch(share(image()))
        h.see("生活账本首页", ledgerButton("生活账本"))
        h.until("提示没有投资账本") { ShadowToast.getTextOfLatestToast()?.contains("投资账本") == true }
        settle()
        assertEquals(0, h.count(anyReview))
        assertEquals(1L, h.hub.current.value.id)
        assertEquals(0, scan.closed)
    }

    // ---------- C-03 ----------

    @Test
    fun `C-03 recreation and a relaunch from recents do not import again, a new share does`() {
        invest()
        val c = Robolectric.buildActivity(MainActivity::class.java, share(image())).setup()
        controller = c
        h.see("核对页", review(1))
        c.recreate()
        rule.waitForIdle()
        h.see("重建后还是这一批", review(1))
        assertEquals("只认过一次", 1, scan.closed)
        h.tap("返回", back)
        h.see("总览", INVEST_OVERVIEW)
        c.recreate()
        settle()
        assertEquals(0, h.count(anyReview))

        c.newIntent(share(image(3)))
        rule.waitForIdle()
        h.see("新分享的一批", review(2))
        assertEquals(2, scan.closed)
    }

    @Test
    fun `C-03 a share intent launched from recents is ignored`() {
        invest()
        h.launch(share(image()).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        h.see("总览", INVEST_OVERVIEW)
        settle()
        assertEquals(0, h.count(anyReview))
        assertEquals(0, scan.closed)
    }

    // ---------- 拍照和选图 ----------

    private class Request(val code: Int, val intent: Intent)

    private fun openEntry() {
        h.tap("＋", plusButton)
        h.see("记一笔页的拍照按钮", camera)
    }

    private fun startFor(button: String): Request {
        h.tap(button, tappable(button))
        var request: Request? = null
        val read = { a: Activity ->
            shadowOf(a).nextStartedActivityForResult?.let { request = Request(it.requestCode, it.intent) }
            Unit
        }
        controller?.let { read(it.get()) } ?: checkNotNull(h.scenario).onActivity { read(it) }
        assertNotNull("没有打开系统界面", request)
        return request!!
    }

    private fun deliver(request: Request, code: Int = Activity.RESULT_OK, data: Intent? = Intent()) {
        checkNotNull(h.scenario).onActivity { shadowOf(it).receiveResult(request.intent, code, data) }
        rule.waitForIdle()
    }

    /** 相机把照片写到了要求的位置。 */
    @Suppress("DEPRECATION")
    private fun takePhoto(request: Request, page: Int = 0): File {
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, request.intent.action)
        val output = checkNotNull(request.intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT))
        assertEquals("content", output.scheme)
        assertEquals("${h.app.packageName}.files", output.authority)
        return writeImage(File(cacheDir, checkNotNull(output.lastPathSegment)), page)
    }

    @Test
    fun `camera photo goes to the review page and the cached photo is deleted`() {
        invest()
        h.launch()
        openEntry()
        val request = startFor("拍照识别")
        takePhoto(request)
        deliver(request)
        h.see("核对页", review(1))
        h.until("缓存目录清空") { cached().isEmpty() }
    }

    @Test
    fun `picked images go to the same review page`() {
        invest()
        h.launch()
        openEntry()
        val request = startFor("选图片识别")
        deliver(request, data = Intent().setData(image(3)))
        h.see("核对页", review(2))
    }

    // ---------- C-04 ----------

    @Test
    fun `C-04 startup deletes files left by an earlier run`() {
        invest()
        writeImage(File(cacheDir, "stale.jpg"))
        h.launch()
        h.see("总览", INVEST_OVERVIEW)
        h.until("旧文件删掉") { cached().isEmpty() }
    }

    @Test
    fun `C-04 a pending camera photo survives process death, is processed and then deleted`() {
        invest()
        val first = Robolectric.buildActivity(MainActivity::class.java, Intent(h.app, MainActivity::class.java)).setup()
        controller = first
        h.see("总览", INVEST_OVERVIEW)
        openEntry()
        val request = startFor("拍照识别")
        val photo = takePhoto(request)
        writeImage(File(cacheDir, "stale.jpg"))
        val saved = Bundle()
        first.pause().stop().saveInstanceState(saved).destroy()
        h.files.stop(checkNotNull(h.container))
        h.start()

        val second = Robolectric.buildActivity(MainActivity::class.java, Intent(h.app, MainActivity::class.java))
            .create(saved)
        controller = second
        assertEquals(listOf(photo.name), cached())
        second.start().postCreate(saved).resume().visible()
        second.get().activityResultRegistry.dispatchResult(request.code, Activity.RESULT_OK, Intent())
        rule.waitForIdle()

        h.see("核对页", review(1))
        h.until("缓存目录清空") { cached().isEmpty() }
    }

    // ---------- C-05 / C-11 ----------

    @Test
    fun `C-05 an unreadable photo and a failing engine both leave the cache empty`() {
        invest()
        scan.failing += 1
        h.launch()
        openEntry()
        val broken = startFor("拍照识别")
        takePhoto(broken).writeBytes(ByteArray(10) { 7 })
        deliver(broken)
        h.see("读不出来的提示", hasText("读不出来", substring = true))
        h.until("缓存目录清空") { cached().isEmpty() }
        h.tap("返回", back)

        openEntry()
        val failing = startFor("拍照识别")
        takePhoto(failing, page = 1)
        deliver(failing)
        h.see("读不出来的提示", hasText("读不出来", substring = true))
        h.until("缓存目录清空") { cached().isEmpty() }
    }

    @Test
    fun `C-05 leaving while recognition is running leaves the cache empty`() {
        val release = CountDownLatch(1)
        val engine: ScanEngine = {
            object : ScanRecognizer {
                override fun recognize(image: app.tally.core.ocr.OcrImage) =
                    onePage.also { release.await(10, TimeUnit.SECONDS) }
            }
        }
        scanEngineOverride = engine
        invest()
        h.launch()
        openEntry()
        val request = startFor("拍照识别")
        takePhoto(request)
        deliver(request)
        try {
            h.see("识别中的页面", hasText("识别图片"))
            h.tap("返回", back)
            h.until("缓存目录清空") { cached().isEmpty() }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `C-11 cancelling the camera or the picker returns to the entry page with typed fields kept`() {
        invest()
        h.launch()
        openEntry()
        h.tap("7", tappable("7"))
        // 打过一个 7 以后，数量行上也是“7”：键盘上的那个排在后面
        rule.onAllNodes(tappable("7")).onLast().performClick()

        val shot = startFor("拍照识别")
        deliver(shot, Activity.RESULT_CANCELED, null)
        settle()
        h.see("还在记一笔页", camera)
        h.see("填过的数量还在", hasText("77", substring = true))
        assertEquals(emptyList<String>(), cached())

        val pick = startFor("选图片识别")
        deliver(pick, Activity.RESULT_CANCELED, null)
        settle()
        h.see("还在记一笔页", picker)
        h.see("填过的数量还在", hasText("77", substring = true))
        assertEquals(0, h.count(anyReview))
    }

    // ---------- C-06 ----------

    @Test
    fun `C-06 nothing about the photo ends up in a backup`() {
        invest()
        h.launch()
        openEntry()
        val request = startFor("拍照识别")
        val name = takePhoto(request).name
        deliver(request)
        h.see("核对页", review(1))
        val backup = runBlocking { h.hub.backupAll() }.toString()
        assertFalse(name in backup)
        assertFalse(cacheDir.path in backup)
    }

    // ---------- C-07 / C-08 ----------

    @Test
    fun `C-07 decoded size keeps the ratio, stays within the limit and is never upscaled`() {
        runBlocking {
            checkAll(500, Arb.int(1..12000), Arb.int(1..12000)) { w, height ->
                val (tw, th) = scanSize(w, height)
                assertTrue("$w x $height -> $tw x $th", maxOf(tw, th) <= SCAN_MAX_SIDE && tw in 1..w && th in 1..height)
                if (maxOf(w, height) <= SCAN_MAX_SIDE) {
                    assertEquals(w to height, tw to th)
                } else {
                    val scale = SCAN_MAX_SIDE.toDouble() / maxOf(w, height)
                    assertTrue("$w x $height -> $tw x $th", abs(tw - w * scale) <= 1 && abs(th - height * scale) <= 1)
                }
            }
        }
    }

    @Test
    fun `C-08 a rotated JPEG comes out upright with software pixels`() {
        val file = tmp.newFile("rotated.jpg")
        val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        for (x in 0 until 10) for (y in 0 until 10) bitmap.setPixel(x, y, Color.BLACK)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }

        val decoded = decodeScanImage(h.app.contentResolver, Uri.fromFile(file))

        assertEquals(20 to 40, decoded.width to decoded.height)
        assertTrue("角上的黑块转到右上", Color.red(decoded.getPixel(17, 3)) < 60)
        assertTrue("左上是白的", Color.red(decoded.getPixel(3, 3)) > 200)
        assertFalse(decoded.config == Bitmap.Config.HARDWARE)
    }

    @Test
    fun `C-08 a corrupt file is an error and a huge one is limited`() {
        val corrupt = tmp.newFile("corrupt.jpg").apply { writeBytes(ByteArray(10) { 7 }) }
        val error = runCatching { decodeScanImage(h.app.contentResolver, Uri.fromFile(corrupt)) }.exceptionOrNull()
        assertNotNull(error)

        val big = tmp.newFile("big.png")
        big.outputStream().use { Bitmap.createBitmap(8192, 100, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val decoded = decodeScanImage(h.app.contentResolver, Uri.fromFile(big))
        assertEquals(4096 to 50, decoded.width to decoded.height)
    }

    // ---------- C-09 / C-10 ----------

    private fun setPin() = runBlocking { h.hub.lockSettings.setPin("123456") }

    private fun assertOnlyLock() {
        h.see("锁屏", lockTitle)
        settle()
        assertEquals(0, h.count(anyReview))
        assertEquals(0, h.count(row))
    }

    @Test
    fun `C-09 a share while locked shows nothing until unlocked`() {
        invest()
        setPin()
        h.launch(share(image()))
        assertOnlyLock()
        assertEquals("锁着时不识别", 0, scan.closed)
        h.enterPin("123456")
        h.see("解锁后才出现", review(1))
        assertEquals(1, scan.closed)
    }

    @Test
    fun `C-09 a share to an open app that has timed out locks first`() {
        invest()
        setPin()
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(h.app, MainActivity::class.java)).setup()
        controller = c
        h.see("锁屏", lockTitle)
        h.enterPin("123456")
        h.see("总览", INVEST_OVERVIEW)

        c.pause().stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        h.files.now += 61_000
        c.restart()
        c.newIntent(share(image()))
        c.resume()
        rule.waitForIdle()

        assertOnlyLock()
        h.enterPin("123456")
        h.see("解锁后才出现", review(1))
    }

    private fun cameraAfterTimeout(resultFirst: Boolean) {
        invest()
        setPin()
        val s: ActivityScenario<MainActivity> = h.launch()
        h.see("锁屏", lockTitle)
        h.enterPin("123456")
        openEntry()
        val request = startFor("拍照识别")
        takePhoto(request)

        s.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        h.files.now += 61_000
        if (resultFirst) deliver(request)
        s.moveToState(Lifecycle.State.RESUMED)
        h.see("锁屏", lockTitle)
        if (!resultFirst) deliver(request)

        assertOnlyLock()
        assertEquals(0, h.count(camera))
        h.enterPin("123456")
        h.see("解锁后是照片认出的内容", review(1))
    }

    @Test
    fun `C-10 a camera result after 61 s is handled once unlocked`() = cameraAfterTimeout(resultFirst = false)

    @Test
    fun `C-10 a camera result before the app is foreground again also waits`() = cameraAfterTimeout(resultFirst = true)

    // ---------- C-12 / C-13 ----------

    @Test
    fun `C-12 the two buttons are on a new entry only`() {
        val id = invest()
        val day = UiFixture.at(2026, 12, 5, 12, 0)
        h.on(id) { l ->
            val p = okId(l.invest.createPortfolio("组合A", app.tally.core.invest.InvestCurrency.CNY))
            val security = okId(l.invest.createSecurity(p, "示例ETF", "159000"))
            l.invest.saveTrade(app.tally.core.invest.TradeDraft(app.tally.core.invest.TradeType.BUY, security, "100", "2", "", day))
        }
        h.launch()
        openEntry()
        assertEquals(1, h.count(picker))
        h.tap("返回", back)

        h.tap("流水", tappable("流水"))
        h.tap("那笔交易", hasText("示例ETF", substring = true))
        h.see("修改页", tappable("删除"))
        assertEquals(0, h.count(camera))
        assertEquals(0, h.count(picker))
    }

    @Test
    fun `C-13 the manifest has a private file provider, image share filters and no camera or internet permission`() {
        val pm = h.app.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(h.app.packageName, PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS)
        val provider = info.providers?.firstOrNull { it.authority == "${h.app.packageName}.files" }
        assertNotNull("没有 FileProvider", provider)
        assertFalse(provider!!.exported)
        assertTrue(provider.grantUriPermissions)

        val permissions = info.requestedPermissions.orEmpty().toList()
        assertFalse("android.permission.CAMERA" in permissions)
        assertFalse("android.permission.INTERNET" in permissions)

        val main = ComponentName(h.app, MainActivity::class.java)
        fun handles(action: String, type: String): Boolean =
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(Intent(action).setType(type).addCategory(Intent.CATEGORY_DEFAULT), 0)
                .any { it.activityInfo.name == main.className }
        assertTrue(handles(Intent.ACTION_SEND, "image/png"))
        assertTrue(handles(Intent.ACTION_SEND_MULTIPLE, "image/jpeg"))
        assertFalse(handles(Intent.ACTION_SEND, "text/plain"))
        assertNull(pm.resolveActivity(Intent(Intent.ACTION_VIEW).setType("image/png"), 0))
    }

    // ---------- F20-24：记一笔页已选标的 ----------

    private val applied = hasText("买 示例简称", substring = true)
    private val onImage = hasText("图上写的是 示例ETF", substring = true)

    /** 账本里建人民币组合和标的“示例简称”，返回标的 id。 */
    private fun withSecurity(ledger: Long, name: String = "示例简称"): Long = h.on(ledger) { l ->
        val p = okId(l.invest.createPortfolio("组合A", app.tally.core.invest.InvestCurrency.CNY))
        okId(l.invest.createSecurity(p, name, "510000"))
    }

    private fun select() = h.tap("选中标的", tappable("示例简称"))

    private fun assertApplied() {
        h.see("核对页", review(1))
        h.see("记到选中的标的", applied)
        h.see("标出图上写法", onImage)
    }

    private fun assertNotApplied() {
        h.see("核对页", review(1))
        h.see("按图上的", row)
        assertEquals(0, h.count(applied))
        assertEquals(0, h.count(hasText("图上写的是", substring = true)))
    }

    private fun build(intent: Intent = Intent(h.app, MainActivity::class.java)): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java, intent).setup().also { controller = it }

    private fun answer(c: ActivityController<MainActivity>, request: Request, code: Int = Activity.RESULT_OK, data: Intent? = Intent()) {
        shadowOf(c.get()).receiveResult(request.intent, code, data)
        rule.waitForIdle()
    }

    /** 进程被系统收掉再回来；[between] 在重开账本之后、界面重建之前做。 */
    private fun processDeath(c: ActivityController<MainActivity>, between: () -> Unit = {}): ActivityController<MainActivity> {
        val saved = Bundle()
        c.pause().stop().saveInstanceState(saved).destroy()
        h.files.stop(checkNotNull(h.container))
        h.start()
        between()
        val next = Robolectric.buildActivity(MainActivity::class.java, Intent(h.app, MainActivity::class.java)).create(saved)
        controller = next
        next.start().postCreate(saved).resume().visible()
        return next
    }

    private fun dispatch(c: ActivityController<MainActivity>, request: Request, data: Intent = Intent()) {
        c.get().activityResultRegistry.dispatchResult(request.code, Activity.RESULT_OK, data)
        rule.waitForIdle()
    }

    private fun picked(page: Int = 0) = Intent().setData(image(page))

    @Test
    fun `E1 a photo is recorded to the selected security`() {
        withSecurity(invest())
        h.launch()
        openEntry()
        select()
        val request = startFor("拍照识别")
        takePhoto(request)
        deliver(request)
        assertApplied()
    }

    @Test
    fun `E2 picked images are recorded to the selected security`() {
        withSecurity(invest())
        h.launch()
        openEntry()
        select()
        deliver(startFor("选图片识别"), data = picked())
        assertApplied()
    }

    @Test
    fun `E3 the selection survives process death while the camera is open`() {
        withSecurity(invest())
        val first = build()
        openEntry()
        select()
        val request = startFor("拍照识别")
        takePhoto(request)
        dispatch(processDeath(first), request)
        assertApplied()
    }

    @Test
    fun `E3 the selection survives process death while the picker is open`() {
        withSecurity(invest())
        val first = build()
        openEntry()
        select()
        val request = startFor("选图片识别")
        dispatch(processDeath(first), request, picked())
        assertApplied()
    }

    @Test
    fun `E4 without a selection the image wording is used`() {
        withSecurity(invest())
        h.launch()
        openEntry()
        val request = startFor("拍照识别")
        takePhoto(request)
        deliver(request)
        assertNotApplied()
    }

    @Test
    fun `E5 changing the portfolio drops the selection`() {
        val id = invest()
        withSecurity(id)
        h.on(id) { l -> okId(l.invest.createPortfolio("第二组合", app.tally.core.invest.InvestCurrency.CNY)) }
        h.launch()
        openEntry()
        fun portfolio(name: String) {
            h.tap("组合按钮", hasTestTag(INVEST_PORTFOLIO_CHIP_TAG))
            h.tap(name, hasTestTag(INVEST_PORTFOLIO_OPTION_TAG) and hasText(name, substring = true))
        }
        // 新记一笔默认停在哪个组合都行：先切到标的所在组合再选
        portfolio("组合A")
        select()
        portfolio("第二组合")
        portfolio("组合A")
        val request = startFor("拍照识别")
        takePhoto(request)
        deliver(request)
        assertNotApplied()
    }

    private fun cancelThenShare(button: String) {
        withSecurity(invest())
        val c = build()
        openEntry()
        select()
        answer(c, startFor(button), Activity.RESULT_CANCELED, null)
        c.newIntent(share(image()))
        rule.waitForIdle()
        assertNotApplied()
    }

    @Test
    fun `E6 a cancelled camera does not leak into a share`() = cancelThenShare("拍照识别")

    @Test
    fun `E6 a cancelled picker does not leak into a share`() = cancelThenShare("选图片识别")

    @Test
    fun `E7 a used selection does not leak into a share or a later picker`() {
        withSecurity(invest())
        val c = build()
        openEntry()
        select()
        val request = startFor("拍照识别")
        takePhoto(request)
        answer(c, request)
        assertApplied()
        h.tap("返回", back)
        h.see("总览", INVEST_OVERVIEW)

        c.newIntent(share(image()))
        rule.waitForIdle()
        assertNotApplied()
        h.tap("返回", back)

        openEntry()
        answer(c, startFor("选图片识别"), data = picked())
        assertNotApplied()
    }

    @Test
    fun `E8 a result under another ledger never records to that ledger's security`() {
        val b = invest("乙", current = false)
        val other = withSecurity(b, "别本标的")
        val a = invest("甲")
        assertEquals(other, withSecurity(a))
        val first = build()
        openEntry()
        select()
        val request = startFor("选图片识别")
        dispatch(processDeath(first) { h.switchTo(b) }, request, picked())
        settle()
        assertEquals(0, h.count(hasText("买 别本标的", substring = true)))
    }

    private fun saveAndCheck(ledger: Long, security: Long) {
        h.tap("保存", hasTestTag(INVEST_SCAN_SAVE_TAG))
        h.see("总览", INVEST_OVERVIEW)
        assertEquals(listOf(security), h.on(ledger) { l -> l.invest.scanLibrary().trades.map { it.securityId } })
    }

    @Test
    fun `G4 the selection still applies after process death on the review page from the picker`() {
        val id = invest()
        val security = withSecurity(id)
        val first = build()
        openEntry()
        select()
        answer(first, startFor("选图片识别"), data = picked())
        assertApplied()
        processDeath(first)
        assertApplied()
        saveAndCheck(id, security)
    }

    // 拍的照片认完就删，核对页重建后本来就读不到了；这里在结果收到、还没认完时收掉进程
    @Test
    fun `G4 the selection still applies after process death while the photo is being read`() {
        val id = invest()
        val security = withSecurity(id)
        val release = CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val engine: ScanEngine = {
            object : ScanRecognizer {
                override fun recognize(image: app.tally.core.ocr.OcrImage) =
                    onePage.also { if (calls.getAndIncrement() == 0) release.await(10, TimeUnit.SECONDS) }
            }
        }
        scanEngineOverride = engine
        val first = build()
        openEntry()
        select()
        val request = startFor("拍照识别")
        takePhoto(request)
        answer(first, request)
        try {
            h.see("识别中的页面", hasText("识别图片"))
            processDeath(first)
            assertApplied()
            saveAndCheck(id, security)
        } finally {
            release.countDown()
        }
    }

    private fun cancelThenWithoutSelection(button: String) {
        withSecurity(invest())
        val c = build()
        openEntry()
        select()
        answer(c, startFor(button), Activity.RESULT_CANCELED, null)
        h.tap("返回", back)
        openEntry()
        val request = startFor(button)
        if (button == "拍照识别") {
            takePhoto(request)
            answer(c, request)
        } else {
            answer(c, request, data = picked())
        }
        assertNotApplied()
    }

    @Test
    fun `G5 a cancelled camera selection does not come back`() = cancelThenWithoutSelection("拍照识别")

    @Test
    fun `G5 a cancelled picker selection does not come back`() = cancelThenWithoutSelection("选图片识别")
}
