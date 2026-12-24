package app.tally.ledger

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackup
import app.tally.core.entry.EntryType
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.PriceToSave
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.data.Confirmation
import app.tally.data.IngestResult
import app.tally.data.insertRule
import app.tally.data.entryDays
import app.tally.data.invest.MarketResult
import app.tally.data.invest.PortfolioResult
import app.tally.data.invest.SecurityResult
import app.tally.data.invest.at
import app.tally.data.invest.draft
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.notify.WECHAT
import app.tally.notify.notification
import app.tally.notify.posted
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.time.LocalDateTime
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 恢复和别的操作同时进行；随机状态的往返；生产接线（M8 WI-7，7.34～7.40、A6）。 */
@RunWith(AndroidJUnit4::class)
class HubRestoreConcurrencyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val defaultOpen = AppContainer.openHub

    @Before
    fun setUp() {
        files.cleanUp()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        AppContainer.openHub = defaultOpen
        files.cleanUp()
    }

    private fun name(id: Long) = LedgerHub.fileName(id)

    private fun amounts(id: Long): List<Long> =
        files.rows(name(id), "SELECT cents FROM pending_payment UNION ALL SELECT cnyCents FROM entry").map { it.toLong() }

    @Test
    fun `7_34 A6 a notification during the restore waits and lands once in the new target`() = timed(180_000) {
        val c = files.start()
        seedM4(c)
        val backup = c.hub.backup()
        PRE_COMMIT.forEachIndexed { i, stage ->
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            c.hub.restoreHook = { if (it == stage) { reached.complete(Unit); release.await() } }
            val restoring = async(Dispatchers.Default) { c.hub.restoreAll(backup) }
            withTimeout(20_000) { reached.await() }
            val cents = 7000L + i
            val ingesting = async(Dispatchers.IO) { c.hub.ingest(payment(cents)) }
            delay(200)
            assertFalse("$stage: the notification must wait for the restore", ingesting.isCompleted)
            release.complete(Unit)
            assertEquals("$stage", HubRestore.Ok, restoring.await())
            assertEquals("$stage", IngestResult.Pending, ingesting.await())
            val target = c.hub.targetId()!!
            assertEquals("$stage", files.liveIds()[1], target)
            assertEquals("$stage", 1, files.liveIds().filter { files.count(name(it), "category") > 0 }.sumOf { id -> amounts(id).count { it == cents } })
            assertEquals("$stage", 1, amounts(target).count { it == cents })
        }
    }

    @Test
    fun `7_35 restore racing notifications, catch-up, rule changes and ledger management`() = timed(300_000) {
        repeat(20) { round ->
            files.cleanUp()
            val c = files.start()
            val hub = c.hub
            val two = created(hub.create(LedgerType.CASHBOOK, "旅行"))
            val invest = created(hub.create(LedgerType.INVESTMENT, "股票"))
            hub.book(two).notifications.setEnabled(true)
            hub.setTarget(two)
            hub.book(1).db.insertRule("2026-12-08", note = "房租")
            val backup = hub.backup()
            val automation = requireNotNull(hub.automation)

            withTimeout(30_000) {
                coroutineScope {
                    listOf(
                        async(Dispatchers.IO) { assertEquals(HubRestore.Ok, hub.restoreAll(backup)) },
                        async(Dispatchers.IO) {
                            repeat(3) { i -> hub.targetIntake.receive(listOf(posted(WECHAT, notification("微信支付", "已支付¥${i + 1}.00", files.now + i), id = i))) }
                            hub.targetIntake.awaitIdle()
                        },
                        async(Dispatchers.IO) { automation.catchUpInBackground(announceMissingRate = false).join() },
                        async(Dispatchers.IO) { repeat(3) { automation.reschedule() } },
                        async(Dispatchers.IO) { hub.switchTo(invest); hub.switchTo(two) },
                        async(Dispatchers.IO) {
                            val made = hub.create(LedgerType.CASHBOOK, "临时")
                            if (made is LedgerCreateResult.Created) hub.delete(made.id)
                        },
                    ).awaitAll()
                }
                automation.awaitIdle()
            }

            val live = files.liveIds()
            assertEquals("round $round", live, hub.ledgers().map { it.id })
            // 恢复之后才建的临时账本会被随后的删除拿掉；恢复之前建的被恢复换掉
            assertEquals("round $round", listOf("生活账本", "旅行", "股票"), files.liveNames())
            assertEquals("round $round", live.map { name(it) }.plus(META).sorted(), files.dbFiles())
            assertEquals("round $round", live.size, files.count(META, "ledger"))
            assertTrue("round $round", hub.current.value.id in live)
            assertEquals("round $round", listOf("2026-12-08"), hub.book(live[0]).db.entryDays())
        }
    }

    @Test
    fun `7_36 due rules in a restored backup are recorded once and the alarm is set`() = timed {
        val c = files.start()
        val two = created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        c.hub.book(1).db.insertRule("2026-12-08", note = "一号房租")
        c.hub.book(two).db.insertRule("2026-12-20", note = "二号订阅")
        val backup = c.hub.backup()

        c.hub.restoreOk(backup)
        requireNotNull(c.automation).awaitIdle()

        val ids = files.liveIds()
        assertEquals(listOf("2026-12-08"), c.hub.book(ids[0]).db.entryDays())
        assertEquals(emptyList<String>(), c.hub.book(ids[1]).db.entryDays())
        val expected = LocalDateTime.parse("2026-12-20T09:00").atZone(UiFixture.zone).toInstant().toEpochMilli()
        assertEquals(listOf(expected), shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.map { it.triggerAtMs })
    }

    @Test
    fun `7_37 deleting or switching to an old id queued behind a restore finds nothing`() = timed(300_000) {
        val c = files.start()
        val two = created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        var victim = two
        repeat(20) { round ->
            val backup = c.hub.backup()
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            c.hub.restoreHook = { if (it == RestoreStage.BeforeCommit) { reached.complete(Unit); release.await() } }
            val restoring = async(Dispatchers.Default) { c.hub.restoreAll(backup) }
            withTimeout(20_000) { reached.await() }
            val deleting = async(Dispatchers.IO) { c.hub.delete(victim) }
            val switching = async(Dispatchers.IO) { c.hub.switchTo(victim) }
            delay(50)
            release.complete(Unit)

            assertEquals(HubRestore.Ok, restoring.await())
            assertEquals("round $round", LedgerDeleteResult.NotFound, deleting.await())
            assertEquals("round $round", LedgerSwitchResult.NotFound, switching.await())
            assertEquals(listOf("生活账本", "旅行"), files.liveNames())
            victim = files.liveIds()[1]
        }
    }

    // ---------- 7.38 随机状态往返 ----------

    /** 去掉账本 id 和备份时间：账本用位置表示。 */
    private fun normal(b: AppBackup): AppBackup {
        val pos = b.ledgers.mapIndexed { i, l -> l.id to i.toLong() }.toMap()
        return b.copy(
            createdAt = 0,
            ledgers = b.ledgers.map { l -> l.copy(id = pos.getValue(l.id), cashbook = l.cashbook?.copy(createdAt = 0)) },
            lastUsedLedgerId = pos.getValue(b.lastUsedLedgerId),
            targetLedgerId = b.targetLedgerId?.let { pos.getValue(it) },
        )
    }

    private suspend fun cashOp(c: LedgerContainer, r: Random, step: Int) {
        // addEntry 记在“三餐”上：被前面的步骤删掉了就补回来
        if (c.db.categoryDao().findByName("三餐").isEmpty()) c.categories.add(EntryType.EXPENSE, null, "三餐")
        val categories = c.db.categoryDao().getAll().filter { it.type == EntryType.EXPENSE }
        val category = categories.random(r).id
        val entries = c.db.entryDao().getAll()
        when (r.nextInt(14)) {
            0, 1 -> addEntry(c, r.nextLong(1, 100_000), "步$step", if (r.nextBoolean()) setOf("标${r.nextInt(3)}") else emptySet())
            2 -> if (entries.isNotEmpty()) c.entries.delete(entries.random(r).id)
            3 -> c.categories.add(EntryType.EXPENSE, null, "新类$step")
            4 -> c.categories.setHidden(category, r.nextBoolean())
            5 -> c.categories.delete(category)
            6 -> c.recurring.save(rule(category, "2027-02-${10 + r.nextInt(10)}", r.nextLong(1, 100_000)))
            7 -> c.db.recurringDao().getAll().randomOrNull(r)?.let { if (r.nextBoolean()) c.recurring.pause(it.id) else c.recurring.delete(it.id) }
            8 -> c.budgets.setTotal(if (r.nextBoolean()) r.nextLong(1, 1_000_000) else null)
            9 -> c.budgets.setCategory(categories.filter { it.parentId == null }.random(r).id, r.nextLong(1, 100_000))
            10 -> {
                c.notifications.setEnabled(true)
                c.notifications.ingest(payment(r.nextLong(1, 100_000), c.clock() - step))
            }
            11 -> c.notifications.pending().randomOrNull(r)?.let {
                if (r.nextBoolean()) c.notifications.confirm(it.id, Confirmation(it.categoryId ?: category, it.cents, "确认$step", r.nextBoolean())) else c.notifications.ignore(it.id)
            }
            12 -> c.settings.setRate(Currency.USD, r.nextLong(1, 10_000_000))
            else -> c.wipe.clearEntries()
        }
    }

    private suspend fun investOp(c: LedgerContainer, r: Random, step: Int) {
        val invest = c.invest
        val db = c.db.investDao()
        val portfolios = db.portfolios()
        val securities = db.allSecurities()
        val currency = InvestCurrency.entries.random(r)
        when (r.nextInt(12)) {
            0 -> invest.createPortfolio("组合$step", currency, if (r.nextBoolean()) r.nextInt(101) else null)
            1 -> invest.createMarket("市场$step")
            2 -> portfolios.randomOrNull(r)?.let { invest.createSecurity(it.id, "标的$step", "", db.markets().randomOrNull(r)?.id) }
            3 -> securities.randomOrNull(r)?.let { s -> invest.moveSecurity(s.id, portfolios.random(r).id) }
            4, 5 -> securities.randomOrNull(r)?.let {
                invest.saveTrade(draft(TradeType.entries.random(r), it.id, "${r.nextInt(1, 50)}", "${r.nextInt(1, 90)}.5", time = "2026-10-0${1 + r.nextInt(9)} 10:00"))
            }
            6 -> invest.enterPrices(securities.take(2).map { PriceToSave(it.id, r.nextLong(1, 9_000_000)) })
            7 -> invest.saveExchange(ExchangeDraft(currency, InvestCurrency.entries.first { it != currency }, "${r.nextInt(1, 900)}", "${r.nextInt(1, 900)}", at("2026-11-01 09:00"), "渠道${r.nextInt(3)}", "步$step"))
            8 -> securities.randomOrNull(r)?.let { invest.deleteSecurity(it.id) }
            9 -> invest.setRate(currency, r.nextLong(1, 9_000_000))
            10 -> if (r.nextInt(3) == 0) invest.wipe()
            else -> portfolios.randomOrNull(r)?.let { invest.rememberPortfolio(it.id) }
        }
    }

    @Test
    fun `7_38 random states the app can produce back up and restore unchanged`() = timed(600_000) {
        repeat(30) { seed ->
            files.cleanUp()
            val c = files.start()
            val hub = c.hub
            val r = Random(seed)
            repeat(40) { step ->
                val ledgers = hub.ledgers()
                val l = ledgers.random(r)
                when (r.nextInt(10)) {
                    0 -> hub.create(LedgerType.entries.random(r), "本$step")
                    1 -> when (r.nextInt(4)) {
                        0 -> hub.edit(l.id, "改$step", "wallet", "green")
                        1 -> hub.move(l.id, r.nextInt(ledgers.size))
                        2 -> hub.delete(l.id)
                        else -> if (r.nextBoolean()) hub.switchTo(l.id) else hub.setTarget(l.id)
                    }
                    else -> if (l.type == LedgerType.CASHBOOK) cashOp(hub.book(l.id), r, step) else investOp(hub.book(l.id), r, step)
                }
            }
            c.automation?.awaitIdle()

            val first = hub.backupAll()
            assertTrue("seed $seed: $first", first is HubBackup.Ok)
            val backup = (first as HubBackup.Ok).backup
            assertEquals("seed $seed", HubRestore.Ok, hub.restoreAll(backup))
            c.automation?.awaitIdle()

            assertEquals("seed $seed", normal(backup), normal(hub.backup()))
        }
    }

    @Test
    fun `7_39 a restart after a restore shows the same phone and the last used ledger`() = timed {
        val c = files.start()
        seedM4(c)
        val original = files.phone()
        val backup = c.hub.backup()
        val oldIds = files.liveIds()
        c.hub.restoreOk(backup)
        c.automation?.awaitIdle()
        files.stop(c)

        val again = files.start()

        files.assertNew(expectedAfterRestore(original), oldIds)
        assertEquals("A股", again.hub.ledgers().single { it.id == again.hub.current.value.id }.name)
    }

    @Test
    fun `7_40 production wiring backs up, restores and reopens`() = timed {
        val c = files.track(AppContainer.get(app))
        val invest = created(c.hub.create(LedgerType.INVESTMENT, "股票"))
        addEntry(c.hub.book(1), 4321, "生产接线")
        val book = c.hub.book(invest).invest
        assertTrue(book.createPortfolio("组合", InvestCurrency.CNY) is PortfolioResult.Ok)
        assertTrue(book.createMarket("市场") is MarketResult.Ok)
        assertTrue(book.createSecurity(1, "标的") is SecurityResult.Ok)
        val backup = c.hub.backup()

        c.hub.restoreOk(backup)
        c.automation?.awaitIdle()
        c.hub.close()
        AppContainer.install(null)

        val again = files.track(AppContainer.get(app))
        val ids = again.hub.ledgers().map { it.id }
        assertEquals(2, ids.size)
        assertEquals(1, files.count(name(ids[0]), "entry"))
        assertEquals(1, files.count(name(ids[1]), "invest_security"))
    }
}
