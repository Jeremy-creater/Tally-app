package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerIcons
import app.tally.core.ledger.LedgerName
import app.tally.core.ledger.LedgerNameResult
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.data.category
import app.tally.data.meta.Ledger
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * meta.db 丢了以后账本文件不丢（M6-FIX H1，决策 17），以及改账本是一次全有或全无（M6-FIX L2）。
 * 全部假数据、真文件。
 */
@RunWith(AndroidJUnit4::class)
class LedgerRecoveryTest {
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

    private suspend fun addEntry(hub: LedgerHub, id: Long, cents: Long, note: String) {
        checkNotNull(hub.withLedger(id) { c ->
            c.entries.add(ValidEntry(EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, c.db.category("三餐").id, UiFixture.now, note, emptySet()))
        }) { "ledger $id not obtainable" }
    }

    /** 像 meta.db 被系统删掉（或损坏后被 Room 删掉）：连同 -wal/-shm 一起没了。 */
    private fun loseMeta() {
        assertTrue(app.deleteDatabase(META))
        for (suffix in listOf("", "-wal", "-shm", "-journal")) assertFalse(files.path("$META$suffix").exists())
    }

    private fun recovered(id: Long, type: LedgerType, sortOrder: Int) =
        Ledger(id, "恢复的账本 $id", type, LedgerPalette.colors.first().key, LedgerDefaults.icon(type), sortOrder)

    @Test
    fun `M6-FIX H1a losing meta db re-registers an orphan ledger file with its entries intact`() = runBlocking {
        val c = files.start()
        val two = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行", LedgerIcons.all[2].key, LedgerPalette.colors[4].key))
        addEntry(c.hub, two, 4321, "假的机票")
        addEntry(c.hub, two, 999, "假的车票")
        files.stop(c)
        val before = files.dump(file(two))
        assertEquals(2, files.count(file(two), "entry"))

        loseMeta()
        repeat(2) { round ->
            val again = files.start()
            assertEquals(
                "round $round",
                listOf(Ledger(1, "生活账本", LedgerType.CASHBOOK, LedgerPalette.colors.first().key, "book", 0), recovered(two, LedgerType.CASHBOOK, 1)),
                again.hub.ledgers(),
            )
            assertEquals(again.hub.ledgers(), again.hub.ledgerList.value)
            val notes = checkNotNull(again.hub.withLedger(two) { l -> l.db.entryDao().getAll().map { it.note }.sorted() })
            assertEquals(listOf("假的机票", "假的车票"), notes)
            files.stop(again)

            assertTrue(files.exists(file(two)))
            assertEquals("round $round: ledger $two's data unchanged", before, files.dump(file(two)))
            assertEquals(listOf(1L, two), files.ledgerIds())
            assertEquals(files.ledgerIds().toSet(), files.fileIds())
        }
    }

    @Test
    fun `M6-FIX H1b after recovery a new ledger never reuses a surviving file id`() = runBlocking {
        val c = files.start()
        val ids = (2..5).map { createdId(c.hub.create(LedgerType.CASHBOOK, "账本$it")) }
        assertEquals(listOf(2L, 3L, 4L, 5L), ids)
        addEntry(c.hub, 2, 100, "二号的")
        addEntry(c.hub, 5, 500, "五号的")
        assertTrue(c.hub.delete(3) is LedgerDeleteResult.Deleted)
        assertTrue(c.hub.delete(4) is LedgerDeleteResult.Deleted)
        files.stop(c)
        val two = files.dump(file(2))
        val five = files.dump(file(5))

        loseMeta()
        val again = files.start()
        assertEquals(listOf(1L, 2L, 5L), again.hub.ledgers().map { it.id })
        val fresh = createdId(again.hub.create(LedgerType.CASHBOOK, "新账本"))
        assertTrue("new id $fresh must be past every surviving file id", fresh > 5)
        addEntry(again.hub, fresh, 777, "新的")
        assertEquals(listOf(1L, 2L, 5L, fresh), again.hub.ledgers().map { it.id })
        files.stop(again)

        assertEquals(two, files.dump(file(2)))
        assertEquals(five, files.dump(file(5)))
        assertEquals(listOf("新的"), files.notes(file(fresh)))
        assertEquals(listOf(1L, 2L, 5L, fresh), files.ledgerIds())
        assertEquals(files.ledgerIds().toSet(), files.fileIds())
        assertEquals((0..3).toList(), files.sortOrders())
    }

