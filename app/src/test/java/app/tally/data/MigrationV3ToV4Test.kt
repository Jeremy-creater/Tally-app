package app.tally.data

import android.content.Context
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 第 3 版 → 第 4 版（账目和待确认的账各加一个可空的来源列）：手机上已有的数据一行、一列、一个自增计数都不能变。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class MigrationV3ToV4Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-3-4-test.db"
    private val opened = mutableListOf<TallyDatabase>()

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
    }

    private val tables = mapOf(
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
    private val gained = listOf("entry", "pending_payment")

    private fun rows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> =
        db.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add((0 until c.columnCount).map { "${c.getColumnName(it)}=${if (c.isNull(it)) null else c.getString(it)}" })
                }
            }
        }

    private fun dump(db: SupportSQLiteDatabase, names: Collection<String> = tables.keys) =
        names.associateWith {
            // 分类表按旧列名逐个取：第 5 版多的图标列另有测试。
            val select = if (it == "category") "id, parentId, type, name, sortOrder, hidden" else "*"
            rows(db, "SELECT $select FROM $it ORDER BY ${tables.getValue(it)}")
        }

    /** 升级后应有的样子：原样，只是那两张表的每一行末尾多一个空的来源。 */
    private fun expectedAfter(before: Map<String, List<List<String?>>>) =
        before.mapValues { (table, r) -> if (table in gained) r.map { it + "source=null" } else r }

    /** 列名、类型、是否必填、默认值。 */
    private fun columns(db: SupportSQLiteDatabase) = tables.keys.filter { it != "sqlite_sequence" }.associateWith { table ->
        rows(db, "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info('$table') ORDER BY cid")
    }

    private fun SupportSQLiteDatabase.entry(id: Long?, cents: Long, categoryId: Long, note: String) = execSQL(
        "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt) " +
            "VALUES (?, 'EXPENSE', ?, 'CNY', ?, 1000000, ?, 1796081400000, ?, 1796081400001)",
        arrayOf<Any?>(id, cents, cents, categoryId, note),
    )

    private fun SupportSQLiteDatabase.pending(id: Long?, identity: String, cents: Long) = execSQL(
        "INSERT INTO pending_payment (id, identity, type, cents, merchant, occurredAt, createdAt) " +
            "VALUES (?, ?, 'EXPENSE', ?, '虚构超市', 1, 2)",
        arrayOf<Any?>(id, identity, cents),
    )

    private fun SupportSQLiteDatabase.categories() {
        execSQL("INSERT INTO category VALUES (1, NULL, 'EXPENSE', '餐饮', 0, 0)")
        execSQL("INSERT INTO category VALUES (2, 1, 'EXPENSE', '三餐', 0, 0)")
        execSQL("INSERT INTO category VALUES (3, NULL, 'EXPENSE', '自建''分类', 1, 1)")
    }

    /** 用原始 SQL 造一份第 3 版的库内容（假数据）：手动、通知直接入账、周期账生成的账，加标签、待确认等。 */
    private fun fill(db: SupportSQLiteDatabase, notes: List<String>, cents: Long) {
        db.categories()
        db.execSQL("INSERT INTO tag VALUES (1, '旅行')")
        db.entry(1, cents, 2, "手动")
        db.entry(2, 4560, 2, "虚构超市")
        db.entry(3, 300000, 3, "房租")
        notes.forEachIndexed { i, note -> db.entry(4L + i, cents, 1L + i % 3, note) }
        db.execSQL("INSERT INTO entry_tag VALUES (1, 1)")
        db.execSQL("INSERT INTO category_budget VALUES (1, ?)", arrayOf<Any?>(cents))
        db.execSQL(
            "INSERT INTO recurring_rule VALUES (4, 'EXPENSE', 3, 'CNY', 300000, '房租', 'MONTHLY', 20800, 20830, 20830, 0, 7)",
        )
        db.pending(1, "p1", cents)
        db.pending(7, "p7", 800)
        db.execSQL("INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', 2, 1)")
        db.execSQL("INSERT INTO seen_notification VALUES ('s-auto', 5, 2)")
        db.execSQL("INSERT INTO seen_notification VALUES ('p1', 6, NULL)")
        db.execSQL("INSERT INTO unrecognized_notification VALUES (3, 'com.tencent.mm', '微信支付', '零钱余额¥1.00', 9)")
        db.execSQL("INSERT INTO setting VALUES ('auto.enabled', 'true')")
        db.execSQL("INSERT INTO setting VALUES ('rate.USD', '7123400')")
    }

    private fun migrate(): SupportSQLiteDatabase {
        assertTrue("no 3 -> 4 migration", Migrations.ALL.any { it.startVersion == 3 && it.endVersion == 4 })
        return helper.runMigrationsAndValidate(name, 4, true, *Migrations.ALL)
    }

    private fun openProduction(): TallyDatabase = TallyDatabase.builder(context, name).build().also { opened += it }

    // M41-02
    @Test
    fun `migration keeps every v3 row and only adds two nullable columns`(): Unit = runBlocking {
        assertTrue("no 3 -> 4 migration", Migrations.ALL.any { it.startVersion == 3 && it.endVersion == 4 })
        val notes = Arb.list(Arb.element("", "午饭", "说\"好\"", "it's", "🍜🎉", "a,b\nc", "%_\\"), 0..12)
        checkAll(PropTestConfig(iterations = 20), notes, Arb.long(1L..1_000_000_000L)) { n, cents ->
            context.deleteDatabase(name)
            val v3 = helper.createDatabase(name, 3)
            fill(v3, n, cents)
            val before = dump(v3)
            val oldColumns = columns(v3)
            v3.close()
            assertEquals(n.size + 3, before.getValue("entry").size)
            assertEquals(2, before.getValue("pending_payment").size)

            val v4 = migrate()
            assertEquals(expectedAfter(before), dump(v4))
            val added = listOf("name=source", "type=TEXT", "notnull=0", "dflt_value=null", "pk=0")
            assertEquals(oldColumns.mapValues { (t, c) -> if (t in gained) c + listOf(added) else c }, columns(v4))
            assertEquals(emptyList<Any>(), rows(v4, "PRAGMA foreign_key_check"))
            v4.close()
        }
    }

    private fun opensAsVersion4WithRowsIntact(from: Int) {
        val old = helper.createDatabase(name, from)
        old.categories()
        old.entry(1, 3000, 2, "午饭")
        old.execSQL("INSERT INTO setting VALUES ('lock.enabled', 'true')")
        if (from >= 3) old.pending(1, "p1", 800)
        val present = buildList {
            addAll(listOf("category", "entry", "tag", "entry_tag", "setting", "sqlite_sequence"))
            if (from >= 3) add("pending_payment")
        }
        val before = dump(old, present)
        old.close()

        val db = openProduction().openHelper.writableDatabase
        // 规格变化（M5-2）：生产构建升级到第 5 版。
        // 规格变化（M51-1）：现在是第 6 版。
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(TALLY_DB_VERSION, db.version)
        assertEquals(expectedAfter(before), dump(db, present))
        assertEquals("no reseed", 3, rows(db, "SELECT id FROM category").size)
        assertEquals(listOf(listOf("source=null")), rows(db, "SELECT source FROM entry"))
    }

    // M41-03
    @Test
    fun `the production builder opens a v1 file`() = opensAsVersion4WithRowsIntact(1)

    // M41-03
    @Test
    fun `the production builder opens a v2 file`() = opensAsVersion4WithRowsIntact(2)

    // M41-03
    @Test
    fun `the production builder opens a v3 file`() = opensAsVersion4WithRowsIntact(3)

    // M41-04
    @Test
    fun `ids freed before the upgrade are not handed out again`() {
        val v3 = helper.createDatabase(name, 3)
        v3.categories()
        repeat(9) { v3.entry(null, 100, 1, "") }
        v3.execSQL("DELETE FROM entry WHERE id = 9")
        repeat(5) { v3.pending(null, "p$it", 100) }
        v3.execSQL("DELETE FROM pending_payment WHERE id = 5")
        v3.close()

        val v4 = migrate()
        v4.entry(null, 100, 1, "new")
        v4.pending(null, "new", 100)
        assertEquals(listOf(listOf("id=10")), rows(v4, "SELECT id FROM entry WHERE note = 'new'"))
        assertEquals(listOf(listOf("id=6")), rows(v4, "SELECT id FROM pending_payment WHERE identity = 'new'"))
        v4.close()
    }
}
