package app.tally.ledger

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.data.TallyDatabase
import app.tally.data.meta.Ledger
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerFiles.Companion.META
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.6.0 已经发布，手机上可能已有第 6 版的投资账本文件：升到第 7 版后它还是投资账本，本位币不丢。
 * 全部假数据、真文件。
 */
@RunWith(AndroidJUnit4::class)
class InvestLedgerUpgradeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private val investTables = listOf("invest_portfolio", "invest_market", "invest_security", "invest_trade", "invest_price")

    private fun file(id: Long) = LedgerHub.fileName(id)

    private fun createdId(result: LedgerCreateResult): Long {
        assertTrue("expected Created, got $result", result is LedgerCreateResult.Created)
        return (result as LedgerCreateResult.Created).id
    }

    /** 用 6.json 的结构建一个第 6 版的账本文件，只写这些 setting 行。 */
    private fun writeV6(name: String, settings: List<Pair<String, String>>) {
        val v6 = helper.createDatabase(name, 6)
        for ((key, value) in settings) v6.execSQL("INSERT INTO setting (`key`, value) VALUES (?, ?)", arrayOf(key, value))
        v6.close()
        assertEquals(6, files.userVersion(name))
    }

    /** 经过 hub 打开账本 [id] 的库（第一次读写时 Room 才升级），确认是第 7 版，返回它的投资表行数。 */
    private suspend fun openThroughHub(hub: LedgerHub, id: Long): Map<String, Int> = checkNotNull(
        hub.withLedger(id) { c ->
            val db = c.db.openHelper.writableDatabase
            // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
            assertEquals("ledger $id schema version", 11, db.version)
            investTables.associateWith { table -> db.query("SELECT COUNT(*) FROM $table").use { it.moveToNext(); it.getInt(0) } }
        },
    ) { "ledger $id not obtainable" }

    // M7-8.06
    @Test
    fun `a v6 investment ledger file missing from the registry is recovered as INVESTMENT with its base currency`() = runBlocking {
        files.stop(files.start())
        assertTrue(app.deleteDatabase(META))
        assertFalse(files.exists(META))
        writeV6(file(5), listOf(LedgerHub.KEY_BASE_CURRENCY to "USD"))

        val c = files.start()
        assertEquals(
            Ledger(5, "恢复的账本 5", LedgerType.INVESTMENT, LedgerPalette.colors.first().key, LedgerDefaults.icon(LedgerType.INVESTMENT), 1),
            c.hub.ledgers().single { it.id == 5L },
        )
        val counts = openThroughHub(c.hub, 5)
        files.stop(c)

        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(11, files.userVersion(file(5)))
        assertEquals("USD", files.setting(file(5), LedgerHub.KEY_BASE_CURRENCY))
        assertEquals(investTables.associateWith { 0 }, counts)
    }

    // M7-8.07
    @Test
    fun `a registered v6 investment ledger opens as v7 and keeps its settings`() = runBlocking {
        val c = files.start()
        val id = createdId(c.hub.create(LedgerType.INVESTMENT, "港股", baseCurrency = "HKD"))
        files.stop(c)
        files.put(file(id), "some.key", "假的设置")
        val settings = files.settings(file(id))
        assertEquals("HKD", settings.toMap()[LedgerHub.KEY_BASE_CURRENCY])
        assertTrue(app.deleteDatabase(file(id)))
        writeV6(file(id), settings)

        val again = files.start()
        val counts = openThroughHub(again.hub, id)
        assertEquals(LedgerType.INVESTMENT, again.hub.ledgers().single { it.id == id }.type)
        files.stop(again)

        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(11, files.userVersion(file(id)))
        assertEquals("HKD", files.setting(file(id), LedgerHub.KEY_BASE_CURRENCY))
        assertEquals(settings, files.settings(file(id)))
        assertEquals(investTables.associateWith { 0 }, counts)
    }
}