    @Test
    fun `M6-FIX H1c an investment orphan comes back as an investment ledger with its base currency`() = runBlocking {
        val c = files.start()
        val cash = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        val invest = createdId(c.hub.create(LedgerType.INVESTMENT, "美股", baseCurrency = "USD"))
        files.stop(c)
        val before = files.dump(file(invest))

        loseMeta()
        val again = files.start()
        assertEquals(
            listOf(recovered(cash, LedgerType.CASHBOOK, 1), recovered(invest, LedgerType.INVESTMENT, 2)),
            again.hub.ledgers().drop(1),
        )
        files.stop(again)
        assertEquals(before, files.dump(file(invest)))
        assertEquals("USD", files.setting(file(invest), LedgerHub.KEY_BASE_CURRENCY))
    }

    @Test
    fun `M6-FIX H1d a recovered name that is already taken is made unique and valid`() = runBlocking {
        val c = files.start()
        val two = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        val three = createdId(c.hub.create(LedgerType.CASHBOOK, "恢复的账本 2"))
        addEntry(c.hub, two, 1200, "二号的")
        files.stop(c)
        // 登记表丢了 2 号这一行（文件还在），3 号正好叫“恢复的账本 2”
        files.raw(META) { db -> db.execSQL("DELETE FROM ledger WHERE id = $two") }

        val again = files.start()
        val rows = again.hub.ledgers()
        assertEquals(listOf(1L, three, two), rows.map { it.id })
        val name = rows.single { it.id == two }.name
        val others = rows.filter { it.id != two }.associate { it.id to it.name }
        assertEquals("recovered name '$name' must pass the name rules", LedgerNameResult.Ok(name), LedgerName.validate(name, others, selfId = two))
        assertTrue("'$name' should say it was recovered", name.startsWith("恢复"))
        files.stop(again)
        assertEquals(listOf("二号的"), files.notes(file(two)))
    }

    @Test
    fun `M6-FIX H1e a row marked deleting still completes its delete when meta survives`() = runBlocking {
        val c = files.start()
        val two = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        files.stop(c)
        files.raw(META) { db -> db.execSQL("UPDATE ledger SET deleting = 1 WHERE id = $two") }

        val again = files.start()
        assertEquals(listOf(1L), again.hub.ledgers().map { it.id })
        files.stop(again)
        assertFalse(files.exists(file(two)))
        assertEquals(listOf(1L), files.ledgerIds())
    }

    @Test
    fun `M6-FIX L2 an edit that fails part-way changes nothing`() = runBlocking {
        val c = files.start()
        val two = createdId(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        val rows = files.ledgerRows()
        val list = c.hub.ledgerList.value
        // 写颜色时磁盘出错（用触发器模拟）：名字、图标都不能先改成
        files.raw(META) { db ->
            db.execSQL("CREATE TRIGGER fail_color BEFORE UPDATE OF color ON ledger BEGIN SELECT RAISE(ABORT, 'disk error'); END")
        }

        val outcome = runCatching { c.hub.edit(two, "家用", LedgerIcons.all[3].key, LedgerPalette.colors[5].key) }

        assertTrue("edit must not report success: $outcome", outcome.getOrNull() !is LedgerNameResult.Ok)
        assertEquals(rows, files.ledgerRows())
        assertEquals(list, c.hub.ledgerList.value)
        assertEquals(list, c.hub.ledgers())

        files.raw(META) { db -> db.execSQL("DROP TRIGGER fail_color") }
        assertEquals(LedgerNameResult.Ok("家用"), c.hub.edit(two, "家用", LedgerIcons.all[3].key, LedgerPalette.colors[5].key))
        assertEquals("家用|CASHBOOK|${LedgerPalette.colors[5].key}|${LedgerIcons.all[3].key}", files.ledgerRows()[1])
    }
}
