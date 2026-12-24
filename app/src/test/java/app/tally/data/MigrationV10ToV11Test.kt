package app.tally.data

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.at
import app.tally.ledger.LedgerFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 第 10 版 → 第 11 版（F12-12）：两张表的价格列改名并乘 100，其他一格不变。全部假数据。 */
@RunWith(AndroidJUnit4::class)
class MigrationV10ToV11Test {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-10-11-test.db"
    private val other = "migration-10-11-other.db"
    private val opened = mutableListOf<TallyDatabase>()
    private val files = LedgerFiles(context)

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @Before
    fun clean() {
        files.cleanUp()
        context.deleteDatabase(name)
        context.deleteDatabase(other)
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        clean()
    }

    private fun rows(db: SupportSQLiteDatabase, sql: String): List<String> = db.query(sql).use { c ->
        buildList {
            while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { if (c.isNull(it)) "null" else c.getString(it) })
        }
    }

    private fun requireMigration() =
        assertTrue("no 10 -> 11 migration", Migrations.ALL.any { it.startVersion == 10 && it.endVersion == 11 })

    private fun migrate(file: String): SupportSQLiteDatabase {
        requireMigration()
        return helper.runMigrationsAndValidate(file, 11, true, *Migrations.ALL)
    }

    private fun open(file: String): TallyDatabase {
        requireMigration()
        return TallyDatabase.builder(context, file).build().also { opened += it }
    }

    private fun SupportSQLiteDatabase.securities() {
        execSQL("INSERT INTO invest_portfolio (id, name, currency, targetBp, sortOrder, colorKey) VALUES (1, '假组合', 'CNY', NULL, 0, NULL)")
        execSQL("INSERT INTO invest_security (id, portfolioId, marketId, name, code, sortOrder) VALUES (1, 1, NULL, '假ETF', '510300', 0)")
        execSQL("INSERT INTO invest_security (id, portfolioId, marketId, name, code, sortOrder) VALUES (2, 1, NULL, '假币', NULL, 1)")
    }

    private fun SupportSQLiteDatabase.trade(id: Long, security: Long, type: String, time: String, qty: Long, price: Long, fee: Long, gross: Long) =
        execSQL(
            "INSERT INTO invest_trade (id, securityId, type, occurredAt, qtyE8, priceE6, fee, gross, note) " +
                "VALUES ($id, $security, '$type', ${at(time)}, $qty, $price, $fee, $gross, '备注$id')",
        )

    private fun SupportSQLiteDatabase.price(id: Long, security: Long, price: Long) =
        execSQL("INSERT INTO invest_price (id, securityId, priceE6, enteredAt) VALUES ($id, $security, $price, ${at("2026-12-01 10:00")})")

    private fun seed(file: String, block: SupportSQLiteDatabase.() -> Unit) {
        val db = helper.createDatabase(file, 10)
        db.securities()
        db.block()
        db.close()
    }

    private val tradeColumns = "SELECT id, securityId, type, occurredAt, qtyE8, fee, gross, note FROM invest_trade ORDER BY id"
    private val priceColumns = "SELECT id, securityId, enteredAt FROM invest_price ORDER BY id"

    private fun SupportSQLiteDatabase.filled() {
        trade(1, 1, "BUY", "2026-03-02 09:00", 100_000_000_000, 4_025_000, 500, 402_500)
        trade(2, 1, "SELL", "2026-04-02 09:00", 20_000_000_000, 4_100_000, 100, 82_000)
        trade(3, 1, "DIVIDEND", "2026-05-02 09:00", 1_000_000_000, 0, 0, 0)
        trade(4, 2, "OPENING", "2026-01-01 00:00", 100_000_000, 100_000_000_000_000, 0, 10_000_000_000)
        trade(5, 2, "BUY", "2026-02-01 00:00", 100_000_000_000_000_000, 1, 0, 100_000)
        price(1, 1, 4_086_000)
        price(2, 2, 1)
        price(3, 2, 100_000_000_000_000)
    }

    // M1
    @Test
    fun `M1 every price is multiplied by 100 and nothing else changes`() {
        seed(name) { filled() }
        val db = helper.createDatabase(other, 10)
        db.securities()
        db.filled()
        val trades = rows(db, tradeColumns)
        val prices = rows(db, priceColumns)
        db.close()

        val after = migrate(name)
        assertEquals(11, after.version)
        assertEquals(trades, rows(after, tradeColumns))
        assertEquals(prices, rows(after, priceColumns))
        assertEquals(
            listOf("402500000", "410000000", "0", "10000000000000000", "100"),
            rows(after, "SELECT priceE8 FROM invest_trade ORDER BY id"),
        )
        assertEquals(listOf("408600000", "100", "10000000000000000"), rows(after, "SELECT priceE8 FROM invest_price ORDER BY id"))
        after.close()
    }

    // M2
    @Test
    fun `M2 a price too large to multiply saturates and stays an integer`() {
        seed(name) {
            trade(1, 1, "OPENING", "2026-01-01 00:00", 1, 92_233_720_368_547_758, 0, 100)
            trade(2, 1, "OPENING", "2026-01-02 00:00", 1, 92_233_720_368_547_759, 0, 100)
            price(1, 1, 92_233_720_368_547_758)
            price(2, 1, 92_233_720_368_547_759)
        }
        val after = migrate(name)
        val expected = listOf("9223372036854775800|integer", "${Long.MAX_VALUE}|integer")
        assertEquals(expected, rows(after, "SELECT priceE8, typeof(priceE8) FROM invest_trade ORDER BY id"))
        assertEquals(expected, rows(after, "SELECT priceE8, typeof(priceE8) FROM invest_price ORDER BY id"))
        after.close()
    }

    // M3
    @Test
    fun `M3 holdings, values and cash are the same cents after the upgrade`() {
        seed(name) {
            trade(1, 1, "BUY", "2026-03-02 09:00", 100_000_000_000, 4_025_000, 500, 402_500)
            price(1, 1, 4_086_000)
        }
        val db = open(name)
        val repo = InvestRepository(db, { at("2026-12-11 10:00") }, Dispatchers.Default)
        val snapshot = runBlocking { repo.snapshot() }
        val m = snapshot.security(1).metrics
        assertEquals(100_000_000_000, m.position.qtyE8)
        assertEquals(403_000L, m.position.netInvestedMinor)
        assertEquals(408_600L, m.marketValueMinor)
        assertEquals(5_600L, m.plMinor)
        assertEquals(403_000_000L, m.dilutedCostE8)
    }

    // M4
    @Test
    fun `M4 foreign keys hold, indices match a fresh database and new rows can be written`() {
        seed(name) { filled() }
        val after = migrate(name)
        val indices = "SELECT tbl_name, name FROM sqlite_master WHERE type = 'index' AND tbl_name IN ('invest_trade', 'invest_price') ORDER BY name"
        val fresh = helper.createDatabase(other, 11)
        assertEquals(rows(fresh, indices), rows(after, indices))
        fresh.close()
        assertEquals(emptyList<String>(), rows(after, "PRAGMA foreign_key_check"))
        after.execSQL("INSERT INTO invest_price (securityId, priceE8, enteredAt) VALUES (1, 1234567, 0)")
        assertEquals(listOf("4"), rows(after, "SELECT COUNT(*) FROM invest_price"))
        after.close()
    }

    // M5
    @Test
    fun `M5 an empty ledger file and a filled one each upgrade`() {
        helper.createDatabase(name, 10).close()
        seed(other) { filled() }
        val empty = migrate(name)
        assertEquals(listOf("0|0"), rows(empty, "SELECT (SELECT COUNT(*) FROM invest_trade), (SELECT COUNT(*) FROM invest_price)"))
        empty.close()
        val full = migrate(other)
        assertEquals(listOf("5|3"), rows(full, "SELECT (SELECT COUNT(*) FROM invest_trade), (SELECT COUNT(*) FROM invest_price)"))
        full.close()
    }
}
