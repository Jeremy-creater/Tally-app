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
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 第 1 版 → 第 2 版：手机上已有的数据一行、一列、一个自增计数都不能变；新表是空的。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class MigrationV1ToV2Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-1-2-test.db"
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

    /** 分类表按旧列名逐个取：第 5 版多的图标列另有测试。 */
    private fun dump(db: SupportSQLiteDatabase) = oldTables.mapValues { (table, order) ->
        val select = if (table == "category") "id, parentId, type, name, sortOrder, hidden" else "*"
        rows(db, "SELECT $select FROM $table ORDER BY $order")
    }

    private fun count(db: SupportSQLiteDatabase, table: String): Int =
        db.query("SELECT COUNT(*) FROM $table").use { c -> c.moveToFirst(); c.getInt(0) }

    private fun SupportSQLiteDatabase.entry(
        id: Long?,
        currency: String,
        original: Long,
        rate: Long,
        cny: Long,
        categoryId: Long,
        note: String,
    ) = execSQL(
        "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt) " +
            "VALUES (?, 'EXPENSE', ?, ?, ?, ?, ?, 1796081400000, ?, 1796081400001)",
        arrayOf<Any?>(id, cny, currency, original, rate, categoryId, note),
    )

    /** 用原始 SQL 造一份第 1 版的库内容：一级、二级、自建、隐藏分类，人民币和美元账，标签，各类设置。 */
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
        db.execSQL("INSERT INTO entry_tag VALUES (1, 5)")
        db.execSQL("INSERT INTO entry_tag VALUES (2, 5)")
        listOf(
            "rate.USD" to "7123400",
            "lastCategory.EXPENSE" to "2",
            "lock.enabled" to "true",
            "lock.pinHash" to "fake-hash",
        ).forEach { (k, v) -> db.execSQL("INSERT INTO setting VALUES (?, ?)", arrayOf<Any?>(k, v)) }
    }

    private fun migrate(): SupportSQLiteDatabase = helper.runMigrationsAndValidate(name, 2, true, *Migrations.ALL)

    private fun openProduction(): TallyDatabase = TallyDatabase.builder(context, name).build().also { opened += it }

    // M22-01
    @Test
    fun `migration keeps every v1 row and id counter and adds empty tables`(): Unit = runBlocking {
        val notes = Arb.list(Arb.element("", "午饭", "说\"好\"", "it's", "🍜🎉", "a,b\nc", "%_\\"), 0..12)
        checkAll(PropTestConfig(iterations = 20), notes, Arb.long(1L..1_000_000_000L)) { n, cents ->
            context.deleteDatabase(name)
            val v1 = helper.createDatabase(name, 1)
            fill(v1, n, cents)
            val before = dump(v1)
            v1.close()
            assertEquals(n.size + 2, before.getValue("entry").size)

            val v2 = migrate()
            assertEquals(before, dump(v2))
            assertEquals(0, count(v2, "category_budget"))
            assertEquals(0, count(v2, "recurring_rule"))
            assertEquals(emptyList<Any>(), rows(v2, "SELECT * FROM setting WHERE `key` = 'budget.total'"))
            assertEquals(emptyList<Any>(), rows(v2, "PRAGMA foreign_key_check"))
            v2.close()
        }
    }

    // M22-02
    @Test
    fun `an id freed before the upgrade is not handed out again`() {
        val v1 = helper.createDatabase(name, 1)
        v1.execSQL("INSERT INTO category VALUES (1, NULL, 'EXPENSE', '餐饮', 0, 0)")
        repeat(9) { v1.entry(null, "CNY", 100, 1_000_000, 100, 1, "") }
        v1.execSQL("DELETE FROM entry WHERE id = 9")
        v1.close()

        val v2 = migrate()
        v2.entry(null, "CNY", 100, 1_000_000, 100, 1, "new")
        assertEquals(listOf(listOf("id=10")), rows(v2, "SELECT id FROM entry WHERE note = 'new'"))
        v2.close()
    }

    // M22-03
    @Test
    fun `the production builder upgrades a v1 file without losing or reseeding anything`() {
        val v1 = helper.createDatabase(name, 1)
        fill(v1, listOf("午饭"), 3000)
        val before = dump(v1)
        v1.close()

        val db = openProduction().openHelper.writableDatabase
        // 规格变化（M3-3）：生产构建现在升级到第 3 版。
        // 规格变化（M4-1）：升级到第 4 版，账目只多一个空的来源列。
        // 规格变化（M5-2）：升级到第 5 版，分类多一个图标列。
        // 规格变化（M51-1）：两个默认子分类改名，现在是第 6 版。
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(TALLY_DB_VERSION, db.version)
        assertEquals(before + ("entry" to before.getValue("entry").map { it + "source=null" }), dump(db))
        assertEquals(4, count(db, "category"))
        assertEquals(0, count(db, "category_budget"))
        assertEquals(0, count(db, "recurring_rule"))
    }

    private fun SupportSQLiteDatabase.rule(categoryId: Long) = execSQL(
        "INSERT INTO recurring_rule (type, categoryId, currency, originalCents, note, frequency, startDay, " +
            "handledThroughDay, lastGeneratedDay, paused, createdAt) " +
            "VALUES ('EXPENSE', ?, 'CNY', 300000, '', 'MONTHLY', 20800, NULL, NULL, 0, 1)",
        arrayOf<Any?>(categoryId),
    )

    private fun upgraded(): SupportSQLiteDatabase {
        val v1 = helper.createDatabase(name, 1)
        v1.execSQL("INSERT INTO category VALUES (1, NULL, 'EXPENSE', '交通', 0, 0)")
        v1.execSQL("INSERT INTO category VALUES (2, 1, 'EXPENSE', '车贷', 0, 0)")
        v1.execSQL("INSERT INTO category VALUES (3, NULL, 'EXPENSE', '学习', 1, 0)")
        v1.close()
        return openProduction().openHelper.writableDatabase
    }

    // M22-04
    @Test
    fun `a rule cannot point at a missing category`() {
        val db = upgraded()
        assertThrows(SQLiteConstraintException::class.java) { db.rule(999) }
        assertEquals(0, count(db, "recurring_rule"))
        assertThrows(SQLiteConstraintException::class.java) {
            db.execSQL("INSERT INTO category_budget (categoryId, cents) VALUES (999, 100)")
        }
        assertEquals(0, count(db, "category_budget"))
    }

    // M22-04
    @Test
    fun `a category used by a rule cannot be deleted, directly or through its parent`() {
        val db = upgraded()
        db.rule(2)
        db.execSQL("INSERT INTO category_budget (categoryId, cents) VALUES (1, 100)")
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("DELETE FROM category WHERE id = 2") }
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("DELETE FROM category WHERE id = 1") }
        assertEquals(3, count(db, "category"))
        assertEquals(1, count(db, "recurring_rule"))
        assertEquals(1, count(db, "category_budget"))
    }

    // M22-04
    @Test
    fun `deleting a category removes only its own budget`() {
        val db = upgraded()
        db.execSQL("INSERT INTO category_budget (categoryId, cents) VALUES (1, 100)")
        db.execSQL("INSERT INTO category_budget (categoryId, cents) VALUES (3, 200)")
        db.execSQL("DELETE FROM category WHERE id = 3")
        assertEquals(listOf(listOf("categoryId=1", "cents=100")), rows(db, "SELECT * FROM category_budget"))
    }

    // 计划里列的列：日期列存 epoch day（整数），只有两个游标可以为空。
    @Test
    fun `new tables have exactly the planned columns and the rule category index`() {
        val db = upgraded()
        fun columns(table: String) = db.query("PRAGMA table_info($table)").use { c ->
            buildList {
                while (c.moveToNext()) {
                    val required = c.getInt(c.getColumnIndexOrThrow("notnull")) == 1
                    add("${c.getString(1)} ${c.getString(2)}${if (required) "" else "?"}")
                }
            }.toSet()
        }
        assertEquals(setOf("categoryId INTEGER", "cents INTEGER"), columns("category_budget"))
        assertEquals(
            setOf(
                "id INTEGER", "type TEXT", "categoryId INTEGER", "currency TEXT", "originalCents INTEGER", "note TEXT",
                "frequency TEXT", "startDay INTEGER", "handledThroughDay INTEGER?", "lastGeneratedDay INTEGER?",
                "paused INTEGER", "createdAt INTEGER",
            ),
            columns("recurring_rule"),
        )
        assertEquals(
            listOf(listOf("name=categoryId")),
            rows(db, "SELECT name FROM pragma_index_info('index_recurring_rule_categoryId')"),
        )
    }
}
