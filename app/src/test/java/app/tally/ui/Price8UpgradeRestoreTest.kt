package app.tally.ui

import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.data.AppBackupFiles
import app.tally.data.TallyDatabase
import app.tally.data.invest.priceId
import app.tally.data.meta.MetaDatabase
import app.tally.ledger.HubRestore
import app.tally.ledger.LedgerFiles.Companion.MARKER
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ledger.LedgerHub
import app.tally.ledger.liveIds
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** D2（F12-12）：旧版手机升级 → 记一个 8 位现价 → 整机备份 → 恢复：旧价格只乘一次 100，新价格原样，金额不变。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class Price8UpgradeRestoreTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val tallyHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @get:Rule
    val metaHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MetaDatabase::class.java)

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val invest = LedgerHub.fileName(2)

    private fun old(version: Int, name: String, seed: SupportSQLiteDatabase.() -> Unit) {
        val db = tallyHelper.createDatabase(name, version)
        db.seed()
        db.close()
    }

    private fun writePhone(version: Int) {
        h.files.stop(checkNotNull(h.container))
        h.files.cleanUp()
        old(version, TALLY) {}
        old(version, invest) {
            execSQL("INSERT INTO invest_portfolio (id, name, currency, targetBp, sortOrder, colorKey) VALUES (1, '人民币组', 'CNY', NULL, 0, NULL)")
            execSQL("INSERT INTO invest_security (id, portfolioId, marketId, name, code, sortOrder) VALUES (1, 1, NULL, '假ETF', '510300', 0)")
            execSQL(
                "INSERT INTO invest_trade (id, securityId, type, occurredAt, qtyE8, priceE6, fee, gross, note) " +
                    "VALUES (9, 1, 'BUY', 1772415000000, 100000000000, 4025000, 500, 402500, '假的定投')",
            )
            execSQL("INSERT INTO invest_price (id, securityId, priceE6, enteredAt) VALUES (2, 1, 4086000, 1796000000000)")
        }
        val meta = metaHelper.createDatabase(META, 1)
        listOf(Triple(1L, "生活账本", LedgerType.CASHBOOK), Triple(2L, "投资", LedgerType.INVESTMENT)).forEachIndexed { order, (id, name, type) ->
            meta.execSQL(
                "INSERT INTO ledger (id, name, type, color, icon, sortOrder, deleting) VALUES (?, ?, ?, ?, ?, ?, 0)",
                arrayOf<Any>(id, name, type.encode(), LedgerPalette.colors[order].key, LedgerDefaults.icon(type), order),
            )
        }
        meta.execSQL("INSERT INTO setting VALUES ('$MARKER', 'true')")
        meta.execSQL("INSERT INTO setting VALUES ('ledger.lastId', '2')")
        meta.execSQL("INSERT INTO setting VALUES ('target.ledgerId', '1')")
        meta.close()
        h.start()
    }

    private data class Figures(val trades: List<List<Long>>, val prices: List<Long>, val value: Long?, val net: Long)

    private fun figures(id: Long): Figures = h.on(id) { l ->
        val m = l.invest.snapshot().security(1).metrics
        Figures(
            l.db.investDao().allTrades().map { listOf(it.priceE8, it.qtyE8, it.gross, it.fee) },
            l.db.investDao().allPrices().sortedBy { it.id }.map { it.priceE8 },
            m.marketValueMinor,
            m.position.netInvestedMinor,
        )
    }

    private fun roundTrip(version: Int) {
        assertTrue("database not yet at 11", app.tally.data.Migrations.ALL.any { it.endVersion == 11 })
        writePhone(version)
        h.on(2) { l -> priceId(l.invest.enterPrice(1, 1_234_567)) }
        val expected = Figures(
            listOf(listOf(402_500_000, 100_000_000_000, 402_500, 500)),
            listOf(408_600_000, 1_234_567),
            1_235, // 1000 份 × 0.01234567 = 12.35
            403_000,
        )
        assertEquals(expected, figures(2))

        val file = tmp.newFile("full.json")
        val files = AppBackupFiles(h.hub, h.app.contentResolver) {}
        assertTrue(runBlocking { files.writeTo(Uri.fromFile(file)) })
        val decoded = runBlocking { files.readFrom(Uri.fromFile(file)) }
        assertTrue("$decoded", decoded is AppBackupDecodeResult.Full)
        assertEquals(HubRestore.Ok, runBlocking { h.hub.restoreAll((decoded as AppBackupDecodeResult.Full).backup) })
        h.restart()
        val restored = h.files.liveIds().last()
        assertTrue(restored > 2)
        assertEquals(expected, figures(restored))
    }

    @Test
    fun `D2 a version 8 phone`() = roundTrip(8)

    @Test
    fun `D2 a version 10 phone`() = roundTrip(10)
}
