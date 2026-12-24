package app.tally.data

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.core.category.CategoryIcons
import app.tally.core.category.CategoryNode
import app.tally.core.category.DefaultIcon
import app.tally.core.entry.EntryType
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/** 第 4 版 → 第 5 版（分类加图标列并按名字填好）：手机上已有的数据一行、一列、一个自增计数都不能变。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class MigrationV4ToV5Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-4-5-test.db"
    private val opened = mutableListOf<TallyDatabase>()

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
    }

    private val categoryColumns = "id, parentId, type, name, sortOrder, hidden"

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

    /** 旧的列和旧的表；分类表按列名逐个取，不含新的图标列。 */
    private fun dump(db: SupportSQLiteDatabase, names: Collection<String> = tables.keys) = names.associateWith { table ->
        val select = if (table == "category") categoryColumns else "*"
        rows(db, "SELECT $select FROM $table ORDER BY ${tables.getValue(table)}")
    }

    private fun columns(db: SupportSQLiteDatabase) = tables.keys.filter { it != "sqlite_sequence" }.associateWith { table ->
        rows(db, "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info('$table') ORDER BY cid")
    }

    private fun SupportSQLiteDatabase.category(id: Long?, parentId: Long?, type: String, name: String, sortOrder: Int = 0, hidden: Int = 0) =
        execSQL(
            "INSERT INTO category (id, parentId, type, name, sortOrder, hidden) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(id, parentId, type, name, sortOrder, hidden),
        )

    private fun icons(db: SupportSQLiteDatabase): Map<Long, String> = db.query("SELECT id, icon FROM category ORDER BY id").use { c ->
        buildMap { while (c.moveToNext()) put(c.getLong(0), c.getString(1)) }
    }

    private fun migrate(): SupportSQLiteDatabase {
        assertTrue("no 4 -> 5 migration", Migrations.ALL.any { it.startVersion == 4 && it.endVersion == 5 })
        return helper.runMigrationsAndValidate(name, 5, true, *Migrations.ALL)
    }

    private fun openProduction(): TallyDatabase = TallyDatabase.builder(context, name).build().also { opened += it }

    /**
     * 第 5 版时的全部默认分类（名字取自 [expectedDefaults] 这张冻结表，不读现在的默认表），
     * id 从 400 起、按倒序给，和新装时的编号对不上。
     */
    private fun insertDefaults(db: SupportSQLiteDatabase) {
        var id = 400L
        val parentIds = mutableMapOf<String, Long>()
        val nextSort = mutableMapOf<String, Int>()
        for (key in expectedDefaults().keys) {
            val (type, parent, child) = key.split("/")
            val sortKey = "$type/$parent"
            val sortOrder = nextSort.getOrDefault(sortKey, 0)
            nextSort[sortKey] = sortOrder + 1
            val rowId = id--
            if (parent.isEmpty()) parentIds["$type/$child"] = rowId
            db.category(rowId, if (parent.isEmpty()) null else parentIds.getValue("$type/$parent"), type, child, sortOrder)
        }
    }

    /** 同一张冻结表做成默认图标表的样子。 */
    private fun frozenV5Table(): List<DefaultIcon> = expectedDefaults().map { (key, icon) ->
        val (type, parent, child) = key.split("/")
        DefaultIcon(EntryType.valueOf(type), parent.ifEmpty { null }, child, icon)
    }

    /** "类型/上级/名字" → "图标 顺序 是否隐藏"。 */
    private fun described(db: SupportSQLiteDatabase): Map<String, String> = db.query(
        "SELECT c.type, p.name, c.name, c.icon, c.sortOrder, c.hidden FROM category c LEFT JOIN category p ON p.id = c.parentId",
    ).use { c ->
        buildMap {
            while (c.moveToNext()) {
                put("${c.getString(0)}/${c.getString(1).orEmpty()}/${c.getString(2)}", "${c.getString(3)} ${c.getInt(4)} ${c.getInt(5) != 0}")
            }
        }
    }

    /** "类型/上级/名字" → 图标。 */
    private fun named(db: SupportSQLiteDatabase): Map<String, String> = db.query(
        "SELECT c.type, p.name, c.name, c.icon FROM category c LEFT JOIN category p ON p.id = c.parentId",
    ).use { c ->
        buildMap { while (c.moveToNext()) put("${c.getString(0)}/${c.getString(1).orEmpty()}/${c.getString(2)}", c.getString(3)) }
    }

    private fun expectedDefaults(): Map<String, String> = buildMap {
        fun group(type: String, parent: String, icon: String, children: String = "") {
            put("$type//$parent", icon)
            for (pair in children.split(" ").filter { it.isNotEmpty() }) {
                val (child, childIcon) = pair.split("=")
                put("$type/$parent/$child", childIcon)
            }
        }
        group("EXPENSE", "餐饮", "🍜", "三餐=🍜 买菜做饭=🥬 零食饮料水果=🥤")
        group("EXPENSE", "居住", "🏠", "房贷=🏦 物业费=🏠 水费=💧 电费=💡 燃气费=🔥 维修装修=🔧")
        group("EXPENSE", "交通", "🚗", "车贷=🚘 充电=⚡ 停车过路=🅿️ 车险=🛡️ 保养维修=🛠️ 公共交通=🚌 打车=🚕")
        group("EXPENSE", "购物", "🛍️", "日用品=🧻 服饰鞋包=👕 美妆个护=💄 数码电器=💻 家居家纺=🛋️")
        group("EXPENSE", "通讯订阅", "📱", "话费=📞 宽带=🌐 会员订阅=🎫")
        group("EXPENSE", "医疗健康", "💊", "看病=🏥 药品=💊 体检=🩺 运动健身=🏃")
        group("EXPENSE", "学习", "📚", "书籍=📖 课程=🎓 考试认证=📝")
        group("EXPENSE", "娱乐", "🎮", "电影演出=🎬 游戏=🎮 旅行住宿门票=✈️ 其他娱乐=🎲")
        group("EXPENSE", "人情", "🧧", "孝敬长辈=👵 红包礼金=🧧 请客聚餐=🍻 送礼=🎁")
        group("EXPENSE", "金融", "💰", "人身保险=☔ 手续费=🧾 利息=💹 投资亏损=📉")
        group("EXPENSE", "其他", "📦", "其他=📦")
        group("INCOME", "工资", "💼")
        group("INCOME", "年终奖", "🏆")
        group("INCOME", "副业", "🧰")
        group("INCOME", "投资理财", "📈")
        group("INCOME", "其他", "📦")
    }

    // M2-12
    @Test
    fun `upgrading the default categories fills exactly the expected icons`() {
        val v4 = helper.createDatabase(name, 4)
        insertDefaults(v4)
        v4.close()

        val v5 = migrate()
        assertEquals(60, expectedDefaults().size)
        assertEquals(expectedDefaults(), named(v5))
        v5.close()
    }

    // M2-13
    @Test
    fun `migration keeps every v4 row and only adds a filled icon column`() {
        val v4 = helper.createDatabase(name, 4)
        v4.category(1, null, "EXPENSE", "吃喝", 0)
        v4.category(2, 1, "EXPENSE", "三餐", 0)
        v4.category(3, null, "EXPENSE", "自建'分类", 1, 1)
        v4.category(4, null, "EXPENSE", "娱乐", 2, 1)
        v4.category(5, 4, "EXPENSE", "游戏", 0, 1)
        v4.category(6, 3, "EXPENSE", "它的'孩子", 0)
        v4.category(7, null, "INCOME", "工资", 0)
        v4.category(8, null, "EXPENSE", "餐饮", 3)
        v4.category(9, 8, "EXPENSE", "其他", 0)
        v4.execSQL("INSERT INTO tag VALUES (1, '旅行')")
        for ((id, category, source) in listOf(Triple(1, 2, null), Triple(2, 5, "WECHAT"), Triple(3, 6, "ALIPAY"))) {
            v4.execSQL(
                "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt, source) " +
                    "VALUES (?, 'EXPENSE', 3000, 'CNY', 3000, 1000000, ?, 1796081400000, 'it''s', 1796081400001, ?)",
                arrayOf<Any?>(id, category, source),
            )
        }
        v4.execSQL("INSERT INTO entry_tag VALUES (1, 1)")
        v4.execSQL("INSERT INTO category_budget VALUES (1, 500)")
        v4.execSQL("INSERT INTO category_budget VALUES (4, 600)")
        v4.execSQL("INSERT INTO recurring_rule VALUES (4, 'EXPENSE', 3, 'CNY', 300000, '房租', 'MONTHLY', 20800, 20830, 20830, 0, 7)")
        v4.execSQL(
            "INSERT INTO pending_payment (id, identity, type, cents, merchant, occurredAt, createdAt, source) " +
                "VALUES (7, 'p7', 'EXPENSE', 800, '虚构超市', 1, 2, 'WECHAT')",
        )
        v4.execSQL("INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', 2, 1)")
        v4.execSQL("INSERT INTO seen_notification VALUES ('s-auto', 5, 2)")
        v4.execSQL("INSERT INTO unrecognized_notification VALUES (3, 'com.tencent.mm', '微信支付', '零钱余额¥1.00', 9)")
        v4.execSQL("INSERT INTO setting VALUES ('lock.enabled', 'true')")
        v4.execSQL("INSERT INTO setting VALUES ('lastCategory.EXPENSE', '2')")
        val before = dump(v4)
        val oldColumns = columns(v4)
        v4.close()

        val v5 = migrate()
        assertEquals(before, dump(v5))
        val added = listOf("name=icon", "type=TEXT", "notnull=1", "dflt_value=''", "pk=0")
        assertEquals(oldColumns.mapValues { (t, c) -> if (t == "category") c + listOf(added) else c }, columns(v5))
        assertEquals(emptyList<Any>(), rows(v5, "PRAGMA foreign_key_check"))
        assertEquals(
            mapOf(1L to "🏷️", 2L to "🍜", 3L to "🏷️", 4L to "🎮", 5L to "🎮", 6L to "🏷️", 7L to "💼", 8L to "🍜", 9L to "🍜"),
            icons(v5),
        )
        v5.close()
    }

    private fun opensAsVersion5WithRowsIntact(from: Int) {
        val old = helper.createDatabase(name, from)
        old.category(1, null, "EXPENSE", "餐饮")
        old.category(2, 1, "EXPENSE", "三餐")
        old.category(3, null, "EXPENSE", "自建", 1, 1)
        old.execSQL(
            "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt) " +
                "VALUES (1, 'EXPENSE', 3000, 'CNY', 3000, 1000000, 2, 1796081400000, '午饭', 1796081400001)",
        )
        old.execSQL("INSERT INTO setting VALUES ('lock.enabled', 'true')")
        val present = listOf("category", "tag", "entry_tag", "setting", "sqlite_sequence")
        val entryColumns = "id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt"
        val before = dump(old, present)
        val entries = rows(old, "SELECT $entryColumns FROM entry")
        old.close()

        val db = openProduction().openHelper.writableDatabase
        // 规格变化（M51-1）：生产构建现在升级到第 6 版。
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(TALLY_DB_VERSION, db.version)
        assertEquals(before, dump(db, present))
        assertEquals(entries, rows(db, "SELECT $entryColumns FROM entry"))
        assertEquals("no reseed", 3, rows(db, "SELECT id FROM category").size)
        assertEquals(mapOf(1L to "🍜", 2L to "🍜", 3L to "🏷️"), icons(db))
    }

    // M2-14
    @Test
    fun `the production builder opens a v1 file and fills icons`() = opensAsVersion5WithRowsIntact(1)

    // M2-14
    @Test
    fun `the production builder opens a v2 file and fills icons`() = opensAsVersion5WithRowsIntact(2)

    // M2-14
    @Test
    fun `the production builder opens a v3 file and fills icons`() = opensAsVersion5WithRowsIntact(3)

    // M2-14
    @Test
    fun `the production builder opens a v4 file and fills icons`() = opensAsVersion5WithRowsIntact(4)

    // M2-15
    @Test
    fun `category ids freed before the upgrade are not handed out again`() {
        val v4 = helper.createDatabase(name, 4)
        repeat(6) { v4.category(null, null, "EXPENSE", "分类$it") }
        v4.execSQL("DELETE FROM category WHERE id IN (3, 6)")
        v4.close()

        val v5 = migrate()
        v5.category(null, null, "EXPENSE", "new")
        assertEquals(listOf(listOf("id=7", "icon=")), rows(v5, "SELECT id, icon FROM category WHERE name = 'new'"))
        v5.close()
    }

    // M2-16
    @Test
    fun `the upgrade resolves any category tree the same way the app does`(): Unit = runBlocking {
        assertTrue("no 4 -> 5 migration", Migrations.ALL.any { it.startVersion == 4 && it.endVersion == 5 })
        // 规格变化（M51-1）：对照用第 5 版冻结的表，新名字在那张表里不认识；升级脚本的图标表因此不许跟着默认表改。
        val table = frozenV5Table()
        val names = table.map { it.name }.distinct() + listOf("零食水果", "旅行出游", "宠物", "it's", "夜宵")
        checkAll(PropTestConfig(iterations = 25), Arb.long()) { seed ->
            val r = Random(seed)
            context.deleteDatabase(name)
            val v4 = helper.createDatabase(name, 4)
            val ids = (1L..40L).shuffled(r).iterator()
            val tree = buildList {
                repeat(r.nextInt(1, 6)) { i ->
                    val type = EntryType.entries.random(r)
                    val parent = CategoryNode(ids.next(), null, type, names.random(r), i, r.nextBoolean())
                    add(parent)
                    repeat(r.nextInt(0, 5)) { j -> add(CategoryNode(ids.next(), parent.id, type, names.random(r), j, r.nextBoolean())) }
                }
            }
            for (c in tree.sortedBy { it.parentId != null }) {
                v4.category(c.id, c.parentId, c.type.name, c.name, c.sortOrder, if (c.hidden) 1 else 0)
            }
            val before = dump(v4, listOf("category"))
            v4.close()

            val v5 = migrate()
            assertEquals(before, dump(v5, listOf("category")))
            assertEquals(CategoryIcons.fill(tree, table).associate { it.id to it.icon }, icons(v5))
            v5.close()
        }
    }

    // M51-A4（替换 M2-17）：新装和从旧默认分类升级上来的一模一样（名字、图标、顺序、是否隐藏）。
    @Test
    fun `a fresh install equals an upgraded default install`() {
        val fresh = described(inMemoryDb().also { opened += it }.openHelper.writableDatabase)
        assertEquals(60, fresh.size)
        assertEquals("🥤 2 false", fresh["EXPENSE/餐饮/零食水果"])
        assertEquals("✈️ 2 false", fresh["EXPENSE/娱乐/旅行出游"])

        val v4 = helper.createDatabase(name, 4)
        insertDefaults(v4)
        v4.close()
        assertEquals(fresh, described(openProduction().openHelper.writableDatabase))
    }
}
