package app.tally.data

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/** 第 5 版 → 第 6 版（两个默认子分类改名）：除了符合条件的分类名，手机上的数据什么都不能变。 */
@RunWith(AndroidJUnit4::class)
class MigrationV5ToV6Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-5-6-test.db"
    private val opened = mutableListOf<TallyDatabase>()

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
    }

    private val old1 = "零食饮料水果"
    private val old2 = "旅行住宿门票"
    private val new1 = "零食水果"
    private val new2 = "旅行出游"
    private val renames = mapOf(old1 to new1, old2 to new2)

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

    private fun rows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> =
        db.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add((0 until c.columnCount).map { "${c.getColumnName(it)}=${if (c.isNull(it)) null else c.getString(it)}" })
                }
            }
        }

    private fun dump(db: SupportSQLiteDatabase) = tables.mapValues { (table, order) -> rows(db, "SELECT * FROM $table ORDER BY $order") }

    private fun columns(db: SupportSQLiteDatabase) = tables.keys.filter { it != "sqlite_sequence" }.associateWith { table ->
        rows(db, "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info('$table') ORDER BY cid")
    }

    private fun names(db: SupportSQLiteDatabase): Map<Long, String> = db.query("SELECT id, name FROM category ORDER BY id").use { c ->
        buildMap { while (c.moveToNext()) put(c.getLong(0), c.getString(1)) }
    }

    private fun icons(db: SupportSQLiteDatabase): Map<Long, String> = db.query("SELECT id, icon FROM category ORDER BY id").use { c ->
        buildMap { while (c.moveToNext()) put(c.getLong(0), c.getString(1)) }
    }

    /** 第 1～4 版的分类表没有图标列，[icon] 留空就不写这一列。 */
    private fun SupportSQLiteDatabase.category(
        id: Long?,
        parentId: Long?,
        categoryName: String,
        type: String = "EXPENSE",
        sortOrder: Int = 0,
        hidden: Int = 0,
        icon: String? = null,
    ) {
        val values = listOf<Any?>(id, parentId, type, categoryName, sortOrder, hidden) + listOfNotNull(icon)
        val extra = if (icon == null) "" else ", icon"
        execSQL(
            "INSERT INTO category (id, parentId, type, name, sortOrder, hidden$extra) VALUES (${values.joinToString { "?" }})",
            values.toTypedArray(),
        )
    }

    private fun requireMigration() =
        assertTrue("no 5 -> 6 migration", Migrations.ALL.any { it.startVersion == 5 && it.endVersion == 6 })

    private fun migrate(): SupportSQLiteDatabase {
        requireMigration()
        return helper.runMigrationsAndValidate(name, 6, true, *Migrations.ALL)
    }

    private fun openProduction(): TallyDatabase = TallyDatabase.builder(context, name).build().also { opened += it }

    // M51-A3
    @Test
    fun `a fresh install has the new names in the old places`() {
        val db = inMemoryDb().also { opened += it }.openHelper.writableDatabase
        assertEquals(60, rows(db, "SELECT id FROM category").size)
        val sql = "SELECT p.name, c.name, c.icon, c.sortOrder FROM category c JOIN category p ON p.id = c.parentId WHERE c.name IN "
        assertEquals(
            listOf(
                listOf("name=娱乐", "name=$new2", "icon=✈️", "sortOrder=2"),
                listOf("name=餐饮", "name=$new1", "icon=🥤", "sortOrder=2"),
            ),
            rows(db, "$sql ('$new1', '$new2') ORDER BY c.name"),
        )
        assertEquals(emptyList<Any>(), rows(db, "SELECT name FROM category WHERE name IN ('$old1', '$old2')"))
    }

    // M51-B1
    @Test
    fun `every expense subcategory still named the old way is renamed`() {
        val v5 = helper.createDatabase(name, 5)
        v5.category(1, null, "餐饮")
        v5.category(2, 1, old1)
        v5.category(3, null, "娱乐")
        v5.category(4, 3, old2)
        v5.category(5, null, "吃喝改名", hidden = 1)
        v5.category(6, 5, old1, hidden = 1)
        v5.category(7, null, "宠物")
        v5.category(8, 7, old2)
        v5.category(9, 1, old2)
        v5.close()

        val v6 = migrate()
        assertEquals(
            mapOf(1L to "餐饮", 2L to new1, 3L to "娱乐", 4L to new2, 5L to "吃喝改名", 6L to new1, 7L to "宠物", 8L to new2, 9L to new2),
            names(v6),
        )
        v6.close()
    }

    // M51-B2
    @Test
    fun `top level, income and merely similar names are left alone`() {
        val v5 = helper.createDatabase(name, 5)
        v5.category(1, null, old1)
        v5.category(2, null, old2, "INCOME")
        v5.category(3, null, "副业", "INCOME")
        v5.category(4, 3, old1, "INCOME")
        v5.category(5, null, "餐饮")
        v5.category(6, 5, "$old1 ")
        v5.category(7, 5, "零食饮料")
        v5.category(8, 5, "${old2}券")
        v5.category(9, 5, "旅行住宿")
        val before = names(v5)
        v5.close()

        val v6 = migrate()
        assertEquals(before, names(v6))
        v6.close()
    }

    // M51-B3
    @Test
    fun `a parent that already has the new name keeps its old one`() {
        val v5 = helper.createDatabase(name, 5)
        v5.category(1, null, "P")
        v5.category(2, 1, old1)
        v5.category(3, 1, new1)
        v5.category(4, null, "Q")
        v5.category(5, 4, old2)
        v5.category(6, 4, new2, hidden = 1)
        v5.category(7, null, "R")
        v5.category(8, 7, old1)
        v5.category(9, null, new1)
        v5.close()

        val v6 = migrate()
        assertEquals(
            mapOf(1L to "P", 2L to old1, 3L to new1, 4L to "Q", 5L to old2, 6L to new2, 7L to "R", 8L to new1, 9L to new1),
            names(v6),
        )
        v6.close()
    }

    // M51-B4
    @Test
    fun `of two old siblings only the smallest id is renamed`() {
        val v5 = helper.createDatabase(name, 5)
        v5.category(1, null, "餐饮")
        v5.category(8, 1, old1, sortOrder = 0)
        v5.category(5, 1, old1, sortOrder = 9, hidden = 1)
        v5.close()

        val v6 = migrate()
        assertEquals(mapOf(1L to "餐饮", 5L to new1, 8L to old1), names(v6))
        v6.close()
    }

    // M51-B5
    @Test
    fun `nothing in the database changes except the renamed category names`() {
        val v5 = helper.createDatabase(name, 5)
        v5.category(1, null, "餐饮", icon = "🍜")
        v5.category(2, 1, old1, icon = "☕")
        v5.category(3, null, "娱乐", sortOrder = 1, hidden = 1, icon = "🎮")
        v5.category(4, 3, old2, sortOrder = 2, hidden = 1, icon = "")
        v5.category(5, 1, "三餐", sortOrder = 1, icon = "🍜")
        v5.category(6, null, "工资", "INCOME", icon = "💼")
        v5.category(50, null, "删掉的", icon = "🏷️")
        v5.execSQL("DELETE FROM category WHERE id = 50")
        v5.execSQL("INSERT INTO tag VALUES (1, '$old2')")
        for ((id, category, source) in listOf(Triple(1, 2, null), Triple(2, 4, "WECHAT"), Triple(3, 5, "ALIPAY"))) {
            v5.execSQL(
                "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt, source) " +
                    "VALUES (?, 'EXPENSE', 3000, 'CNY', 3000, 1000000, ?, 1796081400000, ?, 1796081400001, ?)",
                arrayOf<Any?>(id, category, old1, source),
            )
        }
        v5.execSQL("INSERT INTO entry_tag VALUES (1, 1)")
        v5.execSQL("INSERT INTO category_budget VALUES (1, 500)")
        v5.execSQL("INSERT INTO category_budget VALUES (3, 600)")
        v5.execSQL("INSERT INTO recurring_rule VALUES (4, 'EXPENSE', 2, 'CNY', 300000, '$old2', 'MONTHLY', 20800, 20830, 20830, 0, 7)")
        v5.execSQL(
            "INSERT INTO pending_payment (id, identity, type, cents, merchant, occurredAt, createdAt, source) " +
                "VALUES (7, 'p7', 'EXPENSE', 800, '$old1', 1, 2, 'WECHAT')",
        )
        v5.execSQL("INSERT INTO merchant_rule VALUES ('$old1', 'EXPENSE', 2, 1)")
        v5.execSQL("INSERT INTO seen_notification VALUES ('s-auto', 5, 2)")
        v5.execSQL("INSERT INTO unrecognized_notification VALUES (3, 'com.tencent.mm', '$old1', '$old2', 9)")
        v5.execSQL("INSERT INTO setting VALUES ('some.key', '$old1')")
        val before = dump(v5)
        val oldColumns = columns(v5)
        v5.close()

        val v6 = migrate()
        val renamed = mapOf("id=2" to ("name=$old1" to "name=$new1"), "id=4" to ("name=$old2" to "name=$new2"))
        val expected = before + (
            "category" to before.getValue("category").map { row ->
                val change = renamed[row.first()]
                if (change == null) row else row.map { if (it == change.first) change.second else it }
            }
            )
        assertEquals(expected, dump(v6))
        assertEquals(oldColumns, columns(v6))
        assertEquals(emptyList<Any>(), rows(v6, "PRAGMA foreign_key_check"))
        v6.category(null, null, "new", icon = "")
        assertEquals(listOf(listOf("id=51")), rows(v6, "SELECT id FROM category WHERE name = 'new'"))
        v6.close()
    }

    private data class Row(val id: Long, val parentId: Long?, val type: String, val name: String, val sortOrder: Int, val hidden: Int)

    // M51-B6：随机分类树，期望值由下面按规则写的参照实现给出。
    @Test
    fun `random category trees are renamed exactly by the rule`() {
        requireMigration()
        val pool = listOf(old1, old2, new1, new2, "$old1 ", "零食饮料", "${old2}券", "三餐")
        val hit = mutableMapOf("renamed" to 0, "occupied" to 0, "double old" to 0, "top level" to 0, "income" to 0)
        fun count(branch: String) {
            hit[branch] = hit.getValue(branch) + 1
        }
        for (seed in 1..60) {
            val r = Random(seed)
            val ids = (1L..60L).shuffled(r).iterator()
            // 一半的名字是两个旧名，让各条分支都走得到。
            fun pick() = if (r.nextBoolean()) listOf(old1, old2).random(r) else pool.random(r)
            val parents = List(r.nextInt(1, 5)) {
                Row(ids.next(), null, listOf("EXPENSE", "EXPENSE", "INCOME").random(r), pick(), r.nextInt(0, 9), r.nextInt(2))
            }
            val children = parents.flatMap { p ->
                List(r.nextInt(0, 6)) { Row(ids.next(), p.id, p.type, pick(), r.nextInt(0, 9), r.nextInt(2)) }
            }.shuffled(r)
            val tree = parents + children

            val expected = tree.associate { row ->
                val newName = renames[row.name]
                var result = row.name
                if (newName != null) {
                    val siblings = tree.filter { it.parentId == row.parentId }
                    when {
                        row.type != "EXPENSE" -> count("income")
                        row.parentId == null -> count("top level")
                        siblings.any { it.name == newName } -> count("occupied")
                        row.id != siblings.filter { it.name == row.name }.minOf { it.id } -> count("double old")
                        else -> {
                            result = newName
                            count("renamed")
                        }
                    }
                }
                row.id to result
            }

            context.deleteDatabase(name)
            val v5 = helper.createDatabase(name, 5)
            for (c in tree) v5.category(c.id, c.parentId, c.name, c.type, c.sortOrder, c.hidden, icon = "")
            val others = "SELECT id, parentId, type, sortOrder, hidden, icon FROM category ORDER BY id"
            val before = rows(v5, others)
            val duplicates = "SELECT type, parentId, name FROM category WHERE name IN ('$new1', '$new2') " +
                "GROUP BY type, parentId, name HAVING COUNT(*) > 1"
            val duplicatesBefore = rows(v5, duplicates).size
            v5.close()

            val v6 = migrate()
            assertEquals("seed $seed: $tree", expected.toSortedMap(), names(v6))
            assertEquals("seed $seed", before, rows(v6, others))
            assertTrue("seed $seed: new duplicate siblings", rows(v6, duplicates).size <= duplicatesBefore)
            v6.close()
        }
        for ((branch, times) in hit) assertTrue("the random trees never reached: $branch", times > 0)
    }

    // M51-B7
    private fun opensAsVersion6AndRenames(from: Int) {
        val stored = mapOf(1L to "🍚", 2L to "🍰", 3L to "🎵", 4L to "🚄", 5L to "🐶")
        fun icon(id: Long) = if (from >= 5) stored.getValue(id) else null
        val old = helper.createDatabase(name, from)
        old.category(1, null, "吃喝改名", icon = icon(1))
        old.category(2, 1, old1, icon = icon(2))
        old.category(3, null, "娱乐", sortOrder = 1, icon = icon(3))
        old.category(4, 3, old2, icon = icon(4))
        old.category(5, null, "自建", sortOrder = 2, hidden = 1, icon = icon(5))
        old.execSQL(
            "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt) " +
                "VALUES (1, 'EXPENSE', 3000, 'CNY', 3000, 1000000, 2, 1796081400000, '午饭', 1796081400001)",
        )
        val others = "SELECT id, parentId, type, sortOrder, hidden FROM category ORDER BY id"
        val entryColumns = "id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt"
        val before = rows(old, others)
        val entries = rows(old, "SELECT $entryColumns FROM entry")
        old.close()

        val db = openProduction().openHelper.writableDatabase
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(TALLY_DB_VERSION, db.version)
        assertEquals(mapOf(1L to "吃喝改名", 2L to new1, 3L to "娱乐", 4L to new2, 5L to "自建"), names(db))
        assertEquals("no reseed", before, rows(db, others))
        assertEquals(entries, rows(db, "SELECT $entryColumns FROM entry"))
        val expectedIcons = if (from >= 5) stored else mapOf(1L to "🏷️", 2L to "🥤", 3L to "🎮", 4L to "✈️", 5L to "🏷️")
        assertEquals(expectedIcons, icons(db))
    }

    @Test
    fun `the production builder opens a v1 file and renames`() = opensAsVersion6AndRenames(1)

    @Test
    fun `the production builder opens a v2 file and renames`() = opensAsVersion6AndRenames(2)

    @Test
    fun `the production builder opens a v3 file and renames`() = opensAsVersion6AndRenames(3)

    @Test
    fun `the production builder opens a v4 file and renames`() = opensAsVersion6AndRenames(4)

    @Test
    fun `the production builder opens a v5 file and renames`() = opensAsVersion6AndRenames(5)

    // M51-B8
    @Test
    fun `opening again does not rename anything more`() {
        val v5 = helper.createDatabase(name, 5)
        v5.category(1, null, "餐饮", icon = "🍜")
        v5.category(2, 1, old1, icon = "🥤")
        v5.category(3, null, "娱乐", icon = "🎮")
        v5.close()

        val first = openProduction()
        val db = first.openHelper.writableDatabase
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(TALLY_DB_VERSION, db.version)
        assertEquals(mapOf(1L to "餐饮", 2L to new1, 3L to "娱乐"), names(db))
        db.category(4, 3, old1, icon = "🥤")
        first.close()

        assertEquals(mapOf(1L to "餐饮", 2L to new1, 3L to "娱乐", 4L to old1), names(openProduction().openHelper.writableDatabase))
    }

    // M51-B9：这次只改数据，表结构和第 5 版一模一样。
    @Test
    fun `schema 6 differs from schema 5 only in the version number`() {
        requireMigration()
        fun schema(version: Int) = InstrumentationRegistry.getInstrumentation().context.assets
            .open("app.tally.data.TallyDatabase/$version.json")
            .use { JSONObject(it.readBytes().toString(Charsets.UTF_8)).getJSONObject("database") }
        val five = schema(5)
        val six = schema(6)
        assertEquals(5, five.getInt("version"))
        assertEquals(6, six.getInt("version"))
        assertEquals(five.getString("identityHash"), six.getString("identityHash"))
        assertEquals(five.getJSONArray("entities").toString(), six.getJSONArray("entities").toString())
    }
}
