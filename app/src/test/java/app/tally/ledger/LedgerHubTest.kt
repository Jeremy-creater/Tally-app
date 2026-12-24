package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerIcons
import app.tally.core.ledger.LedgerNameResult
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.data.TallyDatabase
import app.tally.data.category
import app.tally.data.inMemoryDb
import app.tally.data.meta.LedgerCreateResult
import app.tally.data.meta.LedgerRegistry
import app.tally.data.meta.MetaDatabase
import app.tally.ledger.LedgerFiles.Companion.MARKER
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.security.LockGate
import app.tally.security.PinAttempt
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 账本中心的新建、切换、删除和启动对账（M6 WI-6）。全部假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class LedgerHubTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private fun file(id: Long) = LedgerHub.fileName(id)

    private fun createdId(result: LedgerCreateResult): Long {
        assertTrue("expected Created, got $result", result is LedgerCreateResult.Created)
        return (result as LedgerCreateResult.Created).id
    }

    private suspend fun <T> on(hub: LedgerHub, id: Long, block: suspend (LedgerContainer) -> T): T =
        hub.withLedger(id, block) ?: run {
            fail("ledger $id not obtainable")
            error("unreachable")
        }

    private suspend fun addEntry(c: LedgerContainer, cents: Long = 3000): Long = c.entries.add(
        ValidEntry(EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, c.db.category("三餐").id, UiFixture.now, "", emptySet()),
    )

    private suspend fun lastUsed(hub: LedgerHub): Long? = requireNotNull(hub.registry).lastUsed()

    @Test
    fun `M6-6_01 creating a cashbook ledger makes its own file with default categories`() = runBlocking {
        val c = files.start()
        val color = LedgerPalette.colors[2].key
        val icon = LedgerIcons.all[1].key
        assertEquals(LedgerCreateResult.Created(2), c.hub.create(LedgerType.CASHBOOK, "旅行", icon, color))
        assertEquals(1L, c.hub.current.value.id)
        val row = c.hub.ledgers().single { it.id == 2L }
        assertEquals(listOf<Any>("旅行", LedgerType.CASHBOOK, color, icon), listOf<Any>(row.name, row.type, row.colorKey, row.iconKey))
        files.stop(c)

        val fresh = inMemoryDb()
        val expected = try {
            fresh.categoryDao().getAll().size
        } finally {
            fresh.close()
        }
        assertEquals(60, expected)
        assertTrue(files.exists("ledger_2.db"))
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(11, files.userVersion("ledger_2.db"))
        assertEquals(expected, files.count("ledger_2.db", "category"))
        assertEquals(0, files.count("ledger_2.db", "entry"))
        assertEquals(listOf(1L, 2L), files.ledgerIds())
    }

    @Test
    fun `M6-6_02 creating an investment ledger makes an empty db with its base currency`() = runBlocking {
        val c = files.start()
        val cny = createdId(c.hub.create(LedgerType.INVESTMENT, "投资"))
        val usd = createdId(c.hub.create(LedgerType.INVESTMENT, "美股", baseCurrency = "USD"))
        assertEquals(LedgerType.INVESTMENT, c.hub.ledgers().single { it.id == cny }.type)
        files.stop(c)

        for ((id, currency) in listOf(cny to "CNY", usd to "USD")) {
            assertTrue(files.exists(file(id)))
            // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
            // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
            assertEquals(11, files.userVersion(file(id)))
            assertEquals(0, files.count(file(id), "category"))
            assertEquals(currency, files.setting(file(id), LedgerHub.KEY_BASE_CURRENCY))
        }
        // 收支账本没有本位币设置
        assertNull(files.setting(TALLY, LedgerHub.KEY_BASE_CURRENCY))
    }

    @Test
    fun `M6-6_03 invalid names create nothing`() = runBlocking {
        val c = files.start()
        val ids = files.ledgerIds()
        val names = files.ledgerNames()
        val listing = files.listing()

        assertEquals(LedgerCreateResult.Rejected(LedgerNameResult.Blank), c.hub.create(LedgerType.CASHBOOK, " \t "))
        assertEquals(LedgerCreateResult.Rejected(LedgerNameResult.TooLong), c.hub.create(LedgerType.CASHBOOK, "一二三四五六七八九十一二三"))
        assertEquals(LedgerCreateResult.Rejected(LedgerNameResult.Duplicate), c.hub.create(LedgerType.INVESTMENT, " 生活账本 "))

        assertEquals(ids, files.ledgerIds())
        assertEquals(names, files.ledgerNames())
        assertEquals(listing, files.listing())
        assertEquals(1, c.hub.ledgers().size)
    }

    @Test
    fun `M6-6_04 a failure while creating the file leaves no half ledger`() = runBlocking {
        val c = files.start()
        val hub = c.hub
        val obstacle = files.path("ledger_2.db")
        assertTrue(obstacle.mkdirs())
        File(obstacle, "keep").writeText("x")
        val listing = files.listing()

        val failed = try {
            hub.create(LedgerType.CASHBOOK, "旅行")
        } catch (e: Exception) {
            null
        }
        assertFalse("create must not succeed: $failed", failed is LedgerCreateResult.Created)
        assertEquals(listOf(1L), files.ledgerIds())
        assertEquals(listOf(1L), hub.ledgers().map { it.id })
        assertEquals(listing, files.listing())
        assertEquals(1L, hub.current.value.id)

        obstacle.deleteRecursively()
        val id = createdId(hub.create(LedgerType.CASHBOOK, "旅行"))
        val entry = on(hub, id) { addEntry(it, 4321) }
        assertEquals(listOf(4321L), on(hub, id) { l -> l.db.entryDao().getAll().map { it.cnyCents } })
        assertEquals(listOf(entry), on(hub, id) { l -> l.db.entryDao().getAll().map { it.id } })
        assertEquals(listOf(1L, id), hub.ledgers().map { it.id })
        files.stop(c)
        assertTrue(files.exists(file(id)))
        assertEquals(setOf(1L, id), files.fileIds())
    }

    @Test
    fun `M6-6_05 switching changes the current ledger persists last-used and the facade follows`() = runBlocking {
        val c = files.start()
        val id = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        assertEquals(LedgerSwitchResult.Switched, c.hub.switchTo(id))
        assertEquals(id, c.hub.current.value.id)

        val facade = AppContainer.get(app)
        assertEquals(id, facade.ledger.id)
        facade.entries.add(
            ValidEntry(EntryType.EXPENSE, 1800, Currency.CNY, 1800, 1_000_000, facade.db.category("三餐").id, UiFixture.now, "", emptySet()),
        )
        files.stop(c)

        assertEquals(id.toString(), files.setting(META, LedgerRegistry.KEY_LAST))
        assertEquals(1, files.count(file(id), "entry"))
        assertEquals(0, files.count(TALLY, "entry"))
    }

    @Test
    fun `M6-6_06 switching to a missing id is refused`() = runBlocking {
        val c = files.start()
        val id = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        assertEquals(LedgerSwitchResult.Switched, c.hub.switchTo(id))

        assertEquals(LedgerSwitchResult.NotFound, c.hub.switchTo(9))
        assertEquals(id, c.hub.current.value.id)
        assertEquals(id, lastUsed(c.hub))
        files.stop(c)
        assertEquals(id.toString(), files.setting(META, LedgerRegistry.KEY_LAST))
    }

    @Test
    fun `M6-6_08 deleting a non-current ledger removes its file and sidecars`() = runBlocking {
        val c = files.start()
        val hub = c.hub
        val two = createdId(hub.create(LedgerType.CASHBOOK, "旅行"))
        val three = createdId(hub.create(LedgerType.CASHBOOK, "装修"))
        on(hub, two) { addEntry(it) }
        val journal = files.path("ledger_$two.db-journal")
        journal.createNewFile()
        assertTrue(journal.isFile)

        assertTrue(hub.delete(two) is LedgerDeleteResult.Deleted)

        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            assertFalse("ledger_$two.db$suffix must be gone", files.path("ledger_$two.db$suffix").exists())
        }
        assertEquals(listOf(1L, three), hub.ledgers().map { it.id })
        assertEquals(1L, hub.current.value.id)
        assertNull(hub.withLedger(two) { it.id })
        assertEquals(LedgerSwitchResult.NotFound, hub.switchTo(two))
        files.stop(c)
        assertEquals(listOf(1L, three), files.ledgerIds())
        assertEquals(setOf(1L, three), files.fileIds())
    }

    @Test
    fun `M6-6_09 deleting the current ledger moves to the next one or the previous when last`() = runBlocking {
        val c = files.start()
        val hub = c.hub
        val two = createdId(hub.create(LedgerType.CASHBOOK, "旅行"))
        val three = createdId(hub.create(LedgerType.CASHBOOK, "装修"))
        assertEquals(LedgerSwitchResult.Switched, hub.switchTo(two))

        assertTrue(hub.delete(two) is LedgerDeleteResult.Deleted)
        assertEquals(three, hub.current.value.id)
        assertEquals(three, lastUsed(hub))

        assertTrue(hub.delete(three) is LedgerDeleteResult.Deleted)
        assertEquals(1L, hub.current.value.id)
        assertEquals(1L, lastUsed(hub))
        assertEquals(1L, AppContainer.get(app).ledger.id)
    }

    @Test
    fun `M6-6_10 the only ledger cannot be deleted`() = runBlocking {
        val c = files.start()
        assertEquals(LedgerDeleteResult.LastLedger, c.hub.delete(1))
        assertEquals(1L, c.hub.current.value.id)
        assertEquals(LedgerDeleteResult.NotFound, c.hub.delete(7))
        files.stop(c)
        assertTrue(files.exists(TALLY))
        assertEquals(listOf(1L), files.ledgerIds())
    }

    @Test
    fun `M6-6_11 the first ledger itself can be deleted and is not resurrected on restart`() = runBlocking {
        val c = files.start()
        val two = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        assertTrue(c.hub.delete(1) is LedgerDeleteResult.Deleted)
        assertEquals(two, c.hub.current.value.id)
        assertFalse(files.exists(TALLY))
        files.stop(c)

        repeat(2) {
            val again = files.start()
            assertEquals(two, again.hub.current.value.id)
            assertEquals(listOf(two), again.hub.ledgers().map { it.id })
            files.stop(again)
            assertFalse(files.exists(TALLY))
            assertEquals(listOf(two), files.ledgerIds())
            assertEquals(listOf("旅行"), files.ledgerNames())
            assertEquals("1", files.setting(META, MARKER))
        }
    }

    @Test
    fun `M6-6_12 deleting a ledger does not touch the app lock`() = runBlocking {
        val c = files.start()
        c.lockSettings.setPin("123456")
        repeat(2) { assertEquals(PinAttempt.Wrong, c.lockSettings.attemptPin("000000")) }
        c.appLock.load()
        c.appLock.unlockVerified()
        // 解锁会在后台把错误次数清零（设计如此）；等它清完，再在解锁状态下输错两次
        val deadline = System.currentTimeMillis() + 5_000
        while (c.lockSettings.failureCount() != 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(0, c.lockSettings.failureCount())
        repeat(2) { assertEquals(PinAttempt.Wrong, c.lockSettings.attemptPin("000000")) }
        assertEquals(LockGate.Unlocked, c.appLock.gate.value)
        val two = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        assertEquals(LedgerSwitchResult.Switched, c.hub.switchTo(two))

        assertTrue(c.hub.delete(two) is LedgerDeleteResult.Deleted)

        assertTrue(c.lockSettings.isEnabled())
        assertEquals(2, c.lockSettings.failureCount())
        assertEquals(LockGate.Unlocked, c.appLock.gate.value)
        files.stop(c)
        assertEquals(3, files.lockRows(META).size)
    }

    @Test
    fun `M6-6_15 restart keeps the current ledger and a bad last-used falls back to the first`() = runBlocking {
        val c = files.start()
        val two = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        assertEquals(LedgerSwitchResult.Switched, c.hub.switchTo(two))
        files.stop(c)

        val again = files.start()
        assertEquals(two, again.hub.current.value.id)
        assertEquals(two, again.ledger.id)
        assertEquals(LedgerSwitchResult.Switched, again.hub.switchTo(1))
        assertTrue(requireNotNull(again.hub.registry).move(two, 0))
        files.stop(again)

        files.put(META, LedgerRegistry.KEY_LAST, "9")
        val third = files.start()
        assertEquals(two, third.hub.current.value.id)
        assertEquals(two, lastUsed(third.hub))
    }

    @Test
    fun `M6-6_16 startup reconciles leftover files with the registry`() = runBlocking {
        val c = files.start()
        val two = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        val three = createdId(c.hub.create(LedgerType.CASHBOOK, "装修"))
        val four = createdId(c.hub.create(LedgerType.INVESTMENT, "投资"))
        assertEquals(LedgerSwitchResult.Switched, c.hub.switchTo(three))
        on(c.hub, two) { addEntry(it) }
        files.stop(c)

        // (a) 没有登记的孤儿文件（决策 17：登记回来，不删）
        val orphan = TallyDatabase.builder(app, "ledger_9.db").build()
        orphan.categoryDao().getAll()
        orphan.close()
        files.path("ledger_9.db-journal").createNewFile()
        // (b) 删到一半：3 标了正在删，文件还在；4 的文件已经没了，登记行还在
        val meta = MetaDatabase.builder(app).build()
        try {
            assertTrue(LedgerRegistry(meta).markDeleting(three) is LedgerDeleteResult.Deleted)
        } finally {
            meta.close()
        }
        app.deleteDatabase(file(four))
        assertTrue(files.exists(file(three)))
        assertTrue(files.exists("ledger_9.db"))

        val again = files.start()
        assertEquals(1L, again.hub.current.value.id)
        // 决策 17（取代决策 4 的孤儿文件部分）：没有登记的 ledger_9.db 不删，登记回来排在最后
        assertEquals(listOf(1L, two, 9L), again.hub.ledgers().map { it.id })
        assertEquals(1L, lastUsed(again.hub))
        files.stop(again)

        assertTrue(files.path("ledger_9.db").exists())
        assertFalse(files.path(file(three)).exists())
        assertEquals(listOf(1L, two, 9L), files.ledgerIds())
        assertEquals(files.ledgerIds().toSet(), files.fileIds())
        assertEquals(1, files.count(file(two), "entry"))
        assertEquals(listOf(0, 1, 2), files.sortOrders())
    }

    @Test
    fun `M6-6_18 an interrupted delete of the first ledger is completed on start and never reseeded`() = runBlocking {
        val c = files.start()
        val two = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        on(c.hub, two) { addEntry(it, 5500) }
        files.stop(c)
        assertEquals("1", files.setting(META, MARKER))

        val meta = MetaDatabase.builder(app).build()
        try {
            val registry = LedgerRegistry(meta)
            assertTrue(registry.markDeleting(1) is LedgerDeleteResult.Deleted)
            registry.setLastUsed(1)
        } finally {
            meta.close()
        }
        app.deleteDatabase(TALLY)
        assertFalse(files.exists(TALLY))
        assertEquals(listOf(1L, two), files.ledgerIds().sorted())

        repeat(2) {
            val again = files.start()
            assertEquals(two, again.hub.current.value.id)
            assertEquals(listOf(two), again.hub.ledgers().map { it.id })
            assertEquals(two, lastUsed(again.hub))
            files.stop(again)

            assertEquals(listOf(two), files.ledgerIds())
            assertEquals(listOf("旅行"), files.ledgerNames())
            assertFalse(files.exists(TALLY))
            assertEquals(two.toString(), files.setting(META, LedgerRegistry.KEY_LAST))
            assertEquals(listOf(5500L), files.raw(file(two)) { db -> db.rawQuery("SELECT cnyCents FROM entry", null).use { cur -> buildList { while (cur.moveToNext()) add(cur.getLong(0)) } } })
        }
    }
}
