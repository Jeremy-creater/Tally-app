package app.tally.ledger

import app.tally.core.invest.TradeType
import app.tally.core.invest.InvestCurrency
import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackup
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.AppBackupValidation
import app.tally.core.backup.AppBackupValidator
import app.tally.core.entry.EntryType
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.data.AppBackupFiles
import app.tally.data.Confirmation
import app.tally.data.ConfirmResult
import app.tally.data.category
import app.tally.data.entity.PendingPaymentEntity
import app.tally.data.inMemoryDb
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ui.UiFixture
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 整机备份（M8 WI-7，7.1～7.7、A7、A8、A10）。全部假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class HubBackupTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val out = File(app.cacheDir, "m8-backup.json")

    @Before
    fun clean() {
        files.cleanUp()
        out.delete()
    }

    @After
    fun tearDown() {
        files.cleanUp()
        out.delete()
    }

    private fun writer(hub: LedgerHub) = AppBackupFiles(hub, app.contentResolver) { File(it.path!!).delete() }

    @Test
    fun `7_1 backup, change everything, restore gives back every ledger`() = timed {
        val c = files.start()
        val m = seedM4(c)
        val original = files.phone()
        val backup = c.hub.backup()
        mutate(c.hub, m)
        val oldIds = files.liveIds()

        c.hub.restoreOk(backup)

        c.automation?.awaitIdle()
        files.assertNew(expectedAfterRestore(original), oldIds)
        assertEquals(files.liveIds()[2], c.hub.current.value.id)
        assertEquals(files.liveIds()[1], c.hub.targetId())
        assertEquals(listOf("生活账本", "旅行", "A股", "港美股"), c.hub.ledgerList.value.map { it.name })
        assertFalse(files.exists(TALLY))
    }

    @Test
    fun `7_2 every table is either backed up or device local`() = timed {
        val c = files.start()
        val m = seedM4(c)
        val names = m.all.map { LedgerHub.fileName(it) }
        for (name in listOf(names[0], names[2])) {
            val tables = files.rows(name, "SELECT name FROM sqlite_master WHERE type='table' AND name NOT IN ('room_master_table','android_metadata','sqlite_sequence')")
            assertEquals(BACKED_UP + LOCAL_TABLES, tables.toSet())
        }
        for (table in BACKED_UP) assertTrue("M4 has no row in $table", names.sumOf { files.count(it, table) } > 0)

        val backup = c.hub.backup()

        fun total(table: String) = names.sumOf { files.count(it, table) }
        val books = backup.ledgers.mapNotNull { it.cashbook }
        val invests = backup.ledgers.mapNotNull { it.invest }
        val counted = mapOf(
            "category" to books.sumOf { it.categories.size },
            "entry" to books.sumOf { it.entries.size },
            "tag" to books.sumOf { it.tags.size },
            "entry_tag" to books.sumOf { it.entryTags.size },
            "category_budget" to books.sumOf { it.categoryBudgets.size },
            "recurring_rule" to books.sumOf { it.recurringRules.size },
            "pending_payment" to books.sumOf { it.pendingPayments.size },
            "merchant_rule" to books.sumOf { it.merchantRules.size },
            "invest_portfolio" to invests.sumOf { it.portfolios.size },
            "invest_market" to invests.sumOf { it.markets.size },
            "invest_security" to invests.sumOf { it.securities.size },
            "invest_trade" to invests.sumOf { it.trades.size },
            "invest_price" to invests.sumOf { it.prices.size },
            "invest_exchange" to invests.sumOf { it.exchanges.size },
            "invest_cash" to invests.sumOf { it.cash.size },
        )
        for ((table, n) in counted) assertEquals(table, total(table), n)
        val keys = books.flatMap { it.settings.keys } + invests.flatMap { it.settings.keys }
        assertTrue(keys.toString(), keys.isNotEmpty() && keys.none { it.startsWith("lock.") || it.startsWith("auto.") })
    }

    @Test
    fun `7_3 the file decodes to the backup and carries no device-local state`() = timed {
        val c = files.start()
        val m = seedM4(c)
        val expected = c.hub.backup()

        assertTrue(writer(c.hub).writeTo(Uri.fromFile(out)))

        val text = out.readText()
        assertEquals(AppBackupDecodeResult.Full(expected), writer(c.hub).readFrom(Uri.fromFile(out)))
        assertEquals(AppBackupValidation.Ok, AppBackupValidator.validate(expected))
        for (secret in listOf("lock.", "auto.", "认不出的假原文", "c2seen0002")) assertFalse(secret, secret in text)
        assertTrue("c1pending0001" in text)
        assertEquals(m.c2, expected.targetLedgerId)
        assertEquals(m.i3, expected.lastUsedLedgerId)
        assertEquals(listOf("生活账本", "旅行", "A股", "港美股"), expected.ledgers.map { it.name })
        assertEquals(m.all, expected.ledgers.map { it.id })
        assertEquals(files.now, expected.createdAt)
    }

    @Test
    fun `7_3 a stored target that no longer exists is written as the first cashbook, none as null`() = timed {
        val c = files.start()
        val i = created(c.hub.create(LedgerType.INVESTMENT, "股票"))
        val b = created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        c.hub.setTarget(b)
        c.hub.delete(b)
        assertEquals(1L, c.hub.backup().targetLedgerId)

        c.hub.delete(1)
        val none = c.hub.backup()
        assertNull(none.targetLedgerId)
        assertEquals(listOf(i), none.ledgers.map { it.id })
    }

    private suspend fun assertBackupFails(hub: LedgerHub, name: String) {
        out.writeText("之前就在那里的内容")
        assertEquals(HubBackup.Failed(name), hub.backupAll())
        assertFalse(writer(hub).writeTo(Uri.fromFile(out)))
        assertEquals("之前就在那里的内容", out.readText())

        // 系统“保存文件”界面先建好了一个空文件：备份失败不把它留下
        out.writeText("")
        assertFalse(writer(hub).writeTo(Uri.fromFile(out)))
        assertFalse("空文件要删掉", out.exists())
    }

    /** M4 之后重启（没有打开过旅行账本）。 */
    private suspend fun restarted(): Pair<LedgerHub, M4> {
        val first = files.start()
        val m = seedM4(first)
        files.stop(first)
        return files.start().hub to m
    }

    @Test
    fun `7_4 a ledger from a newer schema fails the whole backup and changes nothing`() = timed {
        val (hub, m) = restarted()
        val name = LedgerHub.fileName(m.c2)
        files.raw(name) { it.version = 99 }
        // 真实的新版本文件和现在一样是 WAL 模式（上面的原始连接会把它换掉）
        files.raw(name) { it.rawQuery("PRAGMA journal_mode=WAL", null).use { c -> c.moveToFirst() } }
        val bytes = files.path(name).readBytes()
        val others = listOf(META, TALLY, LedgerHub.fileName(m.i4)).associateWith { files.dump(it) }

        assertBackupFails(hub, "旅行")

        assertArrayEquals(bytes, files.path(name).readBytes())
        for ((file, dump) in others) assertEquals(file, dump, files.dump(file))
    }

    private fun garble(name: String): ByteArray {
        val bytes = ByteArray(8192) { (it * 31 + 7).toByte() }
        for (suffix in listOf("-wal", "-shm", "-journal")) files.path(name + suffix).delete()
        files.path(name).writeBytes(bytes)
        return bytes
    }

    @Test
    fun `7_5 a garbage ledger file fails the backup and stays on disk byte for byte`() = timed {
        val (hub, m) = restarted()
        val name = LedgerHub.fileName(m.c2)
        val bytes = garble(name)

        assertBackupFails(hub, "旅行")
        assertBackupFails(hub, "旅行")

        assertTrue(files.path(name).isFile)
        assertArrayEquals(bytes, files.path(name).readBytes())
    }

    @Test
    fun `7_6 stored data that cannot be restored is not written`() = timed {
        val c = files.start()
        val m = seedM4(c)
        files.sql(
            LedgerHub.fileName(m.i3),
            "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) " +
                "VALUES (1, 'SELL', 1796000000000, 999900000000, 100000000, 0, 999900, '')",
        )

        assertBackupFails(c.hub, "A股")
    }

    @Test
    fun `7_7 single-ledger mode backs up its one cashbook`() = timed {
        val db = inMemoryDb()
        try {
            val hub = LedgerHub.single(db, clock = { files.now }, zone = UiFixture.zone)
            addEntry(hub.current.value, 1234, "单本")
            val backup = hub.backup()
            assertEquals(listOf("生活账本"), backup.ledgers.map { it.name })
            assertEquals(listOf("单本"), backup.ledgers.single().cashbook?.entries?.map { it.note })
            assertEquals(1L, backup.targetLedgerId)
            assertEquals(AppBackupValidation.Ok, AppBackupValidator.validate(backup))
        } finally {
            db.close()
        }
    }

    @Test
    fun `A7a a ledger file that vanished is not replaced by an empty one`() = timed {
        for (target in listOf("tally", "other", "invest")) {
            files.cleanUp()
            val (hub, m) = restarted()
            val (id, label) = when (target) {
                "tally" -> 1L to "生活账本"
                "other" -> m.c2 to "旅行"
                else -> m.i4 to "港美股"
            }
            app.deleteDatabase(LedgerHub.fileName(id))

            assertBackupFails(hub, label)

            assertFalse("$label must stay absent", files.path(LedgerHub.fileName(id)).exists())
        }
    }

    @Test
    fun `A7b damaged pages fail the backup by name and restore still works`() = timed {
        val first = files.start()
        val m = seedM4(first)
        val backup = first.hub.backup()
        files.stop(first)
        val name = LedgerHub.fileName(m.c2)
        val bytes = files.path(name).readBytes()
        for (i in 4096 until bytes.size) bytes[i] = 0xAB.toByte()
        for (suffix in listOf("-wal", "-shm", "-journal")) files.path(name + suffix).delete()
        files.path(name).writeBytes(bytes)
        val c = files.start()

        assertBackupFails(c.hub, "旅行")
        assertArrayEquals(bytes, files.path(name).readBytes())

        c.hub.restoreOk(backup)
        assertEquals(listOf("生活账本", "旅行", "A股", "港美股"), files.liveNames())
        assertEquals(listOf("假车票"), files.notes(LedgerHub.fileName(files.liveIds()[1])))
    }

    @Test
    fun `A7 restore replaces a garbage or missing old ledger`() = timed {
        for (kind in listOf("garbage", "missing")) {
            files.cleanUp()
            val first = files.start()
            val m = seedM4(first)
            val backup = first.hub.backup()
            files.stop(first)
            val c = files.start()
            val name = LedgerHub.fileName(m.c2)
            if (kind == "garbage") garble(name) else app.deleteDatabase(name)

            c.hub.restoreOk(backup)
            c.automation?.awaitIdle()

            assertEquals(listOf("生活账本", "旅行", "A股", "港美股"), files.liveNames())
            assertFalse(files.path(name).exists())
        }
    }

    @Test
    fun `L2 a garbage tally db does not stop the app from starting and is left as it is`() = timed {
        val first = files.start()
        val m = seedM4(first)
        files.stop(first)
        val bytes = garble(TALLY)

        val hub = files.start().hub

        assertEquals(m.i3, hub.current.value.id)
        assertBackupFails(hub, "生活账本")
        assertArrayEquals(bytes, files.path(TALLY).readBytes())
    }

    @Test
    fun `A8 every backup taken during confirmations holds each payment exactly once`() = timed(90_000) {
        val c = files.start()
        val book = c.hub.book(1)
        val category = book.db.category("三餐").id
        val ids = (0 until 200).map { i ->
            book.db.notificationDao().insertPending(
                PendingPaymentEntity(identity = "a8-$i", type = EntryType.EXPENSE, cents = 1000L + i, merchant = "假商户$i", occurredAt = files.now, createdAt = files.now, source = null),
            )
        }
        val confirming = launch(Dispatchers.Default) {
            ids.forEachIndexed { i, id ->
                assertTrue(book.notifications.confirm(id, Confirmation(category, 1000L + i, "", false)) is ConfirmResult.Ok)
            }
        }
        val backups = mutableListOf<AppBackup>()
        val reading = async(Dispatchers.IO) {
            do backups += c.hub.backup() while (confirming.isActive && backups.size < 40)
            backups += c.hub.backup()
        }
        confirming.join()
        reading.await()

        for (backup in backups) {
            val snapshot = backup.ledgers.single().cashbook!!
            val cents = snapshot.pendingPayments.map { it.cents } + snapshot.entries.map { it.cnyCents }
            assertEquals((1000L until 1200L).toList(), cents.sorted())
        }
    }

    @Test
    fun `A8 backups taken during saves and wipes are states that existed`() = timed(90_000) {
        val c = files.start()
        val id = created(c.hub.create(LedgerType.INVESTMENT, "股票"))
        val invest = c.hub.book(id).invest
        val p = okId(invest.createPortfolio("组合", InvestCurrency.CNY))
        val writing = launch(Dispatchers.Default) {
            repeat(30) { i ->
                val s = okId(invest.createSecurity(p, "标的$i"))
                savedId(invest.saveTrade(draft(TradeType.BUY, s, "1", "1", time = "2026-10-01 10:00")))
                if (i % 3 == 2) invest.wipe()
            }
        }
        do {
            val result = c.hub.backupAll()
            assertTrue("$result", result is HubBackup.Ok)
        } while (writing.isActive)
        writing.join()
    }

    @Test
    fun `A10 writing over a longer file leaves exactly the backup`() = timed {
        val c = files.start()
        seedM4(c)
        val expected = AppBackupCodec.encode(c.hub.backup()).toByteArray()
        out.writeBytes(ByteArray(expected.size * 2) { 'x'.code.toByte() })

        assertTrue(writer(c.hub).writeTo(Uri.fromFile(out)))

        assertArrayEquals(expected, out.readBytes())
        assertTrue(writer(c.hub).readFrom(Uri.fromFile(out)) is AppBackupDecodeResult.Full)
    }
}
