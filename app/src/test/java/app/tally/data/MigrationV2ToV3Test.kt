package app.tally.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 第 2 版 → 第 3 版（自动记账的四张新表）：手机上已有的数据一行、一列、一个自增计数都不能变；新表是空的。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class MigrationV2ToV3Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-2-3-test.db"
    private val opened = mutableListOf<TallyDatabase>()

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
    }

    private val oldTables = mapOf(
        "category" to "id",
        "entry" to "id",
        "tag" to "id",
        "entry_tag" to "entryId, tagId",
        "setting" to "`key`",
        "category_budget" to "categoryId",
        "recurring_rule" to "id",
        "sqlite_sequence" to "name",
    )

    private val newTables = listOf("pending_payment", "merchant_rule", "seen_notification", "unrecognized_notification")

    private fun rows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> =
        db.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add((0 until c.columnCount).map { "${c.getColumnName(it)}=${if (c.isNull(it)) null else c.getString(it)}" })
                }
            }
        }

    /** 分类表按旧列名逐个取：第 5 版多的图标列另有测试。 */
    private fun columnsOf(table: String) = if (table == "category") "id, parentId, type, name, sortOrder, hidden" else "*"

    private fun dump(db: SupportSQLiteDatabase) =
        oldTables.mapValues { (table, order) -> rows(db, "SELECT ${columnsOf(table)} FROM $table ORDER BY $order") }

    private fun count(db: SupportSQLiteDatabase, table: String): Int =
        db.query("SELECT COUNT(*) FROM $table").use { c -> c.moveToFirst(); c.getInt(0) }

    private fun SupportSQLiteDatabase.entry(id: Long?, currency: String, original: Long, rate: Long, cny: Long, categoryId: Long, note: String) =
        execSQL(
            "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt) " +
                "VALUES (?, 'EXPENSE', ?, ?, ?, ?, ?, 1796081400000, ?, 1796081400001)",
            arrayOf<Any?>(id, cny, currency, original, rate, categoryId, note),
        )

    private fun SupportSQLiteDatabase.recurring(id: Long?, handled: Long?, generated: Long?, paused: Int, note: String) = execSQL(
        "INSERT INTO recurring_rule (id, type, categoryId, currency, originalCents, note, frequency, startDay, " +
            "handledThroughDay, lastGeneratedDay, paused, createdAt) " +
            "VALUES (?, 'EXPENSE', 2, 'CNY', 300000, ?, 'MONTHLY', 20800, ?, ?, ?, 7)",
        arrayOf<Any?>(id, note, handled, generated, paused),
    )

    /** 用原始 SQL 造一份第 2 版的库内容（假数据）。 */
    private fun fill(db: SupportSQLiteDatabase, notes: List<String>, cents: Long) {
        db.execSQL("INSERT INTO category VALUES (1, NULL, 'EXPENSE', '餐饮', 0, 0)")
        db.execSQL("INSERT INTO category VALUES (2, 1, 'EXPENSE', '三餐', 0, 0)")
        db.execSQL("INSERT INTO category VALUES (3, NULL, 'EXPENSE', '自建''分类', 1, 1)")
        db.execSQL("INSERT INTO category VALUES (4, NULL, 'INCOME', '工资', 0, 0)")
        db.execSQL("INSERT INTO tag VALUES (1, '旅行')")
        db.execSQL("INSERT INTO tag VALUES (5, '日本')")
        db.entry(1, "USD", 1050, 7_123_400, 7480, 2, "usd")
        db.entry(2, "CNY", cents, 1_000_000, cents, 3, "")
        notes.forEachIndexed { i, note -> db.entry(3L + i, "CNY", cents, 1_000_000, cents, 1L + i % 3, note) }
        db.execSQL("INSERT INTO entry_tag VALUES (1, 1)")
        db.execSQL("INSERT INTO entry_tag VALUES (2, 5)")
        db.execSQL("INSERT INTO category_budget VALUES (1, ?)", arrayOf<Any?>(cents))
        db.execSQL("INSERT INTO category_budget VALUES (3, 200)")
        db.recurring(1, null, null, 0, notes.firstOrNull().orEmpty())
        db.recurring(4, 20830, 20830, 1, "房租")
        listOf(
            "rate.USD" to "7123400",
            "budget.total" to "500000",
            "lastCategory.EXPENSE" to "2",
            "lastCategory.INCOME" to "4",
            "lock.enabled" to "true",
            "lock.pinHash" to "fake-hash",
        ).forEach { (k, v) -> db.execSQL("INSERT INTO setting VALUES (?, ?)", arrayOf<Any?>(k, v)) }
    }

    private fun migrate(): SupportSQLiteDatabase {
        assertTrue("no 2 -> 3 migration", Migrations.ALL.any { it.startVersion == 2 && it.endVersion == 3 })
        return helper.runMigrationsAndValidate(name, 3, true, *Migrations.ALL)
    }

    private fun openProduction(): TallyDatabase = TallyDatabase.builder(context, name).build().also { opened += it }

    // M33-01
    @Test
    fun `migration keeps every v2 row and id counter and adds four empty tables`(): Unit = runBlocking {
        val notes = Arb.list(Arb.element("", "午饭", "说\"好\"", "it's", "🍜🎉", "a,b\nc", "%_\\"), 0..12)
        checkAll(PropTestConfig(iterations = 20), notes, Arb.long(1L..1_000_000_000L)) { n, cents ->
            context.deleteDatabase(name)
            val v2 = helper.createDatabase(name, 2)
            fill(v2, n, cents)
            val before = dump(v2)
            v2.close()
            assertEquals(n.size + 2, before.getValue("entry").size)
            assertEquals(2, before.getValue("recurring_rule").size)

            val v3 = migrate()
            assertEquals(before, dump(v3))
            for (table in newTables) assertEquals(table, 0, count(v3, table))
            assertEquals(emptyList<Any>(), rows(v3, "SELECT * FROM setting WHERE `key` LIKE 'auto.%'"))
            assertEquals(emptyList<Any>(), rows(v3, "PRAGMA foreign_key_check"))
            v3.close()
        }
    }

    // M33-02
    @Test
    fun `ids freed before the upgrade are not handed out again`() {
        val v2 = helper.createDatabase(name, 2)
        v2.execSQL("INSERT INTO category VALUES (1, NULL, 'EXPENSE', '餐饮', 0, 0)")
        v2.execSQL("INSERT INTO category VALUES (2, 1, 'EXPENSE', '三餐', 0, 0)")
        repeat(9) { v2.entry(null, "CNY", 100, 1_000_000, 100, 1, "") }
        v2.execSQL("DELETE FROM entry WHERE id = 9")
        repeat(5) { v2.recurring(null, null, null, 0, "") }
        v2.execSQL("DELETE FROM recurring_rule WHERE id = 5")
        v2.close()

        val v3 = migrate()
        v3.entry(null, "CNY", 100, 1_000_000, 100, 1, "new")
        v3.recurring(null, null, null, 0, "new")
        assertEquals(listOf(listOf("id=10")), rows(v3, "SELECT id FROM entry WHERE note = 'new'"))
        assertEquals(listOf(listOf("id=6")), rows(v3, "SELECT id FROM recurring_rule WHERE note = 'new'"))
        v3.close()
    }

    private fun opensAsVersion3WithRowsIntact(from: Int) {
        val old = helper.createDatabase(name, from)
        old.execSQL("INSERT INTO category VALUES (1, NULL, 'EXPENSE', '餐饮', 0, 0)")
        old.entry(1, "CNY", 3000, 1_000_000, 3000, 1, "午饭")
        old.execSQL("INSERT INTO setting VALUES ('lock.enabled', 'true')")
        val tables = listOf("category", "entry", "tag", "entry_tag", "setting", "sqlite_sequence")
        fun snapshot(db: SupportSQLiteDatabase) = tables.associateWith { rows(db, "SELECT ${columnsOf(it)} FROM $it ORDER BY 1") }
        val before = snapshot(old)
        old.close()

        val db = openProduction().openHelper.writableDatabase
        // 规格变化（M4-1）：生产构建升级到第 4 版，账目只多一个空的来源列。
        // 规格变化（M5-2）：升级到第 5 版，分类多一个图标列。
        // 规格变化（M51-1）：两个默认子分类改名，现在是第 6 版。
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(TALLY_DB_VERSION, db.version)
        assertEquals(before + ("entry" to before.getValue("entry").map { it + "source=null" }), snapshot(db))
        assertEquals("no reseed", 1, count(db, "category"))
        for (table in newTables) assertEquals(table, 0, count(db, table))
    }

    // M33-03
    @Test
    fun `the production builder opens a v2 file`() = opensAsVersion3WithRowsIntact(2)

    // M33-03
    @Test
    fun `the new DAO reads nothing from an upgraded file`(): Unit = runBlocking {
        helper.createDatabase(name, 2).close()
        val dao = openProduction().notificationDao()
        assertEquals(emptyList<Any>(), dao.pending())
        assertEquals(emptyList<Any>(), dao.merchantRules())
        assertEquals(emptyList<Any>(), dao.seenAll())
        assertEquals(emptyList<Any>(), dao.unrecognized())
    }

    // M33-03
    @Test
    fun `the production builder opens a v1 file`() = opensAsVersion3WithRowsIntact(1)

    private fun upgraded(): SupportSQLiteDatabase {
        val v2 = helper.createDatabase(name, 2)
        v2.execSQL("INSERT INTO category VALUES (1, NULL, 'EXPENSE', '交通', 0, 0)")
        v2.execSQL("INSERT INTO category VALUES (2, 1, 'EXPENSE', '打车', 0, 0)")
        v2.execSQL("INSERT INTO category VALUES (3, NULL, 'EXPENSE', '学习', 1, 0)")
        v2.close()
        val db = openProduction().openHelper.writableDatabase
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(TALLY_DB_VERSION, db.version)
        return db
    }

    private fun SupportSQLiteDatabase.pending(identity: String) = execSQL(
        "INSERT INTO pending_payment (identity, type, cents, merchant, occurredAt, createdAt) VALUES (?, 'EXPENSE', 800, '虚构超市', 1, 2)",
        arrayOf<Any?>(identity),
    )

    private fun SupportSQLiteDatabase.merchant(type: String, categoryId: Long, merchant: String = "虚构超市") = execSQL(
        "INSERT INTO merchant_rule (merchant, type, categoryId, trusted) VALUES (?, ?, ?, 0)",
        arrayOf<Any?>(merchant, type, categoryId),
    )

    private fun SupportSQLiteDatabase.seen(identity: String) =
        execSQL("INSERT INTO seen_notification (identity, seenAt, entryId) VALUES (?, 1, NULL)", arrayOf<Any?>(identity))

    // M33-04
    @Test
    fun `pending and seen identities are unique`() {
        val db = upgraded()
        db.pending("k1")
        assertThrows(SQLiteConstraintException::class.java) { db.pending("k1") }
        db.pending("k2")
        assertEquals(2, count(db, "pending_payment"))
        db.seen("k1")
        assertThrows(SQLiteConstraintException::class.java) { db.seen("k1") }
        assertEquals(1, count(db, "seen_notification"))
    }

    // M33-04
    @Test
    fun `one merchant rule per merchant and type, pointing at an existing category`() {
        val db = upgraded()
        db.merchant("EXPENSE", 1)
        assertThrows(SQLiteConstraintException::class.java) { db.merchant("EXPENSE", 3) }
        db.merchant("INCOME", 1)
        assertThrows(SQLiteConstraintException::class.java) { db.merchant("EXPENSE", 999, "虚构书店") }
        assertEquals(2, count(db, "merchant_rule"))
    }

    // M33-04
    @Test
    fun `deleting a category removes the merchant rules pointing at it and its children only`() {
        val db = upgraded()
        db.merchant("EXPENSE", 2, "虚构车行")
        db.merchant("EXPENSE", 3, "虚构书店")
        db.execSQL("DELETE FROM category WHERE id = 1")
        assertEquals(listOf(listOf("merchant=虚构书店")), rows(db, "SELECT merchant FROM merchant_rule"))
        db.execSQL("DELETE FROM category WHERE id = 3")
        assertEquals(0, count(db, "merchant_rule"))
    }

    // 计划里列的列和索引。
    @Test
    fun `new tables have exactly the planned columns and indices`() {
        val db = upgraded()
        fun columns(table: String) = db.query("PRAGMA table_info($table)").use { c ->
            buildList {
                while (c.moveToNext()) {
                    val required = c.getInt(c.getColumnIndexOrThrow("notnull")) == 1
                    add("${c.getString(1)} ${c.getString(2)}${if (required) "" else "?"}")
                }
            }.toSet()
        }
        assertEquals(
            setOf("id INTEGER", "identity TEXT", "type TEXT", "cents INTEGER", "merchant TEXT", "occurredAt INTEGER", "createdAt INTEGER", "source TEXT?"),
            columns("pending_payment"),
        )
        assertEquals(setOf("merchant TEXT", "type TEXT", "categoryId INTEGER", "trusted INTEGER"), columns("merchant_rule"))
        assertEquals(setOf("identity TEXT", "seenAt INTEGER", "entryId INTEGER?"), columns("seen_notification"))
        assertEquals(
            setOf("id INTEGER", "source TEXT", "title TEXT", "text TEXT", "postedAt INTEGER"),
            columns("unrecognized_notification"),
        )
        assertEquals(
            listOf(listOf("name=categoryId")),
            rows(db, "SELECT name FROM pragma_index_info('index_merchant_rule_categoryId')"),
        )
        assertEquals(
            listOf(listOf("unique=1")),
            rows(db, "SELECT `unique` FROM pragma_index_list('pending_payment') WHERE name = 'index_pending_payment_identity'"),
        )
    }
}
