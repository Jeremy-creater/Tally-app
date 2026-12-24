package app.tally.notify

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerRef
import app.tally.core.ledger.LedgerType
import app.tally.core.ledger.TargetLedger
import app.tally.data.meta.LedgerCreateResult
import app.tally.data.meta.MetaDatabase
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerHub
import app.tally.ui.AppContainer
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/**
 * 通知进来记到“自动记账和小部件记到”的那本（M6-10.01～10.05，决策 1、F）：不管当前是哪本，
 * 收到付款的账本永远是 TargetLedger.resolve(存下的目标, 登记表)，由那本自己的自动记账开关决定记不记；
 * 一本收支账本都没有时哪里都不写，监听服务照常活着。真文件、真监听服务（系统投递是假的），全部假数据。
 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class TargetLedgerIntakeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private lateinit var service: PaymentNotificationListener
    private var container: AppContainer? = null
    private var postId = 0

    @Before
    fun setUp() {
        files.cleanUp()
        service = Robolectric.buildService(PaymentNotificationListener::class.java).create().get()
    }

    @After
    fun tearDown() {
        container?.let { c -> runBlocking { c.notificationIntake.awaitIdle() } }
        files.cleanUp()
    }

    private fun start(): LedgerHub = files.start().also { container = it }.hub

    private suspend fun create(hub: LedgerHub, name: String, type: LedgerType = LedgerType.CASHBOOK): Long =
        (hub.create(type, name) as LedgerCreateResult.Created).id

    private suspend fun autoOn(hub: LedgerHub, id: Long) {
        checkNotNull(hub.withLedger(id) { it.notifications.setEnabled(true) }) { "ledger $id not obtainable" }
    }

    /** 通过监听服务投一条微信付款通知（金额 [cents] 分），等它处理完。 */
    private suspend fun pay(cents: Long) {
        val text = "已支付¥${cents / 100}.${"%02d".format(cents % 100)}"
        service.onNotificationPosted(posted(WECHAT, notification("微信支付", text, files.now), id = ++postId))
        checkNotNull(container).notificationIntake.awaitIdle()
    }

    /** 账本文件里记下的金额：待确认 + 已记账（分，排序）。文件不在就是空的。 */
    private fun amounts(file: String): List<Long> = if (!files.exists(file)) emptyList() else files.raw(file) { db ->
        db.rawQuery("SELECT cents FROM pending_payment UNION ALL SELECT cnyCents FROM entry", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }.sorted()
    }

    private fun file(id: Long) = LedgerHub.fileName(id)

    @Test
    fun `M6-10_01 a payment lands in the target ledger, not the current one`() = runBlocking {
        val hub = start()
        val b = create(hub, "旅行")
        autoOn(hub, b)
        checkNotNull(hub.registry).setTarget(b)
        assertEquals(1L, hub.current.value.id)

        pay(1200)

        assertEquals(listOf(1200L), amounts(file(b)))
        assertEquals(emptyList<Long>(), amounts(file(1)))
    }

    @Test
    fun `M6-10_02 a deleted or investment target falls back to the first cashbook`() = runBlocking {
        val hub = start()
        val travel = create(hub, "旅行")
        val invest = create(hub, "股票", LedgerType.INVESTMENT)
        assertEquals(listOf(2L, 3L), listOf(travel, invest))
        assertTrue(hub.move(invest, 0))
        assertTrue(hub.move(1, 2))
        assertEquals(listOf(3L, 2L, 1L), files.ledgerIds())
        autoOn(hub, travel)
        // 投资账本的开关就算开着也不该收
        autoOn(hub, invest)
        val registry = checkNotNull(hub.registry)

        registry.setTarget(invest)
        pay(301)
        registry.setTarget(9)
        pay(902)

        assertEquals(listOf(301L, 902L), amounts(file(travel)))
        assertEquals(emptyList<Long>(), amounts(file(invest)))
        assertEquals(emptyList<Long>(), amounts(file(1)))
    }

    @Test
    fun `M6-10_03 with no cashbook auto-record pauses without crashing and resumes later`() = runBlocking {
        val hub = start()
        val invest = create(hub, "股票", LedgerType.INVESTMENT)
        autoOn(hub, invest)
        autoOn(hub, 1)
        hub.delete(1)
        assertEquals(listOf(invest), files.ledgerIds())

        pay(500)
        assertEquals(emptyList<Long>(), amounts(file(invest)))
        assertEquals(false, files.exists(file(1)))

        val cash = create(hub, "旅行")
        autoOn(hub, cash)
        pay(700)

        assertEquals(listOf(700L), amounts(file(cash)))
        assertEquals(emptyList<Long>(), amounts(file(invest)))
    }

    @Test
    fun `M6-10_04 changing the target takes effect on the next notification`() = runBlocking {
        val hub = start()
        val b = create(hub, "旅行")
        autoOn(hub, 1)
        autoOn(hub, b)
        assertTrue(hub.setTarget(1))

        pay(1100)
        assertTrue(hub.setTarget(b))
        assertEquals("2", files.setting(MetaDatabase.FILE_NAME, "target.ledgerId"))
        pay(2200)

        assertEquals(listOf(1100L), amounts(file(1)))
        assertEquals(listOf(2200L), amounts(file(b)))
    }

    /** 一次随机的账本布局：[types] 是生活账本之后新建的账本，[dropFirst] 删不删生活账本，[stored] 选哪种目标。 */
    private data class Layout(val types: List<LedgerType>, val dropFirst: Boolean, val moves: List<Int>, val stored: Int)

    private val layouts = Arb.bind(
        Arb.list(Arb.enum<LedgerType>(), 0..3),
        Arb.boolean(),
        Arb.list(Arb.int(0..9), 0..3),
        Arb.int(0..9),
    ) { types, drop, moves, stored -> Layout(types, drop, moves, stored) }

    @Test
    fun `M6-10_05 the receiving ledger always equals TargetLedger resolve over generated registries`() = runBlocking {
        var round = 0
        checkAll(PropTestConfig(iterations = 8), layouts) { layout ->
            round++
            files.cleanUp()
            val hub = start()
            val created = layout.types.mapIndexed { i, type -> create(hub, "账本$i", type) }
            if (layout.dropFirst && created.isNotEmpty()) hub.delete(1)
            for ((i, m) in layout.moves.withIndex()) {
                val ids = hub.ledgers().map { it.id }
                hub.move(ids[m % ids.size], (m + i) % ids.size)
            }
            val ledgers = hub.ledgers()
            for (l in ledgers) if (l.type == LedgerType.CASHBOOK) autoOn(hub, l.id)
            // 存下的目标：0～1 没存过，2～3 一本不存在的，其余随机一本现有的
            val stored: Long? = when (layout.stored) {
                0, 1 -> null
                2, 3 -> 99L
                else -> ledgers[layout.stored % ledgers.size].id
            }
            if (stored != null) checkNotNull(hub.registry).setTarget(stored)
            val cents = 1000L + round

            pay(cents)

            val expected = setOfNotNull(TargetLedger.resolve(stored, ledgers.map { LedgerRef(it.id, it.type, it.sortOrder) }))
            val received = ledgers.filter { cents in amounts(file(it.id)) }.map { it.id }.toSet()
            assertEquals("layout $layout, stored $stored", expected, received)
        }
        Unit
    }
}
