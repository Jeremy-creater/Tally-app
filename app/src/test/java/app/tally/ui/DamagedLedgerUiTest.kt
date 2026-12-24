package app.tally.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.ledger.LedgerType
import app.tally.data.BackupRepository
import app.tally.data.inMemoryDb
import app.tally.ledger.HubBackup
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ledger.LedgerHub
import app.tally.ledger.liveNames
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 当前账本的库文件坏了（M8 WI-7 起不再删掉换空库）：App 不能一打开就闪退，
 * 要说清楚、文件原样留着，还能换账本、从备份恢复。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class DamagedLedgerUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val damaged = hasText("这本账本读不出来")
    private fun untouched(name: String) = hasText("账本「$name」的数据文件损坏，或者打不开。这个文件原样留在手机里，没有删除也没有改动。")
    private fun inDialog(text: String): SemanticsMatcher = hasText(text, substring = true) and hasAnyAncestor(isDialog())

    /** 把库文件整个换成乱码。 */
    private fun garble(name: String): ByteArray {
        val bytes = ByteArray(8192) { (it * 31 + 7).toByte() }
        for (suffix in listOf("-wal", "-shm", "-journal")) h.files.path(name + suffix).delete()
        h.files.path(name).writeBytes(bytes)
        return bytes
    }

    /** 像进程结束：关掉 hub；做 [damage]；再打开。 */
    private fun <T> whileClosed(damage: () -> T): T {
        h.files.stop(checkNotNull(h.container))
        val result = damage()
        h.start()
        return result
    }

    private fun assertBytes(name: String, bytes: ByteArray) = assertArrayEquals(bytes, h.files.path(name).readBytes())

    @Test
    fun `starting on a damaged ledger shows why and lets the user switch away`() {
        val travel = h.create("旅行")
        h.add(1, 100, note = "假午饭")
        h.switchTo(travel)
        val name = LedgerHub.fileName(travel)
        val bytes = whileClosed { garble(name) }

        h.launch()

        h.see("说明", damaged)
        h.see("哪一本、文件没动", untouched("旅行"))
        h.see("从备份恢复的按钮", tappable("从备份恢复"))
        h.switchLedger("旅行", "生活账本")
        h.see("别的账本照常", hasText("假午饭", substring = true))
        assertEquals(0, h.count(damaged))
        assertBytes(name, bytes)
    }

    @Test
    fun `switching to a damaged ledger shows the same screen and switching back works`() {
        val travel = h.create("旅行")
        val name = LedgerHub.fileName(travel)
        val bytes = whileClosed { garble(name) }
        h.launch()
        h.see("首页", homeTab)

        h.switchLedger("生活账本", "旅行")

        h.see("说明", damaged)
        h.see("哪一本", untouched("旅行"))
        h.switchLedger("旅行", "生活账本")
        h.see("首页", homeTab)
        assertBytes(name, bytes)
    }

    @Test
    fun `an investment ledger with damaged pages also shows the screen`() {
        val id = h.create("A股", LedgerType.INVESTMENT)
        h.switchTo(id)
        val name = LedgerHub.fileName(id)
        val bytes = whileClosed {
            val b = h.files.path(name).readBytes()
            for (i in 4096 until b.size) b[i] = 0xAB.toByte()
            for (suffix in listOf("-wal", "-shm", "-journal")) h.files.path(name + suffix).delete()
            h.files.path(name).writeBytes(b)
            b
        }

        h.launch()

        h.see("哪一本", untouched("A股"))
        assertBytes(name, bytes)
    }

    @Test
    fun `a ledger made by a newer version shows the screen instead of crashing`() {
        val travel = h.create("旅行")
        h.switchTo(travel)
        val name = LedgerHub.fileName(travel)
        whileClosed {
            h.files.raw(name) { it.version = 99 }
        }

        h.launch()

        h.see("哪一本", untouched("旅行"))
        assertEquals(99, h.files.userVersion(name))
    }

    @Test
    fun `the app lock still comes first on a damaged ledger`() {
        val name = LedgerHub.fileName(1)
        runBlocking { checkNotNull(h.container).lockSettings.setPin("123456") }
        whileClosed { garble(name) }

        h.launch()

        h.see("锁屏", hasText("输入密码"))
        assertEquals(0, h.count(damaged))
        h.enterPin("123456")
        h.see("解锁后看到说明", damaged)
    }

    @Test
    fun `a full backup can be restored from the damaged screen`() {
        val travel = h.create("旅行")
        h.add(travel, 4500, note = "假车票")
        h.switchTo(travel)
        val file = tmp.newFile("full.json")
        file.writeText(AppBackupCodec.encode(runBlocking { (h.hub.backupAll() as HubBackup.Ok).backup }))
        whileClosed { garble(LedgerHub.fileName(travel)) }
        h.launch()
        h.see("说明", damaged)

        h.pick("从备份恢复", file)
        h.see("确认框", inDialog("将被删掉的账本：生活账本、旅行"))
        h.tap("恢复", tappable("恢复"))

        h.see("恢复完成", inDialog("已恢复 2 本账本"))
        h.tap("知道了", tappable("知道了"))
        h.see("回到旅行账本", ledgerButton("旅行"))
        h.see("账回来了", hasText("假车票", substring = true))
        assertEquals(listOf("生活账本", "旅行"), h.files.liveNames())
    }

    @Test
    fun `an old backup aimed at the damaged ledger fails honestly and leaves the file`() {
        val file = tmp.newFile("v5.json")
        val source = inMemoryDb()
        runBlocking {
            UiFixture.seedFDec(source)
            BackupRepository(source, h.app.contentResolver, clock = { UiFixture.now }).writeTo(android.net.Uri.fromFile(File(file.path)))
        }
        source.close()
        val bytes = whileClosed { garble(TALLY) }
        h.launch()
        h.see("说明", damaged)

        h.pick("从备份恢复", file)
        h.see("确认框", inDialog("账本「生活账本」"))
        h.tap("恢复", tappable("恢复"))

        h.see("说实话", inDialog("恢复失败：账本「生活账本」读不出来，旧版备份写不进去。现有数据没有改动"))
        assertBytes(TALLY, bytes)
    }

    @Test
    fun `a file that is not a backup says so on the damaged screen`() {
        whileClosed { garble(TALLY) }
        val file = tmp.newFile("x.json")
        file.writeText("hello")
        h.launch()
        h.see("说明", damaged)

        h.pick("从备份恢复", file)

        h.see("读不了的原因", hasText("文件已损坏，没法恢复"))
    }
}
