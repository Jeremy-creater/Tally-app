package app.tally.ledger

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.AutoBackupError
import app.tally.core.backup.AutoBackupFailure
import app.tally.core.backup.AutoBackupRules
import app.tally.core.backup.AutoBackupSettings
import app.tally.core.ledger.LedgerType
import app.tally.data.AppBackupFiles
import app.tally.data.AutoBackupFolder
import app.tally.data.AutoBackupRun
import app.tally.data.AutoBackupRunner
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.time.LocalDate
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F21-8～F21-12：自动备份一次要做的事——写出和手动不加密备份一模一样的文件、只留最近 7 份、记下成败。
 * 真 hub、真 meta.db，文件夹用临时目录代替（[TempDirAutoBackupFolder]）。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class AutoBackupRunnerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)
    private val temps = mutableListOf<File>()

    @Before
    fun clean() {
        files.cleanUp()
        files.now = TEN_AM
    }

    @After
    fun tearDown() {
        files.cleanUp()
        temps.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File = Files.createTempDirectory("tally-auto").toFile().also { temps += it }

    private fun fake(): TempDirAutoBackupFolder = TempDirAutoBackupFolder(tempDir())

    private fun runner(hub: LedgerHub, folder: AutoBackupFolder) = AutoBackupRunner(hub) { folder }

    private fun autoRows(): List<Pair<String, String>> = files.settings(LedgerFiles.META).filter { it.first.startsWith("backup.auto") }

    /** 生活账本 2 笔、投资账本（交易、现价）；开着自动备份。 */
    private suspend fun seeded(): AppContainer {
        val c = files.start()
        addEntry(c.hub.book(1), 3000, "假午饭")
        addEntry(c.hub.book(1), 800, "假早饭")
        val invest = created(c.hub.create(LedgerType.INVESTMENT, "投资"))
        seedInvest(c.hub.book(invest), "甲")
        c.hub.setAutoFolder(URI_A)
        return c
    }

    private fun autoNames(from: Int, to: Int): List<String> = (from..to).map { AutoBackupRules.fileName(LocalDate.of(2026, 12, it)) }

    private fun TempDirAutoBackupFolder.fillOld(names: List<String>) = names.forEach { put(it, "old-$it") }

    /** 名字、内容、修改时间：比较“一点没变”。 */
    private fun TempDirAutoBackupFolder.snapshot(): List<Triple<String, List<Byte>, Long>> =
        dir.listFiles().orEmpty().sortedBy { it.name }.map { Triple(it.name, it.readBytes().toList(), it.lastModified()) }

    private fun decode(file: File) = AppBackupCodec.decode(file.readText(Charsets.UTF_8))

    // 6.1：写出今天的文件，解得开、是完整备份；恢复它得到和原来一样的数据
    @Test
    fun `6_1 the auto file decodes to a full backup that restores the same rows`() = timed {
        val c = seeded()
        val folder = fake()
        val before = files.phone()

        val run = runner(c.hub, folder).runIfDue(files.now)

        assertEquals(listOf(TODAY), folder.names())
        assertEquals(AutoBackupRun.Written(TODAY, emptySet()), run)
        val decoded = decode(folder.file(TODAY))
        assertTrue("decoded: $decoded", decoded is AppBackupDecodeResult.Full)
        // 备份之后改掉数据，恢复后应回到备份时的样子
        addEntry(c.hub.book(1), 99_999, "备份后记的")
        c.hub.book(files.liveIds()[1]).invest.wipe()
        assertTrue(files.phone().books != before.books)
        files.now += 3600_000
        c.hub.restoreOk((decoded as AppBackupDecodeResult.Full).backup)
        val after = files.phone()
        assertEquals(before.ledgers, after.ledgers)
        assertEquals(before.books, after.books)
    }

    // 6.2：和同一时刻手动不加密备份的文件逐字节相同
    @Test
    fun `6_2 the auto file has the same bytes as a manual unencrypted backup`() = timed {
        val c = seeded()
        val folder = fake()
        val manual = File(tempDir(), "manual.json")
        assertTrue(AppBackupFiles(c.hub, app.contentResolver) { File(it.path!!).delete() }.writeTo(Uri.fromFile(manual), null))

        runner(c.hub, folder).runIfDue(files.now)

        assertTrue(folder.file(TODAY).isFile)
        assertArrayEquals(manual.readBytes(), folder.file(TODAY).readBytes())
    }

    // 6.3：文件名按本地日期（上海 12-21 00:30 是 UTC 12-20 16:30）
    @Test
    fun `6_3 the file name follows the local date`() = timed {
        val c = seeded()
        val folder = fake()
        files.now = java.time.Instant.parse("2026-12-20T16:30:00Z").toEpochMilli()

        runner(c.hub, folder).runIfDue(files.now)

        assertEquals(listOf("tally-auto-2026-12-21.json"), folder.names())
    }

    // 6.4：成功记下两个时间，清掉旧的失败原因
    @Test
    fun `6_4 success records both times and clears the old error`() = timed {
        val c = seeded()
        c.hub.markAutoBackedUp(T0)
        c.hub.markAutoFailed(T0 + 1, AutoBackupFailure.Write)

        runner(c.hub, fake()).runIfDue(files.now)

        assertEquals(AutoBackupSettings(URI_A, files.now, null), c.hub.autoBackupSettings())
        assertEquals(files.now, c.hub.lastBackupAt())
        assertEquals(files.now.toString(), files.setting(LedgerFiles.META, "backup.autoLastAt"))
        assertNull(files.setting(LedgerFiles.META, "backup.autoError"))
    }

    // 6.5：9 份旧自动备份 + 手动 + 改过名的：只留最新 7 份自动备份（含今天），别的文件一字不动
    @Test
    fun `6_5 retention keeps the seven newest auto files and leaves other files alone`() = timed {
        val c = seeded()
        val folder = fake()
        folder.fillOld(autoNames(10, 18))
        val others = listOf("tally-backup-2026-12-01.json", "我的备份.json", "tally-auto-2026-12-01 (1).json")
        others.forEach { folder.put(it, "keep-$it") }
        val othersBefore = folder.contents().filterKeys { it in others }

        runner(c.hub, folder).runIfDue(files.now)

        assertEquals((others + autoNames(13, 18) + TODAY).sorted(), folder.names())
        assertEquals(othersBefore, folder.contents().filterKeys { it in others })
        for (n in autoNames(13, 18)) assertEquals("old-$n", folder.file(n).readText())
    }

    // 6.6：同一天换回同一个文件夹再备份：覆盖今天的文件，不出现“(1)”
    @Test
    fun `6_6 a second run on the same day overwrites without making a duplicate`() = timed {
        val c = seeded()
        val folder = fake()
        runner(c.hub, folder).runIfDue(files.now)
        addEntry(c.hub.book(1), 4321, "后来记的")
        c.hub.setAutoFolder(URI_A)
        files.now = TEN_AM + 3600_000

        val run = runner(c.hub, folder).runIfDue(files.now)

        assertEquals(AutoBackupRun.Written(TODAY, emptySet()), run)
        assertEquals(listOf(TODAY), folder.names())
        val decoded = decode(folder.file(TODAY)) as AppBackupDecodeResult.Full
        val notes = decoded.backup.ledgers.flatMap { it.cashbook?.entries.orEmpty() }.map { it.note }
        assertTrue("notes: $notes", "后来记的" in notes)
        assertEquals(files.now, decoded.backup.createdAt)
    }

    // 6.7：删旧文件失败不算这次失败
    @Test
    fun `6_7 a failed delete does not fail the run`() = timed {
        val c = seeded()
        val folder = fake()
        folder.fillOld(autoNames(13, 20))
        folder.failDeleteNames = setOf("tally-auto-2026-12-14.json")

        val run = runner(c.hub, folder).runIfDue(files.now)

        assertTrue("run: $run", run is AutoBackupRun.Written)
        assertEquals(AutoBackupSettings(URI_A, files.now, null), c.hub.autoBackupSettings())
        assertEquals((autoNames(14, 20) + TODAY).sorted(), folder.names())
    }

    // 6.7b：删除失败在第一个或最后一个：其余该删的照删，每个名字只试一次，仍算成功
    @Test
    fun `6_7b a failed delete at the first or last name still deletes the others once each`() = timed {
        val old = autoNames(11, 20)
        val due = AutoBackupRules.toDelete(old + TODAY, TODAY)
        assertEquals(autoNames(11, 14).toSet(), due)
        for (failAt in listOf(0, due.size - 1)) {
            files.cleanUp()
            val c = seeded()
            val folder = fake()
            folder.fillOld(old)
            folder.failDeleteAttempt = failAt

            val run = runner(c.hub, folder).runIfDue(files.now)

            assertTrue("failAt $failAt run: $run", run is AutoBackupRun.Written)
            assertEquals("failAt $failAt", due, folder.deleteLog.toSet())
            assertEquals("failAt $failAt: one attempt per name", due.size, folder.deleteLog.size)
            val failed = folder.deleteLog[failAt]
            assertEquals("failAt $failAt", (old - due + failed + TODAY).sorted(), folder.names())
            assertEquals("failAt $failAt", AutoBackupSettings(URI_A, files.now, null), c.hub.autoBackupSettings())
        }
    }

    // 6.8：文件夹没了、权限收回：记“找不到文件夹”，一个文件都不动，时间不变
    @Test
    fun `6_8 a missing or revoked folder records the folder reason and touches nothing`() = timed {
        val variants: List<Pair<String, (TempDirAutoBackupFolder) -> Unit>> = listOf(
            "list not found" to { f -> f.failList = { FileNotFoundException("gone") } },
            "list revoked" to { f -> f.failList = { SecurityException("revoked") } },
            "create revoked" to { f -> f.failCreate = { SecurityException("revoked") } },
        )
        for ((label, setUp) in variants) {
            files.cleanUp()
            files.now = TEN_AM
            val c = seeded()
            c.hub.markAutoBackedUp(T0)
            val folder = fake()
            folder.fillOld(autoNames(10, 17))
            val before = folder.contents()
            setUp(folder)

            val run = runner(c.hub, folder).runIfDue(files.now)

            assertEquals(label, AutoBackupRun.Failed(AutoBackupFailure.Folder), run)
            assertEquals(label, AutoBackupSettings(URI_A, T0, AutoBackupError(files.now, AutoBackupFailure.Folder)), c.hub.autoBackupSettings())
            assertEquals(label, T0, c.hub.lastBackupAt())
            assertEquals(label, before, folder.contents())
        }
    }

    // 6.9：写到一半失败：记“写不进”，半个文件删掉，旧文件都在，时间不变
    @Test
    fun `6_9 a write that fails halfway removes the partial file and keeps the old ones`() = timed {
        val c = seeded()
        c.hub.markAutoBackedUp(T0)
        val folder = fake()
        folder.fillOld(autoNames(10, 17))
        val before = folder.contents()
        folder.halfWriteAfter = 100

        val run = runner(c.hub, folder).runIfDue(files.now)

        assertEquals(AutoBackupRun.Failed(AutoBackupFailure.Write), run)
        assertEquals(listOf(TODAY), folder.writeLog)
        assertFalse(folder.file(TODAY).exists())
        assertEquals(before, folder.contents())
        assertEquals(AutoBackupSettings(URI_A, T0, AutoBackupError(files.now, AutoBackupFailure.Write)), c.hub.autoBackupSettings())
        assertEquals(T0, c.hub.lastBackupAt())
    }

    // 6.10：某本账本读不出来：原因写明是哪本，不写文件
    @Test
    fun `6_10 an unreadable ledger is named and no file is written`() = timed {
        val first = files.start()
        val travel = created(first.hub.create(LedgerType.CASHBOOK, "旅行"))
        first.hub.setAutoFolder(URI_A)
        first.hub.markAutoBackedUp(T0)
        files.stop(first)
        app.deleteDatabase(LedgerHub.fileName(travel))
        val c = files.start()
        // 关着时文件没了的账本，启动时的自我修复会把它从列表里拿掉，那就不算“读不出来”。
        // 所以像 HubBackupTest A7a 一样：在 App 开着时让一本叫“旅行”的账本的文件消失。
        assertEquals(listOf("生活账本"), files.liveNames())
        val travelNow = created(c.hub.create(LedgerType.CASHBOOK, "旅行"))
        app.deleteDatabase(LedgerHub.fileName(travelNow))
        val folder = fake()
        folder.fillOld(autoNames(10, 12))
        val before = folder.contents()

        val run = runner(c.hub, folder).runIfDue(files.now)

        assertEquals(AutoBackupRun.Failed(AutoBackupFailure.Ledger("旅行")), run)
        assertEquals(AutoBackupError(files.now, AutoBackupFailure.Ledger("旅行")), c.hub.autoBackupSettings().error)
        assertEquals(T0, c.hub.autoBackupSettings().lastAt)
        assertEquals(T0, c.hub.lastBackupAt())
        assertEquals(before, folder.contents())
        assertEquals(emptyList<String>(), folder.writeLog)
    }

    // 6.11：今天已经备份过：再跑什么都不变，连文件夹都不碰
    @Test
    fun `6_11 a run on the same day after a success changes nothing`() = timed {
        val c = seeded()
        val folder = fake()
        runner(c.hub, folder).runIfDue(files.now)
        val snap = folder.snapshot()
        val keys = autoRows()
        val lastAt = c.hub.lastBackupAt()

        files.now = UiFixture.at(2026, 12, 21, 23, 59)
        val second = runner(c.hub, folder).runIfDue(files.now)
        val throwing = fake().apply { forbidden = true }
        val third = runner(c.hub, throwing).runIfDue(files.now)

        assertEquals(AutoBackupRun.NotDue, second)
        assertEquals(AutoBackupRun.NotDue, third)
        assertEquals(snap, folder.snapshot())
        assertEquals(keys, autoRows())
        assertEquals(lastAt, c.hub.lastBackupAt())
        assertEquals(listOf(TODAY), folder.writeLog)
        assertNull(c.hub.autoBackupSettings().error)
    }

    // 6.12：没开自动备份：不碰文件夹、什么都不记
    @Test
    fun `6_12 with auto backup off nothing happens`() = timed {
        val c = files.start()
        addEntry(c.hub.book(1), 3000, "假午饭")
        val throwing = fake().apply { forbidden = true }

        val run = runner(c.hub, throwing).runIfDue(files.now)

        assertEquals(AutoBackupRun.Off, run)
        assertEquals(emptyList<Pair<String, String>>(), autoRows())
        assertNull(c.hub.lastBackupAt())
    }

    // 6.G：写的过程中文件夹被换成 B：A 这次的成败不记到 B 头上（手动“上次备份”可以记，因为文件确实写出来了）
    @Test
    fun `6_G a folder change during the run does not leak the result into the new folder`() = timed {
        for (failing in listOf(false, true)) {
            files.cleanUp()
            files.now = TEN_AM
            val c = seeded()
            val folder = fake()
            folder.duringWrite = { runBlocking { c.hub.setAutoFolder(URI_B) } }
            if (failing) folder.halfWriteAfter = 10
            val requested = mutableListOf<String>()

            AutoBackupRunner(c.hub) { uri -> requested += uri; folder }.runIfDue(files.now)

            assertEquals("failing=$failing", listOf(URI_A), requested)
            assertEquals("failing=$failing", AutoBackupSettings(URI_B, null, null), c.hub.autoBackupSettings())
            assertEquals("failing=$failing", listOf("backup.autoFolder" to URI_B), autoRows())
        }
    }

    /**
     * 6.13：随机文件夹（固定种子）：认不出的文件永远一字不动（L3）；失败时原有文件都不动、不记时间（L4）；
     * 成功时今天的文件在、留下的自动备份正好是“原有的 + 今天 − 该删的（删不掉的除外）”。
     * 随机日期不含今天：同一天写到一半失败会连早先的好文件一起删，这是计划里接受的已知风险（Deferred）。
     */
    @Test
    fun `6_13 folder invariants hold over random folders`() = timed(300_000) {
        val c = seeded()
        val modes = listOf("none", "list-throws", "create-throws", "half-write", "delete-one-throws")
        val pool = (0L until 58L).map { LocalDate.of(2026, 11, 1).plusDays(it) }.filter { it != LocalDate.of(2026, 12, 21) }
        val foreignPool = listOf(
            "tally-backup-2026-12-01.json", "我的备份.json", "tally-auto-2026-12-01 (1).json", "TALLY-AUTO-2026-12-05.json",
            "tally-auto-2026-02-30.json", "notes.txt", "tally-auto-2026-12-05.json.bak",
        )
        val seen = mutableSetOf<String>()
        for (i in 0 until 15) {
            val rnd = Random(20261221L + i)
            val folder = fake()
            val autos = pool.shuffled(rnd).take(rnd.nextInt(0, 15)).map { AutoBackupRules.fileName(it) }
            val foreign = foreignPool.shuffled(rnd).take(rnd.nextInt(0, 5))
            autos.forEach { folder.put(it, "old-$it") }
            foreign.forEach { n -> folder.file(n).writeBytes(rnd.nextBytes(rnd.nextInt(0, 64))) }
            val mode = modes[rnd.nextInt(modes.size)]
            seen += mode
            when (mode) {
                "list-throws" -> folder.failList = { FileNotFoundException("gone") }
                "create-throws" -> folder.failCreate = { SecurityException("revoked") }
                "half-write" -> folder.halfWriteAfter = rnd.nextInt(0, 200)
                "delete-one-throws" -> folder.failDeleteAttempt = 0
            }
            c.hub.setAutoFolder(URI_A)
            val before = folder.contents()
            val label = "iteration $i mode $mode autos ${autos.size} foreign $foreign"

            val run = runner(c.hub, folder).runIfDue(files.now)

            val after = folder.contents()
            for (n in foreign) assertEquals("$label: foreign $n", before[n], after[n])
            val s = c.hub.autoBackupSettings()
            if (mode in listOf("list-throws", "create-throws", "half-write")) {
                assertTrue("$label: run $run", run is AutoBackupRun.Failed)
                assertEquals("$label: nothing changes", before, after)
                assertNull("$label", s.lastAt)
                assertTrue("$label", s.error != null)
            } else {
                assertTrue("$label: run $run", run is AutoBackupRun.Written)
                assertEquals("$label", TODAY, (run as AutoBackupRun.Written).fileName)
                assertTrue("$label: today", folder.file(TODAY).isFile)
                assertTrue("$label", decode(folder.file(TODAY)) is AppBackupDecodeResult.Full)
                val due = AutoBackupRules.toDelete(autos + TODAY, TODAY)
                val undeletable = if (mode == "delete-one-throws") folder.deleteLog.take(1).toSet() else emptySet()
                val kept = after.keys.filter { AutoBackupRules.parseDate(it) != null }.toSet()
                assertEquals("$label: kept", (autos.toSet() + TODAY) - due + undeletable, kept)
                assertTrue("$label: count", kept.size <= AutoBackupRules.KEEP + undeletable.size)
                assertEquals("$label", files.now, s.lastAt)
                assertNull("$label", s.error)
            }
        }
        // 固定种子下五种情况都要跑到，不然这条性质有一种情况没被检查过
        assertEquals(modes.toSet(), seen)
    }

    private companion object {
        const val URI_A = "content://com.example.docs/tree/primary%3AA"
        const val URI_B = "content://com.example.docs/tree/primary%3AB"
        const val TODAY = "tally-auto-2026-12-21.json"
        val TEN_AM = UiFixture.at(2026, 12, 21, 10, 0)
        val T0 = UiFixture.at(2026, 12, 20, 9, 0)
    }
}
