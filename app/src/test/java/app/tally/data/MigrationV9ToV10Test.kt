package app.tally.data

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.Exchange
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.data.invest.CashSaveResult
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
 * 第 9 版 → 第 10 版（新增资金表 invest_cash；兑换表加“换出来源/换入去向”两列，老数据默认都是账本外）：
 * 老兑换的每一列一个字都不能变，新两列都是 1（账本外），其他表原样。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class MigrationV9ToV10Test {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-9-10-test.db"
    private val opened = mutableListOf<TallyDatabase>()
    private val files = LedgerFiles(context)

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @Before
    fun clean() {
        files.cleanUp()
        context.deleteDatabase(name)
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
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

    private fun tableNames(db: SupportSQLiteDatabase): List<String> =
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT IN ('room_master_table', 'android_metadata') ORDER BY name",
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    private fun dump(db: SupportSQLiteDatabase, tables: List<String>): Map<String, List<String>> =
        tables.associateWith { table -> rows(db, "SELECT * FROM `$table`").map { it.toString() }.sorted() }

    private fun columns(db: SupportSQLiteDatabase, table: String): List<List<String?>> =
        rows(db, "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info('$table') ORDER BY cid")

    private fun indexes(db: SupportSQLiteDatabase, table: String): List<String> =
        rows(db, "SELECT name, \"unique\" FROM pragma_index_list('$table') ORDER BY name").map { it.toString() }

    private fun createSql(db: SupportSQLiteDatabase, table: String): List<String> =
        db.query("SELECT sql FROM sqlite_master WHERE tbl_name = '$table' AND sql IS NOT NULL ORDER BY type, name").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0).replace(Regex("\\s+"), " ").trim()) }
        }

    private fun migrate(file: String): SupportSQLiteDatabase {
        assertTrue("no 9 -> 10 migration", Migrations.ALL.any { it.startVersion == 9 && it.endVersion == 10 })
        return helper.runMigrationsAndValidate(file, 10, true, *Migrations.ALL)
    }

    private fun openProduction(): TallyDatabase = TallyDatabase.builder(context, name).build().also { opened += it }

    private fun seedV9(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT INTO invest_market (id, name) VALUES (1, 'A股')")
        db.execSQL("INSERT INTO invest_portfolio (id, name, currency, targetBp, sortOrder, colorKey) VALUES (1, '组合A', 'CNY', 3500, 0, 'blue')")
        db.execSQL("INSERT INTO setting VALUES ('invest.baseCurrency', 'CNY')")
        db.execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden, icon) VALUES (1, NULL, 'EXPENSE', '餐饮', 0, 0, '🍜')")
        db.execSQL(
            "INSERT INTO invest_exchange (id, occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note) " +
                "VALUES (1, 1796081400000, 'CNY', 8000000, 'USDT', 1111122223333, '银行', '假的')",
        )
        db.execSQL(
            "INSERT INTO invest_exchange (id, occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note) " +
                "VALUES (2, 1796081460000, 'USDT', 50000, 'CNY', 361250000000, '', '')",
        )
    }

    @Test
    fun `migrating 9 to 10 keeps every old exchange column, sets both new flags to 1, and touches no other table`() {
        val old = helper.createDatabase(name, 9)
        seedV9(old)
        val others = listOf("category", "setting", "invest_market", "invest_portfolio")
        val before = dump(old, others)
        val exchangeBefore = rows(old, "SELECT id, occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note FROM invest_exchange ORDER BY id")
        old.close()

        val after = migrate(name)
        assertEquals(10, after.version)
        assertEquals(before, dump(after, others))
        assertEquals(
            exchangeBefore,
            rows(after, "SELECT id, occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note FROM invest_exchange ORDER BY id"),
        )
        assertEquals(
            listOf("1:1:1", "2:1:1"),
            rows(after, "SELECT id, fromExternal, toExternal FROM invest_exchange ORDER BY id").map { r -> r.joinToString(":") { it!!.substringAfter("=") } },
        )
        after.close()
    }

    @Test
    fun `the new cash table exists, is empty, and has its index`() {
        helper.createDatabase(name, 9).close()
        val after = migrate(name)
        assertTrue(tableNames(after).toString(), "invest_cash" in tableNames(after))
        assertEquals(0, after.query("SELECT COUNT(*) FROM invest_cash").use { it.moveToNext(); it.getInt(0) })
        assertEquals(
            listOf("id", "occurredAt", "kind", "currency", "amountE8", "channel", "note"),
            columns(after, "invest_cash").map { it.first()!!.substringAfter("=") },
        )
        assertTrue(indexes(after, "invest_cash").toString(), indexes(after, "invest_cash").any { "index_invest_cash_occurredAt_id" in it })
        assertTrue("ids are never reused", createSql(after, "invest_cash").any { "AUTOINCREMENT" in it })
        after.close()
    }

    @Test
    fun `the migrated schema equals a fresh current schema`() {
        helper.createDatabase(name, 9).close()
        // 第 11 版起全新的库比第 10 版多改了价格列名（PRD F12-12），这里升到现在的版本再比。
        val migrated = helper.runMigrationsAndValidate(name, TALLY_DB_VERSION, true, *Migrations.ALL)
        val fresh = inMemoryDb().also { opened += it }.openHelper.writableDatabase
        assertEquals(TALLY_DB_VERSION, fresh.version)
        assertEquals(tableNames(fresh), tableNames(migrated))
        for (table in tableNames(fresh)) {
            assertEquals("$table columns", columns(fresh, table), columns(migrated, table))
            assertEquals("$table indexes", indexes(fresh, table), indexes(migrated, table))
        }
        migrated.close()
    }

    @Test
    fun `after the upgrade production Room reads old exchanges as outside to outside and can save cash and a new style exchange`() = runBlocking {
        val old = helper.createDatabase(name, 9)
        seedV9(old)
        old.close()

        val room = openProduction()
        assertEquals(TALLY_DB_VERSION, room.openHelper.writableDatabase.version)
        val repo = InvestRepository(room, { at("2026-12-16 10:00") }, Dispatchers.Default)
        val kept = repo.exchanges().first { it.id == 1L }
        assertEquals(Exchange(1, 1796081400000, CNY, 8_000_000, USDT, 1_111_122_223_333, "银行", "假的", true, true), kept)

        val cash = repo.saveCash(CashDraft(CashKind.IN, CNY, "100000", at("2026-12-15 09:00"), "银行", "假的"))
        assertEquals(CashSaveResult.Saved(1), cash)
        val fresh = repo.saveExchange(ExchangeDraft(CNY, USDT, "80000", "11111.22223333", at("2026-12-15 10:00"), "", "", fromExternal = true, toExternal = false))
        assertEquals(ExchangeSaveResult.Saved(3), fresh)
        val saved = repo.exchanges().first { it.id == 3L }
        assertEquals(true to false, saved.fromExternal to saved.toExternal)
    }
}
