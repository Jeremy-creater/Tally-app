package app.tally.data

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.core.invest.Exchange
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.data.invest.ExchangeSaveResult
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.at
import app.tally.data.invest.rawRows
import app.tally.ledger.LedgerFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 第 7 版 → 第 8 版（货币兑换的一张空表和索引）：已有的数据一行一列都不能变。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class MigrationV7ToV8Test {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-7-8-test.db"
    private val investName = "migration-7-8-invest-test.db"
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

    private fun requireMigration() =
        assertTrue("no 7 -> 8 migration", Migrations.ALL.any { it.startVersion == 7 && it.endVersion == 8 })

    private fun migrate(file: String): SupportSQLiteDatabase {
        requireMigration()
        return helper.runMigrationsAndValidate(file, 8, true, *Migrations.ALL)
    }

    private fun openProduction(file: String = name): TallyDatabase =
        TallyDatabase.builder(context, file).build().also { opened += it }

    /** 第 7 版库里收支的 11 张表各写假数据，再删一行让 sqlite_sequence 不是平凡的。 */
    private fun seedCashbook(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden, icon) VALUES (1, NULL, 'EXPENSE', '餐饮', 0, 0, '🍜')")
        db.execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden, icon) VALUES (2, 1, 'EXPENSE', '零食水果', 0, 0, '🥤')")
        db.execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden, icon) VALUES (50, NULL, 'EXPENSE', '删掉的', 0, 0, '')")
        db.execSQL("DELETE FROM category WHERE id = 50")
        db.execSQL("INSERT INTO tag VALUES (1, '假标签')")
        db.execSQL(
            "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt, source) " +
                "VALUES (1, 'EXPENSE', 3000, 'USD', 420, 7142857, 2, 1796081400000, '假的备注', 1796081400001, 'WECHAT')",
        )
        db.execSQL("INSERT INTO entry_tag VALUES (1, 1)")
        db.execSQL("INSERT INTO category_budget VALUES (1, 500)")
        db.execSQL("INSERT INTO recurring_rule VALUES (4, 'EXPENSE', 2, 'CNY', 300000, '假的周期账', 'MONTHLY', 20800, 20830, 20830, 0, 7)")
        db.execSQL(
            "INSERT INTO pending_payment (id, identity, type, cents, merchant, occurredAt, createdAt, source) " +
                "VALUES (7, 'p7', 'EXPENSE', 800, '虚构便利店', 1, 2, 'WECHAT')",
        )
        db.execSQL("INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', 2, 1)")
        db.execSQL("INSERT INTO seen_notification VALUES ('s-auto', 5, 1)")
        db.execSQL("INSERT INTO unrecognized_notification VALUES (3, 'com.tencent.mm', '假标题', '假内容', 9)")
        db.execSQL("INSERT INTO setting VALUES ('rate.USD', '7123400')")
    }

    /** 投资账本的 5 张表和投资设置各写假数据。 */
    private fun seedInvest(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT INTO invest_market (id, name) VALUES (1, 'A股')")
        db.execSQL("INSERT INTO invest_portfolio (id, name, currency, targetBp, sortOrder, colorKey) VALUES (1, '组合A', 'CNY', 3500, 0, 'blue')")
        db.execSQL("INSERT INTO invest_security (id, portfolioId, marketId, name, code, sortOrder) VALUES (1, 1, 1, '沪深300ETF', '510300', 0)")
        db.execSQL(
            "INSERT INTO invest_trade (id, securityId, type, occurredAt, qtyE8, priceE6, fee, gross, note) " +
                "VALUES (9, 1, 'BUY', 1796081400000, 500000000000, 4080000, 20, 2040000, '定投')",
        )
        db.execSQL("INSERT INTO invest_price (id, securityId, priceE6, enteredAt) VALUES (2, 1, 4100000, 1796081500000)")
        db.execSQL("INSERT INTO setting VALUES ('invest.baseCurrency', 'CNY')")
        db.execSQL("INSERT INTO setting VALUES ('invest.rate.USD', '7200000')")
    }

    // 5.1
    @Test
    fun `migrating 7 to 8 keeps every row of a cashbook file and an investment file and adds one empty table`() {
        val cashbook = helper.createDatabase(name, 7)
        seedCashbook(cashbook)
        seedInvest(cashbook)
        val cashTables = tableNames(cashbook)
        val cashBefore = dump(cashbook, cashTables)
        assertEquals("16 tables and sqlite_sequence", 17, cashTables.size)
        assertEquals("the fixture fills every table", emptyList<String>(), cashBefore.filterValues { it.isEmpty() }.keys.toList())
        cashbook.close()
        val invest = helper.createDatabase(investName, 7)
        seedInvest(invest)
        val investBefore = dump(invest, tableNames(invest))
        invest.close()

        for ((file, before) in listOf(name to cashBefore, investName to investBefore)) {
            val after = migrate(file)
            assertEquals(8, after.version)
            assertEquals("$file tables", (before.keys + "invest_exchange").sorted(), tableNames(after))
            assertEquals("$file rows", before, dump(after, before.keys.toList()))
            assertEquals("$file new table", 0, count(after, "invest_exchange"))
            assertEquals(emptyList<Any>(), rows(after, "PRAGMA foreign_key_check"))
            after.close()
        }
    }

    // 5.2
    private fun opensAsVersion8(from: Int): Unit = runBlocking {
        val old = helper.createDatabase(name, from)
        val iconColumn = if (from >= 5) ", icon" else ""
        val iconValue = if (from >= 5) ", '🍚'" else ""
        old.execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden$iconColumn) VALUES (1, NULL, 'EXPENSE', '吃喝', 0, 0$iconValue)")
        old.execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden$iconColumn) VALUES (7, 1, 'EXPENSE', '自建', 0, 0$iconValue)")
        val entryColumns = "id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt"
        old.execSQL("INSERT INTO entry ($entryColumns) VALUES (1, 'EXPENSE', 3000, 'CNY', 3000, 1000000, 7, 1796081400000, '午饭', 1796081400001)")
        val entries = rows(old, "SELECT $entryColumns FROM entry")
        val categoryIds = rows(old, "SELECT id FROM category ORDER BY id")
        old.close()

        val room = openProduction()
        val db = room.openHelper.writableDatabase
        assertEquals(TALLY_DB_VERSION, db.version) // 生产版本已是 10；7→8 这一步本身在上面的测试里单独验
        assertEquals(entries, rows(db, "SELECT $entryColumns FROM entry"))
        assertEquals("no reseed", categoryIds, rows(db, "SELECT id FROM category ORDER BY id"))

        val repo = InvestRepository(room, { at("2026-12-11 10:00") }, Dispatchers.Default)
        val saved = repo.saveExchange(ExchangeDraft(CNY, USDT, "10000", "1389.47", at("2026-12-10 09:30"), "银行", "假的"))
        assertEquals(ExchangeSaveResult.Saved(1), saved)
        assertEquals(
            listOf(Exchange(1, at("2026-12-10 09:30"), CNY, 1_000_000, USDT, 138_947_000_000, "银行", "假的", fromExternal = false, toExternal = false)),
            repo.exchanges(),
        )
    }

    @Test
    fun `the production builder opens a v1 file as v8`() = opensAsVersion8(1)

    @Test
    fun `the production builder opens a v2 file as v8`() = opensAsVersion8(2)

    @Test
    fun `the production builder opens a v3 file as v8`() = opensAsVersion8(3)

    @Test
    fun `the production builder opens a v4 file as v8`() = opensAsVersion8(4)

    @Test
    fun `the production builder opens a v5 file as v8`() = opensAsVersion8(5)

    @Test
    fun `the production builder opens a v6 file as v8`() = opensAsVersion8(6)

    @Test
    fun `the production builder opens a v7 file as v8`() = opensAsVersion8(7)

    private fun columns(db: SupportSQLiteDatabase, table: String): List<List<String?>> =
        rows(db, "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info('$table') ORDER BY cid")

    /** 表上每个索引：是否唯一，加按顺序的列。 */
    private fun indexes(db: SupportSQLiteDatabase, table: String): List<String> {
        val list = db.query("SELECT name, \"unique\" FROM pragma_index_list('$table') ORDER BY name").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getInt(1)) }
        }
        return list.map { (index, unique) ->
            val cols = db.query("SELECT name FROM pragma_index_info('$index') ORDER BY seqno").use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }
            "$index unique=$unique $cols"
        }
    }

    private fun createSql(db: SupportSQLiteDatabase, table: String): List<String> =
        db.query("SELECT sql FROM sqlite_master WHERE tbl_name = '$table' AND sql IS NOT NULL ORDER BY type, name").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0).replace(Regex("\\s+"), " ").trim()) }
        }

    // 5.3
    @Test
    fun `the migrated v8 schema has the expected exchange table`() {
        requireMigration()
        helper.createDatabase(name, 7).close()
        val migrated = migrate(name)
        // 列名和备份里的 BackupExchange 一致。
        assertEquals(
            listOf("id", "occurredAt", "fromCurrency", "fromMinor", "toCurrency", "toMinor", "channel", "note"),
            columns(migrated, "invest_exchange").map { it.first()!!.substringAfter("=") },
        )
        assertEquals(
            listOf("index_invest_exchange_occurredAt_id unique=0 [occurredAt, id]"),
            indexes(migrated, "invest_exchange"),
        )
        assertTrue("ids are never reused", createSql(migrated, "invest_exchange").any { "AUTOINCREMENT" in it })
        migrated.close()

        fun schema(version: Int) = InstrumentationRegistry.getInstrumentation().context.assets
            .open("app.tally.data.TallyDatabase/$version.json")
            .use { JSONObject(it.readBytes().toString(Charsets.UTF_8)).getJSONObject("database") }
        fun byTable(entities: JSONArray): Map<String, String> =
            (0 until entities.length()).map { entities.getJSONObject(it) }.associate { it.getString("tableName") to it.toString() }
        val seven = byTable(schema(7).getJSONArray("entities"))
        val eight = schema(8)
        assertEquals(8, eight.getInt("version"))
        val eightTables = byTable(eight.getJSONArray("entities"))
        assertEquals(seven.keys + "invest_exchange", eightTables.keys)
        assertEquals(seven, eightTables.filterKeys { it in seven })
    }

    // A12
    @Test
    fun `on a migrated v7 file a deleted exchange id is never used again`(): Unit = runBlocking {
        helper.createDatabase(name, 7).close()
        val room = openProduction()
        val repo = InvestRepository(room, { at("2026-12-11 10:00") }, Dispatchers.Default)
        val draft = ExchangeDraft(CNY, USDT, "100", "13.89", at("2026-12-10 09:30"))

        val first = repo.saveExchange(draft)
        assertTrue("saved: $first", first is ExchangeSaveResult.Saved)
        val firstId = (first as ExchangeSaveResult.Saved).id
        repo.deleteExchange(firstId)
        assertEquals(emptyList<String>(), room.rawRows("SELECT id FROM invest_exchange"))

        val second = repo.saveExchange(draft)
        assertTrue("saved: $second", second is ExchangeSaveResult.Saved)
        val secondId = (second as ExchangeSaveResult.Saved).id
        assertTrue("$secondId must be greater than $firstId", secondId > firstId)
    }
}
