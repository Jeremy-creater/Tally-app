package app.tally.notify

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerType
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerHub
import app.tally.ui.AppContainer
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLog

/** 读到的页面记到“自动记账和小部件记到”的那本。真文件、假节点树，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class ScreenTargetIntakeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private var container: AppContainer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var root: ScreenNode? = null
    private var broken = false

    @Before
    fun setUp() = files.cleanUp()

    @After
    fun tearDown() {
        scope.cancel()
        files.cleanUp()
    }

    private fun start(): LedgerHub = files.start().also { container = it }.hub

    private fun watcher(hub: LedgerHub) = ScreenWatcher(
        scope,
        root = { if (broken) throw IllegalStateException("假的读屏失败 ¥12.50") else root },
        enabled = { hub.targetIntake.screenEnabled() },
        deliver = { pkg, nodes -> hub.targetIntake.handleScreen(pkg, nodes, ZoneId.of("Asia/Shanghai")) },
    )

    private fun see(watcher: ScreenWatcher, amount: String) = runBlocking {
        root = page(ALIPAY, "支付成功", "示例咖啡", "¥$amount")
        watcher.onEvent(ALIPAY)
        watcher.awaitIdle()
    }

    private suspend fun create(hub: LedgerHub, name: String): Long =
        (hub.create(LedgerType.CASHBOOK, name) as LedgerCreateResult.Created).id

    private suspend fun screenOn(hub: LedgerHub, id: Long, on: Boolean = true) {
        checkNotNull(hub.withLedger(id) { it.notifications.setScreenEnabled(on) })
    }

    private fun amounts(id: Long): List<Long> {
        val file = LedgerHub.fileName(id)
        if (!files.exists(file)) return emptyList()
        return files.raw(file) { db ->
            db.rawQuery("SELECT cents FROM pending_payment UNION ALL SELECT cnyCents FROM entry", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getLong(0)) }
            }.sorted()
        }
    }

    @Test
    fun `A-06 the page is recorded in the target ledger with the app locked`() = runBlocking {
        val hub = start()
        val b = create(hub, "旅行")
        screenOn(hub, b)
        hub.setTarget(b)
        hub.lockSettings.setPin("123456")
        assertEquals(1L, hub.current.value.id)
        val watcher = watcher(hub)

        see(watcher, "12.50")

        assertEquals(listOf(1250L), amounts(b))
        assertEquals(emptyList<Long>(), amounts(1))
        assertEquals(1, hub.targetIntake.changes.value)
    }

    @Test
    fun `A-06 only the target ledger's switch counts`() = runBlocking {
        val hub = start()
        val b = create(hub, "旅行")
        screenOn(hub, 1)
        hub.setTarget(b)
        val watcher = watcher(hub)

        see(watcher, "12.50")

        assertEquals(emptyList<Long>(), amounts(b))
        assertEquals(emptyList<Long>(), amounts(1))
        assertEquals(0, hub.targetIntake.changes.value)

        // 同一套东西，目标换成开着的那本就记得下
        hub.setTarget(1)
        see(watcher, "7.00")
        assertEquals(listOf(700L), amounts(1))
    }

    @Test
    fun `A-07 failures are contained and nothing from the screen is logged`() = runBlocking {
        val hub = start()
        val damaged = create(hub, "坏账本")
        val good = create(hub, "好账本")
        screenOn(hub, good)
        hub.close()
        files.path(LedgerHub.fileName(damaged)).writeText("这不是数据库".repeat(200))
        val reopened = start()
        reopened.setTarget(damaged)
        val watcher = watcher(reopened)
        ShadowLog.clear()

        see(watcher, "12.50")
        reopened.setTarget(good)
        root = null
        watcher.onEvent(ALIPAY)
        watcher.awaitIdle()
        broken = true
        see(watcher, "12.50")
        broken = false
        assertEquals(emptyList<Long>(), amounts(good))

        see(watcher, "12.50")

        assertEquals(listOf(1250L), amounts(good))
        val logged = ShadowLog.getLogs().joinToString("\n") { "${it.msg} ${it.throwable?.message.orEmpty()}" }
        listOf("示例咖啡", "12.50", "支付成功").forEach { assertEquals("$it logged", false, it in logged) }
    }

    @Test
    fun `A-07 with no cashbook nothing is read and nothing crashes`() = runBlocking {
        val hub = start()
        val invest = (hub.create(LedgerType.INVESTMENT, "股票") as LedgerCreateResult.Created).id
        screenOn(hub, invest)
        screenOn(hub, 1)
        hub.delete(1)
        val watcher = watcher(hub)
        val node = UntouchableNode(ALIPAY)
        root = node
        watcher.onEvent(ALIPAY)
        watcher.awaitIdle()
        assertEquals(0, node.reads)
        assertEquals(emptyList<Long>(), amounts(invest))

        val cash = create(hub, "旅行")
        screenOn(hub, cash)
        see(watcher, "12.50")
        assertEquals(listOf(1250L), amounts(cash))
    }
}
