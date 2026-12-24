package app.tally.data

import android.Manifest
import android.app.Application
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AutoBackupError
import app.tally.core.backup.AutoBackupFailure
import app.tally.core.backup.AutoBackupSettings
import app.tally.ledger.LedgerFiles
import app.tally.ledger.timed
import app.tally.ui.UiFixture
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking

/**
 * 真正的 DocumentsContract 实现（[DocumentsAutoBackupFolder]）对着一个测试用的文件夹提供者跑：
 * 新建、同名覆盖（不出现 “(1)”、短内容不留旧尾巴）、列文件、删除、文件夹名、文件夹没了。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class DocumentsAutoBackupFolderTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var dir: File
    private val tree = DocumentsContract.buildTreeDocumentUri(TempDirDocumentsProvider.AUTHORITY, TempDirDocumentsProvider.ROOT_ID)

    @Before
    fun register() {
        dir = Files.createTempDirectory("tally-docs").toFile()
        TempDirDocumentsProvider.root = dir
        TempDirDocumentsProvider.modes.clear()
        TempDirDocumentsProvider.created.clear()
        TempDirDocumentsProvider.rejectTruncate = false
        val info = ProviderInfo().apply {
            authority = TempDirDocumentsProvider.AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        }
        Robolectric.buildContentProvider(TempDirDocumentsProvider::class.java).create(info)
    }

    @After
    fun clean() {
        dir.deleteRecursively()
        TempDirDocumentsProvider.root = null
        TempDirDocumentsProvider.rejectTruncate = false
    }

    private fun folder() = DocumentsAutoBackupFolder(app.contentResolver, tree)

    // 6.P1：新建一个文件，内容就是写进去的
    @Test
    fun `6_P1a write creates the file with the bytes`() {
        val bytesA = "第一份假备份".toByteArray()

        folder().write(NAME, bytesA)

        assertEquals(listOf(NAME), dir.list()!!.sorted())
        assertArrayEquals(bytesA, File(dir, NAME).readBytes())
    }

    // 6.P1：同名再写一次是覆盖：还是一个文件，没有 “(1)”
    @Test
    fun `6_P1b writing the same name again overwrites without a duplicate`() {
        folder().write(NAME, "AAAA".toByteArray())
        val bytesB = "BBBBBBBB-longer".toByteArray()

        folder().write(NAME, bytesB)

        assertEquals(listOf(NAME), dir.list()!!.sorted())
        assertArrayEquals(bytesB, File(dir, NAME).readBytes())
        assertEquals(listOf(NAME), TempDirDocumentsProvider.created)
    }

    // 6.P1b（补）：第二次内容更短，也不能留下旧内容的尾巴；打开方式必须带 “t”
    @Test
    fun `6_P1c a shorter second payload leaves no tail and the open mode truncates`() {
        val bytesA = "a much longer first payload, 第一份".toByteArray()
        val bytesB = "short".toByteArray()
        folder().write(NAME, bytesA)
        assertArrayEquals(bytesA, File(dir, NAME).takeIf { it.isFile }?.readBytes())
        TempDirDocumentsProvider.modes.clear()

        folder().write(NAME, bytesB)

        assertArrayEquals(bytesB, File(dir, NAME).readBytes())
        assertTrue("modes: ${TempDirDocumentsProvider.modes}", TempDirDocumentsProvider.modes.isNotEmpty())
        assertTrue("modes: ${TempDirDocumentsProvider.modes}", TempDirDocumentsProvider.modes.all { 't' in it })
    }

    // 6.P1：列文件、删文件
    @Test
    fun `6_P1d list returns the names and delete removes one`() {
        File(dir, "我的备份.json").writeText("manual")
        folder().write(NAME, "x".toByteArray())
        folder().write(OTHER, "y".toByteArray())

        assertEquals(listOf(NAME, OTHER, "我的备份.json").sorted(), folder().list().sorted())

        folder().delete(OTHER)

        assertEquals(listOf(NAME, "我的备份.json").sorted(), dir.list()!!.sorted())
        assertEquals(listOf(NAME, "我的备份.json").sorted(), folder().list().sorted())
    }

    // 6.P1：文件夹在系统里显示的名字
    @Test
    fun `6_P1e displayName is the folder title`() {
        assertEquals("Tally备份", folder().displayName())
    }

    // 6.P1：文件夹没了：列文件和写文件都抛异常，不会悄悄成功
    @Test
    fun `6_P1f a vanished folder makes list and write throw`() {
        dir.deleteRecursively()

        for ((label, call) in listOf<Pair<String, () -> Unit>>("list" to { folder().list() }, "write" to { folder().write(NAME, "x".toByteArray()) })) {
            try {
                call()
                fail("$label should throw")
            } catch (e: java.io.IOException) {
            } catch (e: SecurityException) {
            }
        }
        assertFalse(dir.exists())
    }

    // 6.P1：通过真文件夹跑一次自动备份：文件夹没了记“找不到文件夹”；文件夹在时写出今天的文件
    @Test
    fun `6_P1g the runner over the real folder writes today's file and maps a vanished folder to FOLDER`() {
        val files = LedgerFiles(app)
        files.cleanUp()
        try {
            files.now = UiFixture.at(2026, 12, 21, 10, 0)
            val c = files.start()
            timed {
                c.hub.setAutoFolder(tree.toString())
                val runner = AutoBackupRunner(c.hub) { DocumentsAutoBackupFolder(app.contentResolver, android.net.Uri.parse(it)) }
                assertTrue(runner.runIfDue(files.now) is AutoBackupRun.Written)
                assertEquals(listOf(NAME), dir.list()!!.sorted())

                dir.deleteRecursively()
                files.now += 24 * 3600_000L
                assertEquals(AutoBackupRun.Failed(AutoBackupFailure.Folder), runner.runIfDue(files.now))
                assertEquals(
                    AutoBackupSettings(tree.toString(), files.now - 24 * 3600_000L, AutoBackupError(files.now, AutoBackupFailure.Folder)),
                    c.hub.autoBackupSettings(),
                )
            }
        } finally {
            files.cleanUp()
        }
    }

    // ---------- WI-18 Fix B：新文件用 "w"；覆盖用 "wt"，提供者不认 "wt" 时退回 "w"，内容仍然一字不差 ----------

    @Test
    fun `6_P1h a freshly created file is opened with plain w`() {
        val bytesA = "第一份假备份".toByteArray()

        folder().write(NAME, bytesA)

        assertEquals(listOf("w"), TempDirDocumentsProvider.modes)
        assertArrayEquals(bytesA, File(dir, NAME).readBytes())
    }

    @Test
    fun `6_P1i overwriting with a shorter payload falls back to w when wt is rejected and leaves no tail`() {
        val bytesA = "a much longer first payload, 第一份".toByteArray()
        val bytesB = "short".toByteArray()
        folder().write(NAME, bytesA)
        TempDirDocumentsProvider.modes.clear()
        TempDirDocumentsProvider.rejectTruncate = true

        folder().write(NAME, bytesB)

        assertEquals(listOf(NAME), dir.list()!!.sorted())
        assertEquals(bytesB.size.toLong(), File(dir, NAME).length())
        assertArrayEquals(bytesB, File(dir, NAME).readBytes())
        assertEquals("modes: ${TempDirDocumentsProvider.modes}", "wt", TempDirDocumentsProvider.modes.first())
        assertTrue("modes: ${TempDirDocumentsProvider.modes}", "w" in TempDirDocumentsProvider.modes)
    }

    @Test
    fun `6_P1j overwriting with a longer payload when wt is rejected writes exactly the new bytes`() {
        folder().write(NAME, "AAAA".toByteArray())
        TempDirDocumentsProvider.rejectTruncate = true
        val bytesB = "BBBBBBBB-longer, 第二份".toByteArray()

        folder().write(NAME, bytesB)

        assertEquals(listOf(NAME), dir.list()!!.sorted())
        assertArrayEquals(bytesB, File(dir, NAME).readBytes())
    }

    // 规律（round-trip）：不管原来有没有同名文件、原来多长、提供者认不认 "wt"，写完读回来都正好是新内容，且只有一个文件
    @Test
    fun `6_P1k property - after write the file holds exactly the new bytes`(): Unit = runBlocking {
        val prior = Arb.string(0..60).orNull(0.3)
        checkAll(PropTestConfig(seed = 20261222, iterations = 40), prior, Arb.string(0..60), Arb.boolean()) { old, new, reject ->
            dir.listFiles().orEmpty().forEach { it.delete() }
            TempDirDocumentsProvider.rejectTruncate = false
            if (old != null) folder().write(NAME, old.toByteArray())
            TempDirDocumentsProvider.rejectTruncate = reject

            folder().write(NAME, new.toByteArray())

            val label = "old=$old new=$new reject=$reject"
            assertEquals(label, listOf(NAME), dir.list()!!.sorted())
            assertArrayEquals(label, new.toByteArray(), File(dir, NAME).readBytes())
        }
    }

    private companion object {
        const val NAME = "tally-auto-2026-12-21.json"
        const val OTHER = "tally-auto-2026-12-20.json"
    }
}
