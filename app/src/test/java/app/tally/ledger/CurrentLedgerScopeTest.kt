package app.tally.ledger

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.BackupCodec
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.data.BackupRepository
import app.tally.data.ExportRepository
import app.tally.data.IncomingNotification
import app.tally.data.IngestResult
import app.tally.data.RestoreResult
import app.tally.data.category
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * M6-10.18～10.20：清空、备份后恢复、导出只作用当前账本（B=旅行）；
 * 另一本（A=生活账本）的全部行和 meta.db（登记表、应用锁、目标账本）一点不变。
 * 真文件、正式接线（[AppContainer.get]），全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class CurrentLedgerScopeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val b = LedgerHub.fileName(2)

    @Before
    fun setUp() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private suspend fun add(l: LedgerContainer, cents: Long, note: String, day: Int) {
        l.entries.add(
            ValidEntry(
                EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000,
                l.db.category("三餐").id, UiFixture.at(2026, 12, day, 12, 0), note, emptySet(),
            ),
        )
    }

    /**
     * A = F-DEC；B = 旅行（id 2）；应用锁开着、目标账本是 B；当前账本切到 B。
     * 返回正式接线的容器（[AppContainer.get]）。
     */
    private suspend fun twoLedgers(bEntries: List<Pair<Long, String>>, bPending: Boolean = false): AppContainer {
        val hub = files.start().hub
        checkNotNull(hub.withLedger(1) { UiFixture.seedFDec(it.db) })
        val id = (hub.create(LedgerType.CASHBOOK, "旅行") as LedgerCreateResult.Created).id
        assertEquals(2L, id)
        checkNotNull(
            hub.withLedger(id) { l ->
                bEntries.forEachIndexed { i, (cents, note) -> add(l, cents, note, 2 + i) }
                if (bPending) {
                    l.notifications.setEnabled(true)
                    val r = l.notifications.ingest(
                        IncomingNotification("com.tencent.mm", "微信支付", "已支付¥12.00", files.now, files.now),
                    )
                    assertEquals(IngestResult.Pending, r)
                }
            },
        )
        hub.lockSettings.setPin("135790")
        assertTrue(hub.setTarget(id))
        hub.switchTo(id)
        val c = AppContainer.get(app)
        assertEquals(2L, c.ledger.id)
        return c
    }

    @Test
    fun `M6-10_18 wiping ledger B leaves ledger A and meta identical`() = runBlocking {
        val c = twoLedgers(listOf(1500L to "B1", 2500L to "B2", 3500L to "B3"), bPending = true)
        assertEquals(3, files.count(b, "entry"))
        assertEquals(1, files.count(b, "pending_payment"))
        val a = files.dump(TALLY)
        val meta = files.dump(META)
        assertTrue("meta 里有应用锁", meta.any { "lock.pinHash" in it })
        assertTrue("meta 里有目标账本", meta.any { "target.ledgerId|2" in it })

        AppContainer.get(app).wipe.clearEntries()

        assertEquals(0, files.count(b, "entry"))
        assertEquals(0, files.count(b, "pending_payment"))
        assertEquals("生活账本一点不变", a, files.dump(TALLY))
        assertEquals("meta.db 一点不变", meta, files.dump(META))
        assertEquals(2L, c.ledger.id)
    }

    @Test
    fun `M6-10_19 backup from B then restore into B leaves A and meta identical and the file stays format 5`() = runBlocking {
        val c = twoLedgers(listOf(1500L to "B1", 2500L to "B2"))
        val l = c.ledger
        val repo = BackupRepository(l.db, app.contentResolver, l.clock, l.onRulesChanged)
        val file = tmp.newFile("backup.json")
        repo.writeTo(Uri.fromFile(file))
        val a = files.dump(TALLY)
        val meta = files.dump(META)
        val bBefore = files.dump(b)

        val text = file.readText(Charsets.UTF_8)
        val decoded = BackupCodec.decode(text) as BackupDecodeResult.Ok
        assertEquals(5, decoded.snapshot.formatVersion)
        assertEquals(listOf("B1", "B2"), decoded.snapshot.entries.map { it.note }.sorted())
        val keys = decoded.snapshot.settings.keys
        assertEquals("备份里没有应用锁", emptyList<String>(), keys.filter { it.startsWith("lock.") })
        assertEquals(
            "备份里没有账本登记和目标账本",
            emptyList<String>(),
            keys.filter { it.startsWith("ledger.") || it.startsWith("target.") || it.startsWith("meta.") },
        )
        assertFalse("文件里没有别的账本的名字", "生活账本" in text)
        assertFalse("文件里没有应用锁", "lock." in text)

        // 改 B：清空再记一笔别的
        c.wipe.clearEntries()
        add(c.ledger, 999, "B-new", 7)
        assertEquals(listOf("B-new"), files.notes(b))

        val restored = repo.restore((repo.readFrom(Uri.fromFile(file)) as BackupDecodeResult.Ok).snapshot)
        assertEquals(RestoreResult.Ok, restored)

        assertEquals("旅行恢复成备份时的样子", listOf("B1", "B2"), files.notes(b))
        assertEquals(bBefore.filter { it.startsWith("entry: ") }, files.dump(b).filter { it.startsWith("entry: ") })
        assertEquals("生活账本一点不变", a, files.dump(TALLY))
        assertEquals("meta.db 一点不变", meta, files.dump(META))
    }

    @Test
    fun `M6-10_20 export from B contains only B's rows`() = runBlocking {
        val c = twoLedgers(listOf(1500L to "B1", 2500L to "B2"))
        checkNotNull(c.hub.withLedger(1) { add(it, 100, "A-only", 3) })
        val a = files.dump(TALLY)
        val meta = files.dump(META)
        val l = AppContainer.get(app).ledger
        val out = tmp.newFile("out.csv")

        val n = ExportRepository(l.db, app.contentResolver, l.zone).export(Uri.fromFile(out), null)

        assertEquals(2, n)
        val lines = out.readText(Charsets.UTF_8).lines().filter { it.isNotBlank() }
        assertEquals("表头加两行：$lines", 3, lines.size)
        assertTrue(lines.drop(1).any { "B1" in it })
        assertTrue(lines.drop(1).any { "B2" in it })
        assertFalse(lines.any { "A-only" in it })
        assertEquals("生活账本一点不变", a, files.dump(TALLY))
        assertEquals("meta.db 一点不变", meta, files.dump(META))
    }
}
