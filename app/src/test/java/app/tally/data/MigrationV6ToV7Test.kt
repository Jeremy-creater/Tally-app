package app.tally.data

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.ledger.LedgerFiles
import app.tally.ledger.LedgerFiles.Companion.TALLY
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
 * 第 6 版 → 第 7 版（投资账本的五张空表）：只新建表和索引，手机上已有的数据一行一列都不能变。
 * 全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class MigrationV6ToV7Test {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-6-7-test.db"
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

    private val investTables = listOf("invest_portfolio", "invest_market", "invest_security", "invest_trade", "invest_price")

    /** 第 6 版就有的 11 张表，加 sqlite_sequence；值是排序列。 */
    private val oldTables = mapOf(
        "category" to "id",
        "entry" to "id",
        "tag" to "id",
        "entry_tag" to "entryId, tagId",
        "setting" to "`key`",
        "category_budget" to "categoryId",
        "recurring_rule" to "id",
        "pending_payment" to "id",
        "merchant_rule" to "merchant, type",
        "seen_notification" to "identity",
        "unrecognized_notification" to "id",
        "sqlite_sequence" to "name",
    )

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

    private fun dump(db: SupportSQLiteDatabase) = oldTables.mapValues { (table, order) -> rows(db, "SELECT * FROM $table ORDER BY $order") }

    private fun columns(db: SupportSQLiteDatabase) = oldTables.keys.filter { it != "sqlite_sequence" }.associateWith { table ->
        rows(db, "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info('$table') ORDER BY cid")
    }

    private fun tableNames(db: SupportSQLiteDatabase): List<String> =
        rows(db, "SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'invest%' ORDER BY name").map { it.single()!!.substringAfter("=") }

    /** 投资表和它们的索引在 sqlite_master 里的建表语句（空白统一成一个空格）。 */
    private fun investSchema(db: SupportSQLiteDatabase): List<String> = db.query(
        "SELECT type, name, tbl_name, sql FROM sqlite_master WHERE tbl_name LIKE 'invest%' ORDER BY type, name",
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                val sql = if (c.isNull(3)) "null" else c.getString(3).replace(Regex("\\s+"), " ").trim()
                add("${c.getString(0)}|${c.getString(1)}|${c.getString(2)}|$sql")
            }
        }
    }

    /** 每张投资表的外键：被引用的表、本表的列、被引用的列、删除时怎么办。 */
    private fun foreignKeys(db: SupportSQLiteDatabase): Map<String, List<String>> = investTables.associateWith { table ->
        db.query("SELECT \"table\", \"from\", \"to\", on_delete FROM pragma_foreign_key_list('$table') ORDER BY \"from\"").use { c ->
            buildList { while (c.moveToNext()) add("${c.getString(0)}.${c.getString(2)} <- ${c.getString(1)} ON DELETE ${c.getString(3)}") }
        }
    }

    /** 表上每个索引的列（按索引里的顺序）。 */
    private fun indexColumns(db: SupportSQLiteDatabase, table: String): List<List<String>> {
        val indexes = db.query("SELECT name FROM pragma_index_list('$table')").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        return indexes.map { index ->
            db.query("SELECT name FROM pragma_index_info('$index') ORDER BY seqno").use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }
        }
    }

    private fun requireMigration() =
        assertTrue("no 6 -> 7 migration", Migrations.ALL.any { it.startVersion == 6 && it.endVersion == 7 })

    private fun migrate(): SupportSQLiteDatabase {
        requireMigration()
        return helper.runMigrationsAndValidate(name, 7, true, *Migrations.ALL)
    }

    private fun openProduction(): TallyDatabase = TallyDatabase.builder(context, name).build().also { opened += it }

    private fun SupportSQLiteDatabase.category(id: Long, parentId: Long?, categoryName: String, type: String = "EXPENSE", icon: String? = null) {
        val values = listOf<Any?>(id, parentId, type, categoryName, 0, 0) + listOfNotNull(icon)
        val extra = if (icon == null) "" else ", icon"
        execSQL(
            "INSERT INTO category (id, parentId, type, name, sortOrder, hidden$extra) VALUES (${values.joinToString { "?" }})",
            values.toTypedArray(),
        )
    }

    /** 第 6 版库里 11 张表各写上假数据，再删一个分类让 sqlite_sequence 不是平凡的。M7-8.02 和 M7-8.05 共用。 */
    private fun seedAllTables(v6: SupportSQLiteDatabase) {
        v6.category(1, null, "餐饮", icon = "🍜")
        v6.category(2, 1, "零食水果", icon = "🥤")
        v6.category(3, null, "娱乐", icon = "🎮")
        v6.category(4, 3, "旅行出游", icon = "")
        v6.category(6, null, "工资", "INCOME", icon = "💼")
        v6.category(50, null, "删掉的", icon = "🏷️")
        v6.execSQL("DELETE FROM category WHERE id = 50")
        v6.execSQL("INSERT INTO tag VALUES (1, '假标签')")
        for ((id, category, source) in listOf(Triple(1, 2, null), Triple(2, 4, "WECHAT"), Triple(3, 6, "ALIPAY"))) {
            v6.execSQL(
                "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt, source) " +
                    "VALUES (?, 'EXPENSE', 3000, 'USD', 420, 7142857, ?, 1796081400000, '假的备注', 1796081400001, ?)",
                arrayOf<Any?>(id, category, source),
            )
        }
        v6.execSQL("INSERT INTO entry_tag VALUES (1, 1)")
        v6.execSQL("INSERT INTO category_budget VALUES (1, 500)")
        v6.execSQL("INSERT INTO recurring_rule VALUES (4, 'EXPENSE', 2, 'CNY', 300000, '假的周期账', 'MONTHLY', 20800, 20830, 20830, 0, 7)")
        v6.execSQL(
            "INSERT INTO pending_payment (id, identity, type, cents, merchant, occurredAt, createdAt, source) " +
                "VALUES (7, 'p7', 'EXPENSE', 800, '虚构便利店', 1, 2, 'WECHAT')",
        )
        v6.execSQL("INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', 2, 1)")
        v6.execSQL("INSERT INTO seen_notification VALUES ('s-auto', 5, 2)")
        v6.execSQL("INSERT INTO unrecognized_notification VALUES (3, 'com.tencent.mm', '假标题', '假内容', 9)")
        v6.execSQL("INSERT INTO setting VALUES ('rate.USD', '7123400')")
        v6.execSQL("INSERT INTO setting VALUES ('invest.baseCurrency', 'USD')")
        v6.execSQL("INSERT INTO setting VALUES ('some.key', 'x')")
    }

    // M7-8.01
    @Test
    fun `migrating 6 to 7 validates and creates five empty invest tables with their indexes`() {
        val v6 = helper.createDatabase(name, 6)
        v6.category(1, null, "餐饮", icon = "🍜")
        v6.execSQL(
            "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt) " +
                "VALUES (1, 'EXPENSE', 3000, 'CNY', 3000, 1000000, 1, 1796081400000, '午饭', 1796081400001)",
        )
        v6.close()

        val v7 = migrate()
        assertEquals(investTables.sorted(), tableNames(v7))
        for (table in investTables) assertEquals("$table rows", 0, count(v7, table))
        assertTrue(
            "invest_trade needs an index on (securityId, occurredAt, id): ${indexColumns(v7, "invest_trade")}",
            listOf("securityId", "occurredAt", "id") in indexColumns(v7, "invest_trade"),
        )
        assertTrue(
            "invest_price needs an index on (securityId, enteredAt): ${indexColumns(v7, "invest_price")}",
            listOf("securityId", "enteredAt") in indexColumns(v7, "invest_price"),
        )
        assertEquals(1, count(v7, "entry"))
        v7.close()
    }

    // M7-8.02
    @Test
    fun `nothing that existed before changes`() {
        val v6 = helper.createDatabase(name, 6)
        seedAllTables(v6)
        val before = dump(v6)
        val oldColumns = columns(v6)
        assertEquals("the fixture fills every old table", emptyList<String>(), before.filterValues { it.isEmpty() }.keys.toList())
        v6.close()

        val v7 = migrate()
        assertEquals(before, dump(v7))
        assertEquals(oldColumns, columns(v7))
        assertEquals(emptyList<Any>(), rows(v7, "PRAGMA foreign_key_check"))
        v7.execSQL("INSERT INTO category (parentId, type, name, sortOrder, hidden, icon) VALUES (NULL, 'EXPENSE', 'new', 0, 0, '')")
        assertEquals(listOf(listOf("id=51")), rows(v7, "SELECT id FROM category WHERE name = 'new'"))
        v7.close()
    }

    // M7-8.03
    @Test
    fun `the migrated schema equals a fresh v7 schema`() {
        requireMigration()
        helper.createDatabase(name, 6).close()
        val migrated = migrate()
        val fresh = inMemoryDb().also { opened += it }.openHelper.writableDatabase
        // 规格变化（M8-5、第 9 版）：现在全新的库是第 9 版，多了兑换表；这里仍然只比较第 7 版那五张表（第 10 版起又多了资金表）。
        assertEquals(TALLY_DB_VERSION, fresh.version)

        // 第 11 版只把价格列从 priceE6 改名为 priceE8（PRD F12-12）。
        val freshAsV7 = investSchema(fresh).map { it.replace("priceE8", "priceE6") }
        assertEquals(freshAsV7.filterNot { "|invest_exchange|" in it || "|invest_cash|" in it }, investSchema(migrated))
        val expectedKeys = mapOf(
            "invest_portfolio" to emptyList(),
            "invest_market" to emptyList(),
            "invest_security" to listOf(
                "invest_market.id <- marketId ON DELETE SET NULL",
                "invest_portfolio.id <- portfolioId ON DELETE RESTRICT",
            ),
            "invest_trade" to listOf("invest_security.id <- securityId ON DELETE CASCADE"),
            "invest_price" to listOf("invest_security.id <- securityId ON DELETE CASCADE"),
        )
        assertEquals(expectedKeys, foreignKeys(fresh))
        assertEquals(expectedKeys, foreignKeys(migrated))
        migrated.close()

        fun schema(version: Int) = InstrumentationRegistry.getInstrumentation().context.assets
            .open("app.tally.data.TallyDatabase/$version.json")
            .use { JSONObject(it.readBytes().toString(Charsets.UTF_8)).getJSONObject("database") }
        fun byTable(entities: JSONArray): Map<String, String> =
            (0 until entities.length()).map { entities.getJSONObject(it) }.associate { it.getString("tableName") to it.toString() }
        val six = byTable(schema(6).getJSONArray("entities"))
        val seven = schema(7)
        assertEquals(7, seven.getInt("version"))
        val sevenTables = byTable(seven.getJSONArray("entities"))
        assertEquals(six.keys + investTables, sevenTables.keys)
        assertEquals(six, sevenTables.filterKeys { it in six })
    }

    // M7-8.04
    private fun opensAsVersion7(from: Int) {
        val old = helper.createDatabase(name, from)
        val icon = if (from >= 5) "🍚" else null
        old.category(1, null, "吃喝", icon = icon)
        old.category(7, 1, "自建", icon = icon)
        old.execSQL(
            "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt) " +
                "VALUES (1, 'EXPENSE', 3000, 'CNY', 3000, 1000000, 7, 1796081400000, '午饭', 1796081400001)",
        )
        val entryColumns = "id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt"
        val entries = rows(old, "SELECT $entryColumns FROM entry")
        val categoryIds = rows(old, "SELECT id FROM category ORDER BY id")
        old.close()

        val db = openProduction().openHelper.writableDatabase
        // 规格变化（M8-5、第 9 版）：生产构建现在升级到第 9 版，多了一张兑换空表；这里要测的行为不变。
        assertEquals(TALLY_DB_VERSION, db.version)
        assertEquals(entries, rows(db, "SELECT $entryColumns FROM entry"))
        assertEquals("no reseed", categoryIds, rows(db, "SELECT id FROM category ORDER BY id"))
        assertEquals((investTables + "invest_exchange" + "invest_cash").sorted(), tableNames(db))
        for (table in investTables) assertEquals("$table rows", 0, count(db, table))
    }

    @Test
    fun `the production builder opens a v1 file as v7`() = opensAsVersion7(1)

    @Test
    fun `the production builder opens a v2 file as v7`() = opensAsVersion7(2)

    @Test
    fun `the production builder opens a v3 file as v7`() = opensAsVersion7(3)

    @Test
    fun `the production builder opens a v4 file as v7`() = opensAsVersion7(4)

    @Test
    fun `the production builder opens a v5 file as v7`() = opensAsVersion7(5)

    @Test
    fun `the production builder opens a v6 file as v7`() = opensAsVersion7(6)

    // M7-8.05
    @Test
    fun `a real v6 tally db opened through the hub is unchanged apart from the version`() {
        assertTrue(!files.exists(LedgerFiles.META))
        val v6 = helper.createDatabase(TALLY, 6)
        seedAllTables(v6)
        v6.close()
        val before = files.dump(TALLY)
        assertTrue(before.isNotEmpty())

        files.stop(files.start())

        // 规格变化（M8-5）：经过 hub 打开会升到第 10 版。
        assertEquals(TALLY_DB_VERSION, files.userVersion(TALLY))
        assertEquals(before, files.dump(TALLY))
        for (table in investTables) assertEquals("$table rows", 0, files.count(TALLY, table))
    }

    private fun investDump(db: SupportSQLiteDatabase): Map<String, List<List<String?>>> =
        investTables.associateWith { rows(db, "SELECT * FROM $it ORDER BY id") }

    // M7-8.08
    @Test
    fun `foreign keys - deleting a market clears the label, a portfolio with securities cannot go, a security takes its history`() {
        val room = inMemoryDb().also { opened += it }
        val db = room.openHelper.writableDatabase
        // 规格变化（M8-5）：全新的库是第 9 版。
        assertEquals(TALLY_DB_VERSION, db.version)
        db.execSQL("INSERT INTO invest_market (id, name) VALUES (1, 'A股')")
        db.execSQL("INSERT INTO invest_portfolio (id, name, currency, targetBp, sortOrder) VALUES (1, '组合A', 'CNY', 3500, 0)")
        db.execSQL("INSERT INTO invest_security (id, portfolioId, marketId, name, code, sortOrder) VALUES (1, 1, 1, '沪深300ETF', '510300', 0)")
        db.execSQL("INSERT INTO invest_security (id, portfolioId, marketId, name, code, sortOrder) VALUES (2, 1, NULL, '某ETF', '159001', 1)")
        val trade = "INSERT INTO invest_trade (id, securityId, type, occurredAt, qtyE8, priceE8, fee, gross) VALUES "
        db.execSQL("$trade (1, 1, 'BUY', 1796081400000, 500000000000, 408000000, 20, 2040000)")
        db.execSQL("$trade (2, 1, 'SELL', 1796081460000, 100000000000, 408600000, 0, 408600)")
        db.execSQL("$trade (3, 2, 'BUY', 1796081400000, 10000000000, 100000000, 0, 10000)")
        db.execSQL("INSERT INTO invest_price (id, securityId, priceE8, enteredAt) VALUES (1, 1, 410000000, 1796081500000)")
        db.execSQL("INSERT INTO invest_price (id, securityId, priceE8, enteredAt) VALUES (2, 2, 101000000, 1796081500000)")

        // (a)
        db.execSQL("DELETE FROM invest_market WHERE id = 1")
        assertEquals(listOf(listOf("id=1", "marketId=null")), rows(db, "SELECT id, marketId FROM invest_security WHERE id = 1"))
        assertEquals(2, count(db, "invest_security"))

        // (b)
        val beforePortfolioDelete = investDump(db)
        runBlocking { expectConstraintViolation { db.execSQL("DELETE FROM invest_portfolio WHERE id = 1") } }
        assertEquals(beforePortfolioDelete, investDump(db))

        // (c)
        val s2Trades = rows(db, "SELECT * FROM invest_trade WHERE securityId = 2 ORDER BY id")
        val s2Prices = rows(db, "SELECT * FROM invest_price WHERE securityId = 2 ORDER BY id")
        db.execSQL("DELETE FROM invest_security WHERE id = 1")
        assertEquals(0, count(db, "invest_trade WHERE securityId = 1"))
        assertEquals(0, count(db, "invest_price WHERE securityId = 1"))
        assertEquals(s2Trades, rows(db, "SELECT * FROM invest_trade ORDER BY id"))
        assertEquals(s2Prices, rows(db, "SELECT * FROM invest_price ORDER BY id"))
        assertEquals(0, count(db, "invest_trade WHERE securityId NOT IN (SELECT id FROM invest_security)"))
        assertEquals(0, count(db, "invest_price WHERE securityId NOT IN (SELECT id FROM invest_security)"))
    }

    // M7-8.09
    @Test
    fun `fresh databases - the cashbook is seeded, the investment one is empty, both v7`() {
        val cashbook = inMemoryDb().also { opened += it }.openHelper.writableDatabase
        val invest = TallyDatabase.builder(context, null, seed = false).build().also { opened += it }.openHelper.writableDatabase
        // 规格变化（M8-5）：全新的库是第 9 版。
        assertEquals(TALLY_DB_VERSION, cashbook.version)
        assertEquals(TALLY_DB_VERSION, invest.version)
        assertEquals(60, count(cashbook, "category"))
        assertEquals(0, count(invest, "category"))
        for (table in investTables) {
            assertEquals("cashbook $table", 0, count(cashbook, table))
            assertEquals("invest $table", 0, count(invest, table))
        }
    }
}
