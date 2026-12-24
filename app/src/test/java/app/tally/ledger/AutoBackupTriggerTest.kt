package app.tally.ledger

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackup
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.AutoBackupError
import app.tally.core.backup.AutoBackupFailure
import app.tally.core.backup.AutoBackupRules
import app.tally.core.ledger.LedgerType
import app.tally.data.AppBackupFiles
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import app.tally.ui.backup.AppBackupViewModel
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * F21-10、F21-11：什么时候自动备份——每次打开、回到前台都试一次（今天备过就不再写），
 * 正在恢复时不备份也不算失败，几次同时触发只写一次，不占住手动备份的按钮。
 * 真 hub、真 meta.db、真的 [AppBackupViewModel]；文件夹用临时目录代替（[TempDirAutoBackupFolder]）。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class AutoBackupTriggerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val temps = mutableListOf<File>()
    private val store = ViewModelStore()

    @Before
    fun clean() {
        files.cleanUp()
        files.now = NINE_AM
    }

    @After
    fun tearDown() {
        store.clear()
        files.cleanUp()
        temps.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File = Files.createTempDirectory("tally-trigger").toFile().also { temps += it }

    private fun fake(): TempDirAutoBackupFolder = TempDirAutoBackupFolder(tempDir())

    /** 生活账本 1 笔、投资账本一本（不是当前账本）。[auto] 为真时开着自动备份。 */
    private fun seeded(auto: Boolean = true): AppContainer = runBlocking {
        val c = files.start()
        addEntry(c.hub.book(1), 3000, "假午饭")
        val invest = created(c.hub.create(LedgerType.INVESTMENT, "投资"))
        seedInvest(c.hub.book(invest), "甲")
        if (auto) c.hub.setAutoFolder(URI_A)
        c
    }

    private fun manualFiles(c: AppContainer) = AppBackupFiles(c.hub, app.contentResolver) { File(it.path!!).delete() }

    private fun vm(c: AppContainer, folder: TempDirAutoBackupFolder): AppBackupViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AppBackupViewModel(c.hub, manualFiles(c)) { uri -> check(uri == URI_A) { "unexpected folder $uri" }; folder } as T
        }
        return ViewModelProvider(store, factory)[AppBackupViewModel::class.java]
    }

    /** 触发一次并等这次（或正在进行的那次）真正做完，不只是主线程空闲。 */
    private fun trigger(vm: AppBackupViewModel) = runBlocking { withTimeout(20_000) { vm.autoBackupIfDue().join() } }

    /** 让主线程一直跑，直到 [condition] 成立（ViewModel 的恢复、读文件在主线程上接着做）。 */
    private fun mainUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!condition()) {
            assertTrue("等不到：$what", System.currentTimeMillis() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun settings(c: AppContainer) = runBlocking { c.hub.autoBackupSettings() }

    private fun name(day: Int) = AutoBackupRules.fileName(LocalDate.of(2026, 12, day))

    private fun TempDirAutoBackupFolder.snapshot(): List<Triple<String, List<Byte>, Long>> =
        dir.listFiles().orEmpty().sortedBy { it.name }.map { Triple(it.name, it.readBytes().toList(), it.lastModified()) }

    // 7.1：新的一天写一份；同一天再触发不写（内容、修改时间、自动备份时间都不变）；第二天再写一份
    @Test
    fun `7_1 writes on a new day, not again the same day, and again the next day`() {
        val c = seeded()
        val folder = fake()
        val vm = vm(c, folder)

        trigger(vm)
        assertEquals(listOf(name(21)), folder.names())
        assertEquals(NINE_AM, settings(c).lastAt)
        assertEquals(1, folder.writeLog.size)
        val first = folder.snapshot()

        files.now = UiFixture.at(2026, 12, 21, 22, 0)
        trigger(vm)
        assertEquals(first, folder.snapshot())
        assertEquals(NINE_AM, settings(c).lastAt)
        assertEquals(1, folder.writeLog.size)

        val nextDay = UiFixture.at(2026, 12, 22, 8, 0)
        files.now = nextDay
        trigger(vm)
        assertEquals(listOf(name(21), name(22)), folder.names())
        assertEquals(nextDay, settings(c).lastAt)
        assertEquals(2, folder.writeLog.size)
    }

    // 7.2：几次触发同时来（写文件时卡住一会儿）：每轮只写一次、一个文件、没有“(1)”，自动备份时间记一次
    @Test
    fun `7_2 overlapping triggers write exactly once`() {
        val c = seeded()
        val folder = fake()
        val vm = vm(c, folder)
        val random = Random(20261221)
        repeat(10) { round ->
            folder.dir.listFiles().orEmpty().forEach { it.delete() }
            folder.writeLog.clear()
            runBlocking { c.hub.setAutoFolder(URI_A) } // 清掉上次自动备份时间
            val gate = CountDownLatch(1)
            folder.duringWrite = { gate.await(10, TimeUnit.SECONDS) }
            val count = random.nextInt(2, 9)

            val jobs: List<Job> = runBlocking { (1..count).map { async(Dispatchers.Default) { vm.autoBackupIfDue() } }.awaitAll() }
            // 随机晚一点放行：有的触发赶在写之前，有的在写的途中
            Thread.sleep(random.nextLong(0, 40))
            gate.countDown()
            runBlocking { withTimeout(20_000) { jobs.joinAll() } }
            trigger(vm) // 再来一次：今天已经备过，不该再写

            val label = "round $round, $count triggers"
            assertEquals(label, listOf(name(21)), folder.writeLog)
            assertEquals(label, listOf(name(21)), folder.names())
            val s = settings(c)
            assertEquals(label, NINE_AM, s.lastAt)
            assertNull(label, s.error)
        }
    }

    // 7.3b：经 ViewModel 恢复（state.restoring 为真）时触发：不写、不记失败；恢复完也不会自己补写；再触发才写，写的是恢复后的内容
    @Test
    fun `7_3b a trigger during a restore writes nothing and is not a failure`() {
        val c = seeded()
        val folder = fake()
        val vm = vm(c, folder)
        val original = runBlocking { c.hub.backup() }
        val incoming: AppBackup = original.copy(ledgers = original.ledgers.map { it.copy(name = "恢复来的${it.name}") })
        val file = File(tempDir(), "incoming.json")
        file.writeText(checkNotNull(runBlocking { AppBackupFiles.encodeChecked(incoming) }), Charsets.UTF_8)

        vm.readBackup(Uri.fromFile(file))
        mainUntil("确认恢复框") { vm.state.value.pending != null }
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        c.hub.restoreHook = { if (it == RestoreStage.RowsStaged) { reached.complete(Unit); release.await() } }
        vm.confirmRestore()
        mainUntil("恢复停在暂存那一步") { reached.isCompleted }
        assertTrue(vm.state.value.restoring)

        trigger(vm)
        assertEquals(emptyList<String>(), folder.writeLog)
        assertEquals(emptyList<String>(), folder.names())
        assertNull(settings(c).error)
        assertNull(settings(c).lastAt)

        release.complete(Unit)
        mainUntil("恢复做完") { !vm.state.value.restoring }
        c.hub.restoreHook = null
        assertEquals("已恢复 2 本账本", vm.state.value.result)
        // 恢复完不会自己补一份：要等下一次触发
        mainUntil("主线程空闲") { true }
        assertEquals(emptyList<String>(), folder.writeLog)
        assertNull(settings(c).lastAt)
        assertNull(settings(c).error)

        trigger(vm)
        assertEquals(listOf(name(21)), folder.writeLog)
        val decoded = AppBackupCodec.decode(folder.file(name(21)).readText(Charsets.UTF_8))
        assertTrue("decoded: $decoded", decoded is AppBackupDecodeResult.Full)
        assertEquals(incoming.ledgers.map { it.name }, (decoded as AppBackupDecodeResult.Full).backup.ledgers.map { it.name })
        assertEquals(NINE_AM, settings(c).lastAt)
    }

    // 7.4：没开自动备份：触发几次都不写文件、不开账本（账本文件的大小、修改时间、旁边的 -wal/-journal 都不变）
    @Test
    fun `7_4 off means no file and no ledger is opened`() {
        val c = seeded(auto = false)
        runBlocking { withTimeout(10_000) { c.hub.automation?.awaitIdle() } }
        val folder = fake()
        val vm = vm(c, folder)
        val dbDir = files.databases()
        fun ledgerState() = dbDir.listFiles().orEmpty().filter { it.name.startsWith("ledger_") }.sortedBy { it.name }
            .map { Triple(it.name, it.length(), it.lastModified()) }
        val before = ledgerState()
        assertTrue("应有账本文件", before.any { it.first.endsWith(".db") })

        repeat(3) { trigger(vm) }

        assertEquals(before, ledgerState())
        assertEquals(emptyList<String>(), folder.writeLog)
        assertEquals(emptyList<String>(), folder.names())
        val stray = (temps + dbDir).flatMap { root -> root.walk().filter { it.name.startsWith("tally-auto") }.toList() }
        assertEquals(emptyList<File>(), stray)
        assertNull(settings(c).error)
    }

    // 7.5：自动备份进行中，手动按钮照样能用（不设 busy）；做完后“上次备份”直接更新，首页提醒随之消失
    @Test
    fun `7_5 auto backup does not set busy and updates the last backup time`() {
        val c = seeded()
        files.now = NINE_AM - 8 * DAY
        runBlocking { c.hub.markBackedUp() }
        files.now = NINE_AM
        val folder = fake()
        val vm = vm(c, folder)
        vm.refreshLastBackup()
        mainUntil("读到上次备份") { vm.state.value.lastBackupRead }
        assertEquals(NINE_AM - 8 * DAY, vm.state.value.lastBackupAt)
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        folder.duringWrite = { entered.countDown(); gate.await(10, TimeUnit.SECONDS) }

        val job = vm.autoBackupIfDue()
        assertTrue("应开始写文件", entered.await(10, TimeUnit.SECONDS))
        assertFalse("自动备份不该占住按钮", vm.state.value.busy)
        gate.countDown()
        runBlocking { withTimeout(20_000) { job.join() } }

        assertFalse(vm.state.value.busy)
        assertEquals(NINE_AM, vm.state.value.lastBackupAt)
        assertTrue(vm.state.value.lastBackupRead)
    }

    // 7.6：失败（文件夹授权被收回）记下原因、不动“上次备份”；下一次触发重试成功，失败原因清掉
    @Test
    fun `7_6 a failure is recorded and the next trigger retries`() {
        val c = seeded()
        val folder = fake()
        folder.failCreate = {
            folder.failCreate = null
            SecurityException("permission revoked")
        }
        val vm = vm(c, folder)

        trigger(vm)
        val failed = settings(c)
        assertEquals(AutoBackupError(NINE_AM, AutoBackupFailure.Folder), failed.error)
        assertNull(failed.lastAt)
        assertNull(vm.state.value.lastBackupAt)
        assertEquals(emptyList<String>(), folder.names())

        val later = NINE_AM + 5 * 60_000
        files.now = later
        trigger(vm)
        val ok = settings(c)
        assertEquals(listOf(name(21)), folder.names())
        assertNull(ok.error)
        assertEquals(later, ok.lastAt)
        assertEquals(later, vm.state.value.lastBackupAt)
    }

    companion object {
        const val URI_A = "content://com.example.docs/tree/primary%3ATrigger"
        const val DAY = 24 * 3600_000L
        val NINE_AM = UiFixture.at(2026, 12, 21, 9, 0)
    }
}
