package app.tally.data

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.core.invest.Exchange
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.ExchangeRate
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.data.invest.ExchangeSaveResult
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

/**
 * 第 8 版 → 第 9 版（兑换的换入金额从“分”改成放大 1e8 的整数，列名 toMinor → toE8）：金额值乘 1e6、其余一行一列都不能变。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class MigrationV8ToV9Test {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-8-9-test.db"
    private val investName = "migration-8-9-invest-test.db"
    private val opened = mutableListOf<TallyDatabase>()
    private val files = LedgerFiles(context)

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @Before
    fun clean() {
        files.cleanUp()
        context.deleteDatabase(name)
        context.deleteDatabase(investName)
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
        context.deleteDatabase(investName)
        files.cleanUp()
    }

    private fun rows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> =
        db.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add((0 until c.columnCount).map { "${c.getColumnName(it)}=${if (c.isNull(it)) null else c.getString(it)}" })
                }
            }
        }

    private fun count(db: SupportSQLiteDatabase, table: String): Int = db.query("SELECT COUNT(*) FROM $table").use { c ->
        c.moveToNext()
        c.getInt(0)
    }

    private fun tableNames(db: SupportSQLiteDatabase): List<String> =
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT IN ('room_master_table', 'android_metadata') ORDER BY name",
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /** [tables] 里每张表的每一行（每行带列名），排好序。 */
    private fun dump(db: SupportSQLiteDatabase, tables: List<String>): Map<String, List<String>> =
        tables.associateWith { table -> rows(db, "SELECT * FROM `$table`").map { it.toString() }.sorted() }


    private fun migrate(file: String): SupportSQLiteDatabase {
        assertTrue("no 8 -> 9 migration", Migrations.ALL.any { it.startVersion == 8 && it.endVersion == 9 })
        return helper.runMigrationsAndValidate(file, 9, true, *Migrations.ALL)
    }

    private fun openProduction(file: String = name): TallyDatabase =
        TallyDatabase.builder(context, file).build().also { opened += it }

    private fun seedV8(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT INTO invest_market (id, name) VALUES (1, 'A股')")
        db.execSQL("INSERT INTO invest_portfolio (id, name, currency, targetBp, sortOrder, colorKey) VALUES (1, '组合A', 'CNY', 3500, 0, 'blue')")
        db.execSQL("INSERT INTO setting VALUES ('invest.baseCurrency', 'CNY')")
        db.execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden, icon) VALUES (1, NULL, 'EXPENSE', '餐饮', 0, 0, '🍜')")
        db.execSQL(
            "INSERT INTO invest_exchange (id, occurredAt, fromCurrency, fromMinor, toCurrency, toMinor, channel, note) " +
                "VALUES (1, 1796081400000, 'CNY', 1000000, 'USDT', 138947, '银行', '假的')",
        )
        db.execSQL(
            "INSERT INTO invest_exchange (id, occurredAt, fromCurrency, fromMinor, toCurrency, toMinor, channel, note) " +
                "VALUES (2, 1796081460000, 'USDT', 50000, 'CNY', 361250, '', '')",
        )
        // 乘 1e6 会放不进整数的老数据（实际不会有）：原样不动，不能让 SQLite 悄悄变成小数
        db.execSQL(
            "INSERT INTO invest_exchange (id, occurredAt, fromCurrency, fromMinor, toCurrency, toMinor, channel, note) " +
                "VALUES (3, 1796081520000, 'CNY', 100, 'USD', 9500000000000, '', '')",
        )
    }

    @Test
    fun `migrating 8 to 9 turns every amount received into 1e-8 units and touches nothing else`() {
        val old = helper.createDatabase(name, 8)
        seedV8(old)
        val others = listOf("category", "setting", "invest_market", "invest_portfolio")
        val before = dump(old, others)
        val exchangeBefore = rows(old, "SELECT id, occurredAt, fromCurrency, fromMinor, toCurrency, channel, note FROM invest_exchange ORDER BY id")
        old.close()

        val after = migrate(name)
        assertEquals(9, after.version)
        assertEquals(before, dump(after, others))
        assertEquals(
            exchangeBefore,
            rows(after, "SELECT id, occurredAt, fromCurrency, fromMinor, toCurrency, channel, note FROM invest_exchange ORDER BY id"),
        )
        assertEquals(
            listOf("1:138947000000", "2:361250000000", "3:9500000000000"),
            rows(after, "SELECT id, toE8 FROM invest_exchange ORDER BY id").map { r -> r.joinToString(":") { it!!.substringAfter("=") } },
        )
        assertEquals("integers stay integers", listOf("integer"), rows(after, "SELECT DISTINCT typeof(toE8) FROM invest_exchange").map { it[0]!!.substringAfter("=") })
        after.close()
    }

    @Test
    fun `an old exchange keeps its rate after the upgrade, and a new one can hold 8 decimals`() = runBlocking {
        val old = helper.createDatabase(name, 8)
        seedV8(old)
        old.close()

        val room = openProduction()
        assertEquals(TALLY_DB_VERSION, room.openHelper.writableDatabase.version)
        val repo = InvestRepository(room, { at("2026-12-11 10:00") }, Dispatchers.Default)
        val kept = repo.exchanges().first { it.id == 1L }
        assertEquals(Exchange(1, 1796081400000, CNY, 1_000_000, USDT, 138_947_000_000, "银行", "假的"), kept)
        assertEquals(7_196_989L, ExchangeRate.of(kept))

        val saved = repo.saveExchange(ExchangeDraft(CNY, USDT, "7230.5", "1003.12345678", at("2026-12-10 09:30"), "", ""))
        assertEquals(ExchangeSaveResult.Saved(4), saved)
        assertEquals(100_312_345_678L, repo.exchanges().first { it.id == 4L }.toE8)
    }

    private fun columns(db: SupportSQLiteDatabase, table: String): List<List<String?>> =
        rows(db, "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info('$table') ORDER BY cid")

    private fun indexes(db: SupportSQLiteDatabase, table: String): List<String> =
        rows(db, "SELECT name, \"unique\" FROM pragma_index_list('$table') ORDER BY name").map { it.toString() }

    private fun createSql(db: SupportSQLiteDatabase, table: String): List<String> =
        db.query("SELECT sql FROM sqlite_master WHERE tbl_name = '$table' AND sql IS NOT NULL ORDER BY type, name").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0).replace(Regex("\\s+"), " ").trim()) }
        }

    // 第 10 版起生产库的“全新结构”已经多了资金表和兑换的两列，8→9 这一步升到的第 9 版结构不能再和它比；
    // “升级后结构等于全新结构”的检查移到 MigrationV9ToV10Test。这里只验第 9 版兑换表的列。
    @Test
    fun `the migrated version 9 exchange table has exactly these columns and keeps AUTOINCREMENT`() {
        helper.createDatabase(name, 8).close()
        val migrated = migrate(name)
        assertEquals(
            listOf("id", "occurredAt", "fromCurrency", "fromMinor", "toCurrency", "toE8", "channel", "note"),
            columns(migrated, "invest_exchange").map { it.first()!!.substringAfter("=") },
        )
        assertTrue("ids are never reused", createSql(migrated, "invest_exchange").any { "AUTOINCREMENT" in it })
        migrated.close()
    }
}
